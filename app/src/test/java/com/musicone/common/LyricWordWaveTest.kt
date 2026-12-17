package com.musicone

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricWordWaveTest {
    private fun range(index: Int, start: Long, end: Long) =
        LyricHighlightRange(index * 4, index * 4 + 4, LyricWord(start, end, "love"))
    private fun quarters(index: Int) = (0..3).map { LyricWaveCell(index, it / 4f, (it + 1) / 4f) }
    private fun LyricWordWave.letters(index: Int) = (0..3).map { own(index, it / 4f, (it + 1) / 4f) }

    @Test fun neighbouringLettersMoveTogether() {
        val wave = LyricWordWave(listOf(range(0, 0, 400)), quarters(0), 1f)
        wave.update { .375f }
        val letters = wave.letters(0)
        assertEquals(.75f, letters[0], .0001f)
        assertEquals(.5f, letters[1], .0001f)
        assertEquals(1f / 6f, letters[2], .0001f)
        assertEquals(0f, letters[3], 0f)
    }

    @Test fun everyLetterStartsAtRestAndArrivesWhenTheWordEnds() {
        val wave = LyricWordWave(listOf(range(0, 0, 400)), quarters(0), 2f)
        wave.update { 0f }
        assertTrue(wave.letters(0).all { it == 0f })
        wave.update { 1f }
        assertTrue(wave.letters(0).all { it == 1f })
    }

    @Test fun connectedWordsOverlapButAPauseBreaksTheWave() {
        fun nextFirstLetter(start: Long): Float {
            val wave = LyricWordWave(listOf(range(0, 0, 400), range(1, start, start + 400)), quarters(0) + quarters(1), 1f)
            wave.update { if (it == 0) .9f else 0f }
            return wave.letters(1).first()
        }
        assertTrue(nextFirstLetter(400) > 0f)
        assertTrue(nextFirstLetter(500) > 0f)
        assertEquals(0f, nextFirstLetter(800), 0f)
    }

    @Test fun wholeWordsOverlapWithTheirNeighbours() {
        val wave = LyricWordWave((0..2).map { range(it, it * 200L, it * 200L + 200L) }, emptyList(), 1f)
        wave.update { if (it == 0) 1f else if (it == 1) .5f else 0f }
        assertEquals(.75f, wave.own(0, 0f, 1f), .0001f)
        assertEquals(.5f, wave.own(1, 0f, 1f), .0001f)
        assertEquals(.25f, wave.own(2, 0f, 1f), .0001f)
    }

    @Test fun rubyRidesTheSameWaveAndNoOverlapKeepsTheOldPath() {
        val lift = LyricWordBind(LyricWordProperty.Y, LyricWordSignal.PROGRESS, LyricBindCurve(listOf(0f, 1f), listOf(0f, -4f)))
        val bindings = LyricWordBindings(listOf(lift), splitChars = true, overlap = 1f)
        val wave = LyricWordWave(listOf(range(0, 0, 400)), quarters(0), 1f)
        wave.update { .375f }
        val ruby = lyricRubyPose(LyricRubyBinding(Offset.Zero, listOf(LyricRubyFollow(0, 1f, .25f, .5f, 400f))), bindings, 1f, wave) { .375f }
        assertEquals(-4f * wave.own(0, .25f, .5f), ruby.yDp, .0001f)
        assertNull(lyricWordWave(listOf(range(0, 0, 400)), LyricWordBindings(listOf(lift)), emptyList()))
    }
}
