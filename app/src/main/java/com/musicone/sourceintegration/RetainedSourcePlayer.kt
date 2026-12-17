package com.musicone.sourceintegration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.musicone.LocalLyricRenderWarmup
import com.musicone.LocalPageInteraction
import com.musicone.LocalPlayerPrewarming
import com.musicone.LocalPlayerResourcePreparationAllowed
import com.musicone.LyricLoadState
import com.musicone.MusicPlaybackRuntime
import com.musicone.MusicTrack
import com.musicone.PageMotion
import com.musicone.PlayerRetentionState
import com.musicone.PlayerTransitionBackdrop
import com.musicone.RetainedPlayerContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** 启动遮罩已经退场时，等手上没有触摸和滚动再搭页面。 */
private const val BUILD_IDLE_MS = 600L
/** 收起或换歌后先让底页的动画走完，再更新隐藏的页面。 */
private const val SYNC_DELAY_MS = 700L
/** 隐藏页每次跟进的时长，够它收到新歌曲并排好版。 */
private const val SYNC_LIVE_MS = 500L

/**
 * 自定义播放页的常驻宿主：提前搭好，收起后留着，内存告急时与内置页一起释放。
 * 隐藏期间不跟随播放进度，只在歌曲或外观变化后短暂跟进一次。
 */
@Composable
internal fun RetainedSourcePlayer(motion: PageMotion, bridge: SourcePlayerUiBridge, playback: MusicPlaybackRuntime,
    dismiss: () -> Unit, transitionBackdrop: PlayerTransitionBackdrop, retention: PlayerRetentionState,
    launchCovering: Boolean) {
    val visible = motion.mounted
    val prewarming = launchCovering && retention.allowed && !visible
    val keep = retention.shouldMount(visible)
    var built by remember(bridge.identity) { mutableStateOf(visible || prewarming) }
    val interaction = LocalPageInteraction.current
    LaunchedEffect(bridge.identity, keep, built) {
        if (!keep || built) return@LaunchedEffect
        do delay(BUILD_IDLE_MS) while (interaction?.quiet() == false)
        built = true
    }
    // 卸载后再回来同样等空闲，不在回到应用的那一刻重搭。
    SideEffect { if (visible || prewarming) built = true else if (!keep) built = false }
    LaunchedEffect(bridge.identity, retention.allowed, visible) {
        if (!retention.allowed && !visible) bridge.trimImages()
    }
    if (!visible && !prewarming && !(keep && built)) return
    val syncing by rememberRetainedPlayerSync(bridge, playback, visible)
    bridge.follow(visible || prewarming || syncing)
    RetainedPlayerContent(visible, prewarming, retention, syncing) {
        // 组件按“正在打开的普通页面”工作，不触发只为内置页准备的预热步骤。
        CompositionLocalProvider(LocalPlayerPrewarming provides false, LocalLyricRenderWarmup provides null,
            LocalPlayerResourcePreparationAllowed provides false) {
            SourcePlayerMotionHost(motion, bridge, playback, dismiss, transitionBackdrop)
        }
    }
}

private data class RetainedPlayerKey(val track: MusicTrack?, val lyrics: LyricLoadState, val queue: List<MusicTrack>,
    val preview: String?)

@Composable
private fun rememberRetainedPlayerSync(bridge: SourcePlayerUiBridge, playback: MusicPlaybackRuntime,
    visible: Boolean): State<Boolean> {
    val syncing = remember(bridge.identity) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(bridge.identity, playback, visible, lifecycle) {
        syncing.value = false
        if (visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(playback.state, playback.rapidTrackSwitch.presentation, snapshotFlow { bridge.latestScene }) { state, rapid, scene ->
                RetainedPlayerKey(state.currentTrack, state.lyricLoadState, state.queue, rapid?.track?.id) to scene
            }.distinctUntilChanged().collectLatest {
                try {
                    delay(SYNC_DELAY_MS)
                    syncing.value = true
                    delay(SYNC_LIVE_MS)
                } finally { syncing.value = false }
            }
        }
    }
    return syncing
}
