package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

private const val AUTOMIX_LYRIC_HOLD_POLL_MS = 100L

/**
 * 播放页歌词的自然过渡保持状态：非空时歌词窗口继续停在 plan.from。
 * 交接点随歌曲切换同步判定；保持期间低频复查，下一首开唱或被打断时释放并唤醒正常切歌。
 */
@Composable
internal fun rememberAutoMixLyricHold(viewModel: MusicPlaybackRuntime, track: MusicTrack): AutoMixPlan? {
    val polled = remember(viewModel) { mutableStateOf(viewModel.autoMixHeldLyricPlan()) }
    LaunchedEffect(viewModel) {
        combine(AutoMixSession.active, AutoMixSession.lastEnd, viewModel.state, viewModel.seekPreview.position) { _, _, _, _ -> }
            .collectLatest {
                while (true) {
                    val plan = viewModel.autoMixHeldLyricPlan()
                    polled.value = plan
                    if (plan == null) break
                    delay(AUTOMIX_LYRIC_HOLD_POLL_MS)
                }
            }
    }
    // 歌曲在交接点切换的这一帧就要得到保持结果，不能等轮询晚一帧。
    return remember(track.source, track.id, polled.value) { viewModel.autoMixHeldLyricPlan() }
}

/** 过渡途中才挂载的歌词：直接从上一首停留的位置开始，而不是先显示下一首。 */
internal fun autoMixHeldLyricWindow(plan: AutoMixPlan): LyricWindow? {
    val from = plan.from
    if (from.lyrics.isEmpty()) return null
    val presentation = lyricPresentationRequest(from, LyricLoadState.READY, TrackTransitionDirection.NEXT).presentation
        ?: return null
    return LyricWindow(presentation).also {
        it.playback.update(PlaybackProgressSnapshot(from.id, AutoMixLyricHold.heldFromPositionMs(plan)))
    }
}

internal fun LyricPresentation?.isAutoMixHeldFrom(plan: AutoMixPlan?): Boolean =
    this != null && plan != null && id == plan.from.id && source == plan.from.source

/** 把正在跟随播放的歌词窗口的切句时刻（已扣整行提前量）登记给分析避让闸门；不再跟随或离开时注销。 */
@Composable
internal fun AutoMixLyricYieldRegistration(
    trackId: String,
    lines: List<TimedLyric>,
    lineLeadMs: Long,
    following: Boolean,
    ready: Boolean = true,
) {
    val owner = remember { Any() }
    DisposableEffect(owner, trackId, lines, lineLeadMs, following, ready) {
        if (following) {
            // 只有一行占位（暂无歌词、加载失败）或未就绪时登记空数组，避免与“不在歌词页”混淆
            val switches = if (ready && lines.size > 1) {
                LongArray(lines.size) { lines[it].timeMs - lineLeadMs }.also { it.sort() }
            } else LongArray(0)
            AutoMixYieldGate.registerLyrics(owner, trackId, switches, ready = ready)
        } else AutoMixYieldGate.clearLyrics(owner)
        onDispose { AutoMixYieldGate.clearLyrics(owner) }
    }
}
