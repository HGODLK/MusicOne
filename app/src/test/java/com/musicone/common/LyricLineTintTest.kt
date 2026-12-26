package com.musicone

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class LyricLineTintTest {
    private val red = Color(0xFFC81E1E)
    private val gray = Color(0xFF777777)
    private val ink = Color(0xFF2B1A18)

    @Test fun settledLinesKeepTheirOwnColor() {
        assertEquals(gray, lyricLineTint(red, gray, ink, 0f, 0f))
        // 正在唱的句子与文字底色一致，不需要着色。
        assertNull(lyricLineTint(red, gray, ink, 1f, 0f))
        // 唱过并停稳以后仍要着色，否则会露出高亮底色。
        assertEquals(ink, lyricLineTint(red, gray, ink, 1f, 1f))
        assertEquals(ink, lyricLineTint(red, null, ink, 1f, 1f))
    }

    @Test fun leavingTheLineBlendsFromHighlightToPlayed() {
        val middle = lyricLineTint(red, gray, ink, 1f, .5f)!!
        assertTrue(middle.red < red.red && middle.red > ink.red)
    }

    @Test fun withoutPlayedColorSungLinesStayHighlighted() {
        assertNull(lyricLineTint(red, gray, null, 1f, 1f))
        assertNull(lyricLineTint(red, null, null, 0f, 0f))
    }

    @Test fun rowTracksLeavingInBothDirections() {
        val row = LyricPlaybackRowMotion(2, 2, 0f)
        assertEquals(0f, row.past.value, 0f)
        row.emphasize(3, animate = false, playback = false)
        row.advance(16_000_000L, finish = true)
        assertEquals(1f, row.past.value, 0f)
        row.emphasize(1, animate = false, playback = false)
        row.advance(16_000_000L, finish = true)
        assertEquals(0f, row.past.value, 0f)
        assertEquals(1f, LyricPlaybackRowMotion(0, 2, 0f).past.value, 0f)
    }
}
