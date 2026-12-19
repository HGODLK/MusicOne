package com.musicone.playerstyle.preview

import com.musicone.TrackTransitionDirection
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

/** 预览播放数据与真实音频完全隔离，静态截图不启用时间推进。 */
internal class PreviewPlayback(song: PreviewSong, playing: Boolean, scope: CoroutineScope, private val live: Boolean = false) : PlayerPlayback() {
    override val state = MutableStateFlow(MusicOneUiState(currentTrack = song.track, queue = if (live && song.queue.size < 2) listOf(song.track) + sampleSong().queue.drop(1) else song.queue, isPlaying = playing,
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
    override val rapidTrackSwitch = RapidTrackSwitch(scope, cachedLyrics = { it.lyrics },
        neighbor = { anchor, next, _ -> (anchor ?: state.value.currentTrack)?.let { previewSwipeFrom(it,next) } },
        commit = { track, direction -> requestSwipeTrack(track,direction == TrackTransitionDirection.NEXT) },
        direct = ::step, beginBrowsing = {})

    override fun autoMixHeldLyricPlan(): AutoMixPlan? = null
    override suspend fun upcomingTrackWithCachedLyrics(): MusicTrack? = null
    override fun previewSwipeFrom(anchor: MusicTrack, next: Boolean): MusicTrack? {
        val queue = state.value.queue
        if (!live || queue.isEmpty()) return null
        val index = queue.indexOfFirst { it.id == anchor.id }.coerceAtLeast(0)
        return queue[(index + queue.size + if (next) 1 else -1) % queue.size]
    }
    override fun requestSwipeTrack(track: MusicTrack, next: Boolean) {
        if (!live) return
        val target = state.value.queue.firstOrNull { it.id == track.id } ?: return
        seekPreview.clear()
        state.value = state.value.copy(currentTrack = target,
            trackTransitionDirection = if (next) TrackTransitionDirection.NEXT else TrackTransitionDirection.PREVIOUS,
            lyricLoadState = if (target.lyrics.isEmpty()) LyricLoadState.UNAVAILABLE else LyricLoadState.READY)
        playbackProgress.value = PlaybackProgressSnapshot(target.id,0L,playbackProgress.value.generation+1,now())
        playbackActivity.value = PlaybackActivity(target.id, state.value.isPlaying)
    }
    private fun now() = android.os.SystemClock.elapsedRealtime()
    fun step(next: Boolean) {
        val anchor = state.value.currentTrack ?: return
        previewSwipeFrom(anchor,next)?.let { requestSwipeTrack(it,next) }
    }
    fun advance() {
        if (!live) return
        val current = state.value
        val old = playbackProgress.value
        val time = now()
        val position = old.positionMs + if (playbackActivity.value.advancing && old.sampledAtMs > 0L)
            (time-old.sampledAtMs).coerceAtLeast(0L) else 0L
        playbackActivity.value = PlaybackActivity(old.trackId,current.isPlaying)
        if (current.isPlaying && position >= (current.currentTrack?.durationMs ?: 0L) && (current.currentTrack?.durationMs ?: 0L) > 0L) step(true)
        else if (current.isPlaying || old.positionMs != position) playbackProgress.value = old.copy(positionMs = position, sampledAtMs = time)
    }
    override fun seekToForTrack(trackId: String, fraction: Float, commitRevision: Long?): Boolean {
        if (!live || state.value.currentTrack?.id != trackId) return false
        val old = playbackProgress.value
        val ms = (fraction.coerceIn(0f,1f) * (state.value.currentTrack?.durationMs ?: 0L)).toLong()
        playbackProgress.value = old.copy(positionMs = ms, sampledAtMs = now(), seekRevision = commitRevision ?: (old.seekRevision+1))
        seekPreview.clear()
        return true
    }
    override fun seekTo(fraction: Float) { state.value.currentTrack?.let { seekToForTrack(it.id,fraction) } }
    override fun playTrack(track: MusicTrack) = requestSwipeTrack(track,true)
    override fun retryLyrics() = Unit
    override fun ensureQualityOptions() = Unit
}
