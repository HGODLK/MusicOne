package com.musicone

import com.musicone.playerpage.PlayerPageOpening
import com.musicone.playerpage.PlayerLyricsState
import com.musicone.playerpage.PlayerSharedScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.musicone.source.sdk.SourceLyricTiming
import com.musicone.sourceintegration.sourcePlayerBarCopyScale
import com.musicone.sourceintegration.sourcePlayerLyrics
import com.musicone.sourceintegration.sourcePlayerSharedPose
import com.musicone.sourceintegration.usesGlass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePlayerHostDataTest {
    private val miniTitle = Rect(80f, 700f, 280f, 720f)
    private val pageTitle = Size(600f, 40f)

    @Test fun barCopyStartsAtMiniSizeAndEndsAtPageHeight() {
        for (scale in PlayerSharedScale.entries) {
            val start = sourcePlayerSharedPose(miniTitle, 0f, Offset.Zero, pageTitle, 0, 0f, scale, null)
            val (x0, y0) = sourcePlayerBarCopyScale(start, miniTitle.size, pageTitle, scale)
            // 起点副本就是迷你条原样，不能有任何缩放。
            assertEquals(1f, x0, 1e-4f)
            assertEquals(1f, y0, 1e-4f)
        }
        val end = sourcePlayerSharedPose(miniTitle, 0f, Offset.Zero, pageTitle, 0, 1f,
            PlayerSharedScale.UNIFORM, null)
        val (x1, y1) = sourcePlayerBarCopyScale(end, miniTitle.size, pageTitle, PlayerSharedScale.UNIFORM)
        // 终点与包元素同高，文字两轴同比，不拉伸。
        assertEquals(2f, y1, 1e-4f)
        assertEquals(y1, x1, 1e-4f)
    }

    @Test fun glassOnlyForExpandingPages() {
        val expanding = PlayerPageOpening(480, true, emptySet(), pageFade = false, glass = true)
        assertTrue(expanding.usesGlass())
        assertFalse(expanding.copy(pageFade = true).usesGlass())
        assertFalse(expanding.copy(glass = false).usesGlass())
    }

    @Test fun lyricsOnlyExposeLinesWhenReady() {
        val line = TimedLyric(1000, "第一行", "translation", listOf(LyricWord(1000, 1500, "第一")))
        val track = MusicTrack("a", MusicSource.LOCAL, "歌名", "艺人", "专辑", 1000, 1, 2, "♪", "")
            .copy(lyrics = listOf(line))
        val timing = { _: MusicTrack -> SourceLyricTiming(120, 40) }
        val ready = sourcePlayerLyrics(track, LyricLoadState.READY, timing)
        assertEquals(PlayerLyricsState.READY, ready.state)
        assertEquals("第一行", ready.lines.single().text)
        assertEquals(1500L, ready.lines.single().words.single().endMs)
        assertEquals(120L, ready.lineLeadMs)
        assertEquals(40L, ready.wordLeadMs)
        // 加载中不能沿用曲目上残留的旧歌词。
        val loading = sourcePlayerLyrics(track, LyricLoadState.LOADING, timing)
        assertEquals(PlayerLyricsState.LOADING, loading.state)
        assertTrue(loading.lines.isEmpty())
        assertEquals(PlayerLyricsState.UNAVAILABLE, sourcePlayerLyrics(null, LyricLoadState.READY, timing).state)
    }
}
