package com.musicone.playerstyle.preview

import com.musicone.AutoMixPlan
import com.musicone.LyricLoadState
import com.musicone.LyricWord
import com.musicone.MediaVolumeController
import com.musicone.MediaVolumeLevel
import com.musicone.MediaVolumePlatform
import com.musicone.MusicOneUiState
import com.musicone.MusicSource
import com.musicone.MusicTrack
import com.musicone.PlaybackActivity
import com.musicone.PlaybackProgressSnapshot
import com.musicone.PlayerPlayback
import com.musicone.PlayerSeekPreview
import com.musicone.RapidTrackSwitch
import com.musicone.TimedLyric
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/** 渲染用的歌曲与停住的进度；[fromCurrent] 表示取自正在播放的歌。 */
internal class PreviewSong(val track: MusicTrack, val queue: List<MusicTrack>, val positionMs: Long, val lyrics: LyricLoadState, val fromCurrent: Boolean)

/** 内置示例：长歌名、逐字歌词和翻译都有，文字是为示例写的。 */
internal fun sampleSong(): PreviewSong {
    fun track(index: Int, title: String, artists: String, lyrics: List<TimedLyric> = emptyList()) = MusicTrack("preview:sample$index", MusicSource.LOCAL,
        title, artists, "示例专辑", 228_000, 0xFF3A6EA5 + index * 0x101800L, 0xFFE08A5B, "例", "", lyrics = lyrics)
    val lines = listOf(
        "窗台上的旧地图慢慢褪了颜色" to "The old map on the sill is slowly fading",
        "我沿着折痕数过每一座小城" to "I count each little town along its folds",
        "风把晚饭的香味吹过三条街" to "The wind carries supper over three streets",
        "路灯一盏一盏认出回家的人" to "One by one the lamps know who is coming home",
        "如果今天还有没说完的话就留给明天早晨第一班电车慢慢地讲" to "Whatever is left unsaid can ride the first tram of tomorrow",
        "云也不急着走" to "Even the clouds are in no hurry",
        "我们把脚步放得很轻" to "We walk with lighter steps",
        "等屋檐上的雨落完最后一声" to "Until the eaves let go of the last drop of rain",
    ).mapIndexed { index, (text, translation) ->
        val start = 60_000L + index * 6_000L
        val step = 5_000L / text.length
        TimedLyric(start, text, translation, text.mapIndexed { at, char -> LyricWord(start + at * step, start + (at + 1) * step, char.toString()) })
    }
    val current = track(0, "在很长很长的雨季里等一班不会晚点的末班车", "示例歌手 / 另一位示例歌手", lines)
    val queue = listOf(current, track(1, "第二首示例歌", "示例歌手"), track(2, "Another Sample Song With A Long Name", "Sample Artist"),
        track(3, "第四首", "示例歌手"), track(4, "第五首示例歌", "示例乐队"))
    return PreviewSong(current, queue, 80_500L, LyricLoadState.READY, false)
}

/** 正在播放的歌，只读一份快照；换个标识，避免跟着真页面的自然过渡换封面。 */
internal fun currentSong(state: MusicOneUiState?): PreviewSong? {
    val track = state?.currentTrack ?: return null
    fun detached(source: MusicTrack) = source.copy(id = "preview:" + source.id)
    val lines = track.lyrics
    val position = if (lines.size > 2) lines[lines.size / 3].timeMs + 1_500L else track.durationMs * 35 / 100
    return PreviewSong(detached(track), state.queue.take(50).map(::detached), position.coerceIn(0L, track.durationMs.coerceAtLeast(0L)),
        state.lyricLoadState, true)
}

/** 固定不动的播放数据：只能读，所有请求都不生效。 */
internal class PreviewPlayback(song: PreviewSong, playing: Boolean, scope: CoroutineScope) : PlayerPlayback() {
    override val state = MutableStateFlow(MusicOneUiState(currentTrack = song.track, queue = song.queue, isPlaying = playing,
        playerExpanded = true, lyricLoadState = song.lyrics))
    override val playbackProgress = MutableStateFlow(PlaybackProgressSnapshot(song.track.id, song.positionMs, 1L, 0L))
    // 界面显示正在播放，但进度停在给定位置，每次截到的都是同一刻。
    override val playbackActivity = MutableStateFlow(PlaybackActivity(song.track.id, advancing = false))
    override val seekPreview = PlayerSeekPreview()
    override val mediaVolume = MediaVolumeController(object : MediaVolumePlatform {
        override fun read() = MediaVolumeLevel(value = 9, min = 0, max = 15, muted = false, local = false)
        override fun writeStep(step: Int) = false
        override fun startObserving(onChange: () -> Unit) = Unit
        override fun stopObserving() = Unit
    })
    override val rapidTrackSwitch = RapidTrackSwitch(scope, cachedLyrics = { emptyList() }, neighbor = { _, _, _ -> null },
        commit = { _, _ -> }, direct = {}, beginBrowsing = {})

    override fun autoMixHeldLyricPlan(): AutoMixPlan? = null
    override suspend fun upcomingTrackWithCachedLyrics(): MusicTrack? = null
    override fun previewSwipeFrom(anchor: MusicTrack, next: Boolean): MusicTrack? = null
    override fun requestSwipeTrack(track: MusicTrack, next: Boolean) = Unit
    override fun seekToForTrack(trackId: String, fraction: Float, commitRevision: Long?) = false
    override fun seekTo(fraction: Float) = Unit
    override fun playTrack(track: MusicTrack) = Unit
    override fun retryLyrics() = Unit
    override fun ensureQualityOptions() = Unit
}
