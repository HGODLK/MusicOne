package com.musicone.sourceintegration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.AudioQuality
import com.musicone.LyricLoadState
import com.musicone.TrackTransitionDirection
import com.musicone.MusicOneUiState
import com.musicone.PlayerPlayback
import com.musicone.MusicTrack
import com.musicone.RepeatMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** 只订阅用到的播放状态字段；选中的值没变时不重组调用方。 */
@Composable
internal fun <T> PlayerPlayback.collectPlaybackState(selector: (MusicOneUiState) -> T): State<T> {
    val flow = remember(this) { state.map(selector).distinctUntilChanged() }
    val initial = remember(this) { selector(state.value) }
    return flow.collectAsStateWithLifecycle(initialValue = initial)
}

/** 播控行与独立播放模式按钮共用的字段。 */
internal data class HostPlaybackModeState(val shuffle: Boolean, val repeatMode: RepeatMode, val radioActive: Boolean)

/** 音质按钮与菜单共用的字段。 */
internal data class HostQualityState(val track: MusicTrack?, val activeQuality: AudioQuality?,
    val availableQualities: List<AudioQuality>, val qualityLoading: Boolean, val qualityChanging: Boolean,
    val qualityTarget: AudioQuality?, val qualityError: String?)

/** 歌词区域读取的字段；播放、音质等变化不重排歌词。 */
internal data class HostLyricsState(val track: MusicTrack?, val loadState: LyricLoadState, val direction: TrackTransitionDirection)

/** 封面滑动与队列刷新共用的字段。 */
internal data class HostCoverState(val queue: List<MusicTrack>, val shuffle: Boolean, val repeatMode: RepeatMode)

/** 自定义文字模板读取的播放字段。 */
internal data class HostTextPlaybackState(val currentTrack: MusicTrack?, val queue: List<MusicTrack>,
    val activeQuality: AudioQuality?)
