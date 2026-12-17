package com.musicone.sourceintegration
import com.musicone.playerpage.*

import com.musicone.LyricLoadState
import com.musicone.MusicTrack
import com.musicone.TimedLyric
import com.musicone.source.sdk.SourceLyricTiming
import com.musicone.source.sdk.SourceLyrics
import com.musicone.source.sdk.SourceTrackDetails

/**
 * 播放页歌曲与歌词的转换缓存。
 * 播放/暂停、收藏等无关状态变化不会重新转换；切歌、歌词加载完成、翻译更新和音质变化按内容失效并更新。
 */
internal class SourcePlayerDataCache {
    private var trackRef: MusicTrack? = null
    private var trackDetails: SourceTrackDetails? = null
    private var lyricsSource: List<TimedLyric>? = null
    private var lyricsSourceReady = false
    private var sourceLyrics: SourceLyrics? = null
    private var linesSource: List<TimedLyric>? = null
    private var linesSourceReady = false
    private var linesState: LyricLoadState? = null
    private var lines: List<PlayerLyricLine> = emptyList()
    /** 还没正式播放、先转好的那首。 */
    private var prepared: Pair<List<TimedLyric>, List<PlayerLyricLine>>? = null
    private var lyricsTrackId: String? = null
    private var lyricsLoadState: LyricLoadState? = null
    private var lyricsTiming: SourceLyricTiming? = null
    private var lyricsResult: PlayerLyrics? = null

    /** 同一首歌且歌词列表没变时整个复用；歌曲信息变化但歌词没变时复用已转换的歌词对象。 */
    fun sourceTrack(track: MusicTrack?): SourceTrackDetails? {
        if (track == null) {
            trackRef = null
            trackDetails = null
            return null
        }
        if (trackRef === track) return trackDetails
        val converted = track.toSourceTrack(sourceLyrics = cachedSourceLyrics(track.lyrics))
        trackRef = track
        trackDetails = converted
        return converted
    }

    private fun cachedSourceLyrics(lyrics: List<TimedLyric>): SourceLyrics? {
        if (lyricsSourceReady && sameLyrics(lyricsSource, lyrics)) return sourceLyrics
        val converted = lyrics.takeIf(List<TimedLyric>::isNotEmpty)?.toSourceLyrics()
        lyricsSource = lyrics
        lyricsSourceReady = true
        sourceLyrics = converted
        return converted
    }

    /** 歌词内容没变时复用文字与逐字对象；仅加载状态或时间配置变化时重建外层快照。 */
    fun lyrics(track: MusicTrack?, loadState: LyricLoadState,
        timing: (MusicTrack) -> SourceLyricTiming): PlayerLyrics {
        if (track == null) {
            val cached = lyricsResult
            if (cached != null && lyricsTrackId == "" && cached.state == PlayerLyricsState.UNAVAILABLE) return cached
            return PlayerLyrics("", PlayerLyricsState.UNAVAILABLE, emptyList()).also {
                lyricsTrackId = ""
                lyricsLoadState = null
                lyricsTiming = null
                lyricsResult = it
            }
        }
        val lines = lyricLines(track, loadState)
        val timingValue = timing(track)
        val state = loadState.toSourcePlayerLyricsState()
        val cached = lyricsResult
        if (cached != null && lyricsTrackId == track.id && lyricsLoadState == loadState &&
            cached.state == state && lyricsTiming == timingValue && cached.lines === lines) return cached
        return PlayerLyrics(track.id, state, lines, timingValue.lineLeadMs, timingValue.wordLeadMs).also {
            lyricsTrackId = track.id
            lyricsLoadState = loadState
            lyricsTiming = timingValue
            lyricsResult = it
        }
    }

    /** 切歌预览期间先把下一首的歌词转好，正式换歌时直接取用。 */
    fun prepare(track: MusicTrack) {
        if (track.lyrics.isEmpty() || prepared?.let { sameLyrics(it.first, track.lyrics) } == true ||
            linesSourceReady && sameLyrics(linesSource, track.lyrics)) return
        prepared = track.lyrics to track.lyrics.toSourcePlayerLyricLines()
    }

    private fun lyricLines(track: MusicTrack, loadState: LyricLoadState): List<PlayerLyricLine> {
        if (loadState != LyricLoadState.READY) return emptyList()
        if (linesSourceReady && linesState == loadState && sameLyrics(linesSource, track.lyrics)) return lines
        val built = prepared?.takeIf { sameLyrics(it.first, track.lyrics) }?.second ?: track.lyrics.toSourcePlayerLyricLines()
        linesSource = track.lyrics
        linesSourceReady = true
        linesState = loadState
        lines = built
        return built
    }

    private fun sameLyrics(a: List<TimedLyric>?, b: List<TimedLyric>): Boolean = a === b || a == b
}
