package com.musicone.sourceintegration
import com.musicone.playerpage.*

import com.musicone.LyricLoadState
import com.musicone.LyricWord
import com.musicone.MusicSource
import com.musicone.MusicTrack
import com.musicone.TimedLyric
import com.musicone.source.sdk.SourceLyricTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌曲与歌词转换对象的复用与失效时机。 */
class SourcePlayerDataCacheTest {
    private val line = TimedLyric(1_000, "第一行", "译文", listOf(LyricWord(1_000, 1_500, "第一")))
    private val timing = { _: MusicTrack -> SourceLyricTiming(120, 40) }

    private fun song(lyrics: List<TimedLyric> = listOf(line), previewUrl: String = "url-1") =
        MusicTrack("t1", MusicSource.LOCAL, "歌名", "歌手", "专辑", 10_000, 1, 2, "♪", previewUrl)
            .copy(lyrics = lyrics)

    @Test fun playingChangeReusesConvertedTrackAndLyrics() {
        val cache = SourcePlayerDataCache()
        val song = song()
        val track = cache.sourceTrack(song)
        val lyrics = cache.lyrics(song, LyricLoadState.READY, timing)
        assertNotNull(track)
        assertEquals("第一行", track!!.lyrics!!.lines.single().text)
        assertEquals("第一行", lyrics.lines.single().text)
        assertEquals(PlayerLyricsState.READY, lyrics.state)

        assertSame(track, cache.sourceTrack(song))
        assertSame(lyrics, cache.lyrics(song, LyricLoadState.READY, timing))
    }

    @Test fun qualityChangeRebuildsSongDataButReusesLyrics() {
        val cache = SourcePlayerDataCache()
        val song = song()
        val firstTrack = cache.sourceTrack(song)!!
        val firstLyrics = cache.lyrics(song, LyricLoadState.READY, timing)
        val quality = song.copy(previewUrl = "url-2")

        val updatedTrack = cache.sourceTrack(quality)!!
        assertNotSame(firstTrack, updatedTrack)
        assertEquals("url-2", updatedTrack.previewUrl)
        assertSame(firstTrack.lyrics, updatedTrack.lyrics)
        // 音质变化但歌词快照内容不变，直接复用同一份歌词数据。
        assertSame(firstLyrics, cache.lyrics(quality, LyricLoadState.READY, timing))
        // 若时间配置随音质变化，外层更新但逐行对象仍复用。
        val changed = cache.lyrics(quality, LyricLoadState.READY) { SourceLyricTiming(200, 40) }
        assertNotSame(firstLyrics, changed)
        assertEquals(200, changed.lineLeadMs)
        assertSame(firstLyrics.lines, changed.lines)
    }

    @Test fun translationAndLyricLoadInvalidateImmediately() {
        val cache = SourcePlayerDataCache()
        val song = song()
        val originalTrack = cache.sourceTrack(song)!!
        val originalLyrics = cache.lyrics(song, LyricLoadState.READY, timing)

        val translated = song.copy(lyrics = listOf(line.copy(translation = "新译文")))
        val translatedTrack = cache.sourceTrack(translated)!!
        assertNotSame(originalTrack.lyrics, translatedTrack.lyrics)
        assertEquals("新译文", translatedTrack.lyrics!!.lines.single().translation)
        val translatedLyrics = cache.lyrics(translated, LyricLoadState.READY, timing)
        assertNotSame(originalLyrics.lines, translatedLyrics.lines)
        assertEquals("新译文", translatedLyrics.lines.single().translation)

        val loading = cache.lyrics(song, LyricLoadState.LOADING, timing)
        assertEquals(PlayerLyricsState.LOADING, loading.state)
        assertTrue(loading.lines.isEmpty())
        val ready = cache.lyrics(song, LyricLoadState.READY, timing)
        assertEquals(PlayerLyricsState.READY, ready.state)
        assertEquals("第一行", ready.lines.single().text)
        assertNotSame(loading, ready)
    }

    @Test fun trackSwitchReplacesEverything() {
        val cache = SourcePlayerDataCache()
        val song = song()
        val first = cache.lyrics(song, LyricLoadState.READY, timing)
        val other = song.copy(id = "t2", title = "另一首",
            lyrics = listOf(TimedLyric(2_000, "第二行")))
        val otherDetails = cache.sourceTrack(other)!!
        val otherLyrics = cache.lyrics(other, LyricLoadState.READY, timing)
        assertEquals("另一首", otherDetails.track.title)
        assertEquals("t2", otherLyrics.trackId)
        assertEquals("第二行", otherLyrics.lines.single().text)
        assertNotSame(first.lines, otherLyrics.lines)
    }

    @Test fun previewedTrackIsConvertedAhead() {
        val cache = SourcePlayerDataCache()
        val current = song()
        val first = cache.lyrics(current, LyricLoadState.READY, timing)
        val next = current.copy(id = "t2", lyrics = listOf(TimedLyric(2_000, "第二行")))
        cache.prepare(next)
        // 提前转好下一首，不影响正在播的这首。
        assertSame(first, cache.lyrics(current, LyricLoadState.READY, timing))
        assertEquals("第二行", cache.lyrics(next, LyricLoadState.READY, timing).lines.single().text)
    }
}
