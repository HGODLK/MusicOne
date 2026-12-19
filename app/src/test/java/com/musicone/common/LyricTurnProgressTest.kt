package com.musicone

import org.junit.Assert.*
import org.junit.Test

class LyricTurnProgressTest {
    @Test fun turnHoldsTheLastDisplayedTimeAndCatchesUpWithoutAReleaseJump() {
        val clock = LyricTurnProgress()
        assertEquals(10_000L, clock.sample(10_000, 0, false, 1))
        assertEquals(10_000L, clock.sample(10_016, 16_000_000, true, 1))
        assertEquals(10_000L, clock.sample(11_016, 1_016_000_000, true, 1))
        assertEquals(10_000L, clock.sample(11_032, 1_032_000_000, false, 1))
        assertTrue(clock.catchingUp)
        val positions = (1..20).map { frame ->
            clock.sample(11_032L + frame * 16, 1_032_000_000L + frame * 16_000_000L, false, 1)
        }
        assertTrue(positions.first() > 10_000 && positions.first() < 11_048)
        assertTrue(positions.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(11_352L, positions.last())
        assertFalse(clock.presenting)
    }

    @Test fun anotherTurnDuringCatchUpFreezesTheActuallyPresentedPosition() {
        val clock = LyricTurnProgress()
        clock.sample(1000, 0, false, 1)
        clock.sample(1100, 100_000_000, true, 1)
        clock.sample(2000, 1_000_000_000, false, 1)
        val midway = clock.sample(2080, 1_080_000_000, false, 1)
        assertEquals(midway, clock.sample(2096, 1_096_000_000, true, 1))
        assertEquals(midway, clock.sample(3000, 2_000_000_000, true, 1))
        assertEquals(midway, clock.sample(3016, 2_016_000_000, false, 1))
        assertEquals(3336L, clock.sample(3336, 2_336_000_000, false, 1))
    }

    @Test fun seeksAndNewPlaybackRoundsDiscardThePreviousTurnLag() {
        val clock = LyricTurnProgress()
        clock.sample(10_000, 0, false, 1)
        clock.sample(11_000, 1_000_000_000, true, 1)
        assertEquals(60_000L, clock.sample(60_000, 1_016_000_000, true, 2))
        assertEquals(2000L, clock.sample(2000, 1_032_000_000, false, 3, seeking = true))
        assertFalse(clock.presenting)
        assertEquals(2016L, clock.sample(2016, 1_048_000_000, false, 3))
    }

    @Test fun pausedPlaybackAlsoCatchesUpAndReducedMotionUsesItsNormalEndpoint() {
        val clock = LyricTurnProgress()
        clock.sample(1000, 0, false, 1)
        clock.sample(1500, 500_000_000, true, 1)
        assertEquals(1000L, clock.sample(1500, 516_000_000, false, 1))
        val halfway = clock.sample(1500, 616_000_000, false, 1)
        assertTrue(halfway in 1001..1499)
        assertEquals(1500L, clock.sample(1500, 836_000_000, false, 1))
        clock.sample(1600, 936_000_000, true, 1)
        assertEquals(2000L, clock.sample(2000, 1_336_000_000, false, 1, reduceMotion = true))
    }

    @Test fun 采样小幅回退时停住等真实时钟追上不往回走() {
        val clock = LyricTurnProgress()
        clock.sample(0, 0, false, 1)
        assertEquals(1_000L, clock.sample(1_000, 1_000_000_000, false, 1))
        // 起播输出延迟：真实采样比推算值少 200ms。
        assertEquals(1_000L, clock.sample(800, 1_016_000_000, false, 1))
        assertEquals(1_000L, clock.sample(950, 1_166_000_000, false, 1))
        assertFalse(clock.presenting)
        assertEquals(1_016L, clock.sample(1_016, 1_232_000_000, false, 1))
        assertEquals(1_032L, clock.sample(1_032, 1_248_000_000, false, 1))
    }

    @Test fun 正常播放跨过换句点后采样校正不会退回上一句() {
        val lines = listOf(TimedLyric(0, "第一句"), TimedLyric(10_000, "第二句"), TimedLyric(15_000, "第三句"))
        for (gap in listOf(200L, 500L, 501L, 650L, 990L)) {
            val clock = LyricTurnProgress()
            val shown = (1000L..3100L step 10).map { now ->
                val sample = if (now < 2000) 1000L else 2000L
                val raw = if (now < 2000) 9210L else 10_200L - gap
                val predicted = continuousLyricPosition(raw, sample, now, true, false, 180_000)
                clock.sample(predicted, now * 1_000_000, false, 1)
            }
            val indices = shown.map { activeLyric(lines, it) }
            assertEquals(listOf(0 to 1), indices.zipWithNext().filter { (a, b) -> a != b })
            assertTrue(shown.zipWithNext().all { (a, b) -> b >= a })
            assertEquals(11_300L - gap, shown.last())
        }
    }

    @Test fun 系统跳转按提交序号复位且后续普通报时仍不倒走() {
        val window = LyricWindowPlayback("song")
        val clock = LyricTurnProgress()
        fun display(snapshot: PlaybackProgressSnapshot): Long {
            window.update(snapshot)
            return clock.sample(window.positionMs, snapshot.sampledAtMs * 1_000_000, false,
                listOf(window.generation, window.seekRevision))
        }
        val start = PlaybackProgressSnapshot("song", 30_000, 1, 1000)
        assertEquals(30_000L, display(start))
        assertEquals(30_000L, display(start.copy(positionMs = 27_000, sampledAtMs = 2000)))
        val seek = start.copy(positionMs = 5000, sampledAtMs = 2100, seekRevision = 1)
        assertEquals(5000L, display(seek))
        assertEquals(5000L, display(seek.copy(positionMs = 4300, sampledAtMs = 2200)))
        assertEquals(4900L, display(seek.copy(positionMs = 4900, sampledAtMs = 2300, seekRevision = 2)))
        window.rebind(start.copy(positionMs = 0, generation = 2, seekRevision = 2))
        assertEquals(0L, display(start.copy(positionMs = 0, generation = 2, seekRevision = 2)))
    }

    @Test fun 取消向前拖动预览后立即回到原进度() {
        val clock = LyricTurnProgress()
        clock.sample(10_000, 0, false, 1)
        assertEquals(60_000L, clock.sample(60_000, 16_000_000, false, 1, seeking = true))
        assertEquals(10_032L, clock.sample(10_032, 32_000_000, false, 1))
    }
}
