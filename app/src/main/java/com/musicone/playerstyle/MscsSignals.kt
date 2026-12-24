package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.sourceintegration.rememberHostPlayerTime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.musicone.PlayerPlayback
import com.musicone.PlayerTimelineSnapshot
import com.musicone.playerProgressFraction
import com.musicone.rememberAudioLevels
import com.musicone.rememberDeviceTilt
import com.musicone.rememberPlayerTimelineSnapshot
import com.musicone.sourceintegration.collectPlaybackState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import com.musicone.musicMotion
import com.musicone.ExperiencePreferences
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.animate

/** 布局里 bind 能引用的实时数据；在图层阶段读取。 */
@Stable
internal class MscsSignals(private val audio: PlayerAudioLevels, private val tilt: PlayerTilt,
    val timeline: State<PlayerTimelineSnapshot>, private val progress: State<Float>,
    private val time: PlayerClock? = null,
    private val lyricProgress: () -> Float = { 0f },
    private val volume: () -> Float = { 0f },
    private val autoMix: MscsAutoMixSignal = MscsAutoMixSignal.Zero,
    private val stageFeed: State<StageFeed>? = null) {
    val stage: StageFeed? get() = stageFeed?.value
    internal fun channel(index: Int) = (audio as? com.musicone.AudioLevelsState)?.at(index) ?: 0f
    fun band(index: Int): Float = audio.band(index)
    fun value(source: String): Float = when (source) {
        "@audio.rms" -> {
            val l = channel(com.musicone.AUDIO_LEFT)
            val r = channel(com.musicone.AUDIO_RIGHT)
            kotlin.math.sqrt((l * l + r * r) * .5f)
        }
        "@audio.available" -> if ((audio as? com.musicone.AudioLevelsState)?.available == true) 1f else 0f
        "@audio.left" -> channel(com.musicone.AUDIO_LEFT)
        "@audio.right" -> channel(com.musicone.AUDIO_RIGHT)
        "@audio.peak" -> channel(com.musicone.AUDIO_PEAK)
        "@audio.beat" -> channel(com.musicone.AUDIO_BEAT)
        "@audio.level" -> audio.level
        "@audio.bass" -> audio.bass
        "@audio.mid" -> audio.mid
        "@audio.treble" -> audio.treble
        "@tilt.x" -> (tilt.x + 1f) / 2f
        "@tilt.y" -> (tilt.y + 1f) / 2f
        "@progress" -> progress.value
        in stageSources -> stage?.value(source) ?: 0f
        "@lyric.progress" -> lyricProgress()
        "@volume" -> volume()
        "@time.hour" -> time?.hourTurn ?: 0f
        "@time.minute" -> time?.minuteTurn ?: 0f
        "@time.second" -> time?.secondTurn ?: 0f
        "@automix.progress" -> autoMix.progress()
        "@automix.mix" -> autoMix.mix()
        else -> if (source.startsWith("@audio.wave.")) source.substringAfterLast('.').toIntOrNull()
            ?.takeIf { it in 0..63 }?.let { channel(com.musicone.AUDIO_WAVE + it) } ?: 0f
        else source.removePrefix("@audio.band.").toIntOrNull()?.let(audio::band) ?: 0f
    }
}

/** 计算当前歌词句在起止时间内的播放进度（0~1）。 */
internal fun mscsCurrentLyricProgress(times: List<Long>, positionMs: Long, durationMs: Long): Float {
    if (times.isEmpty()) return 0f
    val index = mscsLyricIndex(times, positionMs)
    if (index < 0) return 0f
    val start = times[index]
    val end = times.getOrNull(index + 1) ?: durationMs.takeIf { it > start } ?: (start + 4_000L)
    val span = (end - start).coerceAtLeast(1L)
    return ((positionMs - start).toFloat() / span.toFloat()).coerceIn(0f, 1f)
}

/** 布局没用到的数据源不启动分析，也不注册传感器。 */
@Composable
internal fun rememberMscsSignals(used: Set<String>, context: PlayerPageContext, playback: PlayerPlayback,
    visible: Boolean, stageStyle: com.musicone.StageStyle? = null): MscsSignals {
    val playing by playback.collectPlaybackState { it.isPlaying }
    val fixed = LocalMscsFixedHost.current
    val audio = fixed?.audio ?: rememberAudioLevels(visible && used.any { it.startsWith("@audio.") }, playing)
    val tilt = fixed?.tilt ?: rememberDeviceTilt(visible && used.any { it.startsWith("@tilt.") })
    val timeline = rememberPlayerTimelineSnapshot(playback)
    val progress = remember(timeline) { mutableFloatStateOf(timeline.value.let { playerProgressFraction(it.positionMs, it.durationMs) }) }
    if (visible && "@progress" in used) LaunchedEffect(timeline, progress, playback) {
        snapshotFlow { timeline.value }.combine(playback.seekPreview.position) { now, scrub ->
            playerProgressFraction(scrub ?: now.positionMs, now.durationMs) to (scrub != null)
        }.distinctUntilChanged().collectLatest { (target, held) ->
            val gap = abs(target - progress.floatValue)
            // 平时每次只走一点点，直接到位；切歌和跳转才滑过去，距离越远走得越久。
            if (held || gap < .01f || ExperiencePreferences.options.reduceMotion) progress.floatValue = target
            else animate(progress.floatValue, target, animationSpec = musicMotion((360 + 900 * gap).toInt())) { value, _ -> progress.floatValue = value }
        }
    }
    val time = rememberHostPlayerTime(visible && used.any { it in MSCS_TIME_SOURCES }, "@time.second" in used)
    val lyricProgress = remember(context, timeline) {
        var lastLines: Any? = null
        var times = emptyList<Long>()
        val read: () -> Float = {
            val lyrics = context.lyricsDataOrNull()?.takeIf { it.state == PlayerLyricsState.READY }
            if (lyrics == null) 0f else {
                val now = timeline.value
                if (lastLines !== lyrics.lines) {
                    lastLines = lyrics.lines
                    times = lyrics.lines.map { it.timeMs }
                }
                mscsCurrentLyricProgress(times, now.positionMs + lyrics.lineLeadMs, now.durationMs)
            }
        }
        read
    }
    val volumeSignal = rememberMscsVolumeSignal("@volume" in used, visible, playback.mediaVolume)
    val autoMixSignal = rememberMscsAutoMixSignal(used.any { it in MSCS_AUTOMIX_SOURCES }, visible)
    val stage = remember(context, timeline, stageStyle) {
        StageFeed(stageStyle ?: com.musicone.StageStyle(roles = true, hideCredits = true, gapMs = 4000),
            { context.lyricsDataOrNull() }, { timeline.value.positionMs })
    }
    // 拖动预览会把歌词临时加入布局。只更新舞台数据，保持手势环境和当前指针序列不变。
    val stageFeed = rememberUpdatedState(stage)
    return remember(audio, tilt, timeline, progress, time, lyricProgress, volumeSignal, autoMixSignal) {
        MscsSignals(audio, tilt, timeline, progress, time, lyricProgress, { volumeSignal.value() }, autoMixSignal, stageFeed)
    }
}
