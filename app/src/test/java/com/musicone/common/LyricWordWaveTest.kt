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

    @Test fun shortPauseKeepsWaveMovingWithoutRetimingTheSweep() {
        val ranges = listOf(range(0, 0, 200), range(1, 280, 480), range(2, 600, 800))
        var now = 220L
        val motion = LyricWordLightMotion()
        motion.configure(ranges, { now }, true, true, true, bridgeMs = 150)
        assertEquals(1f, motion.sweepProgress(0), .0001f)
        assertEquals(0f, motion.sweepProgress(1), .0001f)
        assertEquals(220f / 240f, motion.waveProgress(0), .0001f)
        now = 260L
        motion.alignToClock()
        motion.advance(.016f)
        assertEquals(20f / 300f, motion.waveProgress(1), .0001f)
        assertEquals(0f, motion.sweepProgress(1), .0001f)
        assertEquals(-20f, motion.elapsed(1), .0001f)
        motion.hold()
        now = 720L
        motion.advance(.016f)
        assertEquals(20f / 300f, motion.waveProgress(1), .0001f)
        motion.configure(ranges, { now }, true, true, true, bridgeMs = 150)
        assertEquals(180f / 260f, motion.waveProgress(2), .0001f)
        motion.configure(ranges, { now }, true, true, true)
        assertEquals(motion.sweepProgress(2), motion.waveProgress(2), .0001f)
    }

    @Test fun bridgeRespectsThresholdAndLeavesOverlappingVoicesAlone() {
        fun gap(ms: Long, limit: Long = 150L) = LyricWordBridge.create(
            listOf(range(0, 0, 200), range(1, 200 + ms, 500)), limit, 220L)
        assertNull(gap(80, 0))
        assertNull(gap(81, 80))
        assertNull(gap(151))
        assertNull(gap(-20))
        assertTrue(gap(150) != null)
    }

    @Test fun shortGapDoesNotHalveWaveSpeedAtEitherRefreshRate() {
        val ranges = (0..9).map { i ->
            val t = i * 200L + if (i >= 5) 80L else 0L
            range(i, t, t + 200)
        }
        for (hz in listOf(60, 120)) {
            var now = 0L
            val motion = LyricWordLightMotion()
            motion.configure(ranges, { now }, true, true, true, bridgeMs = 150)
            val wave = LyricWordWave(ranges, emptyList(), 2.35f)
            var last = 0f
            val speeds = mutableListOf<Float>()
            for (frame in 0..hz * 6 / 5) {
                now = frame * 1000L / hz
                motion.advance(1f / hz)
                wave.update(motion::waveProgress)
                val pos = wave.own(4, 0f, 1f)
                if (now >= 1000L) speeds += (pos - last) * hz
                last = pos
            }
            assertTrue(speeds.min() > speeds.max() * .8f)
        }
    }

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
