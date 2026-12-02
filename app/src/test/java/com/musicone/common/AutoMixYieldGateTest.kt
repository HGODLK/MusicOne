package com.musicone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoMixYieldGateTest {
    private val lines = longArrayOf(10_000L, 14_000L, 15_500L)

    @After fun tearDown() {
        AutoMixYieldGate.resetForTest()
    }

    @Test fun quietBetweenLinesDoesNotWait() {
        assertEquals(0L, autoMixLyricWaitMs(12_000L, lines))
    }

    @Test fun waitsShortlyBeforeAndAfterALineSwitch() {
        // 起点前 150ms：等到起点后 600ms
        assertEquals(150L + AUTOMIX_YIELD_AFTER_MS, autoMixLyricWaitMs(13_850L, lines))
        // 起点后 100ms：再等 500ms
        assertEquals(AUTOMIX_YIELD_AFTER_MS - 100L, autoMixLyricWaitMs(14_100L, lines))
    }

    @Test fun uninterruptibleWorkNeedsTheWholeGap() {
        // 距下一句 1.2 秒，放不下 1.5 秒的混音：等过下一句的动画
        assertEquals(1_200L + AUTOMIX_YIELD_AFTER_MS, autoMixLyricWaitMs(12_800L, lines, 1_500L))
        assertEquals(0L, autoMixLyricWaitMs(10_700L, lines, 1_500L))
    }

    @Test fun denseLinesStartRightAfterTheAnimation() {
        // 14.0 → 15.5 只有 1.5 秒，空档放不下 1.5 秒：上一句动画一结束就开始
        assertEquals(0L, autoMixLyricWaitMs(14_000L + AUTOMIX_YIELD_AFTER_MS, lines, 1_500L))
    }

    @Test fun strictModeKeepsWaitingAcrossDenseLinesUntilEnoughGap() {
        // 前三句间隔仅 1 秒（1000ms < 600 + 200 + 500），第四句之后留出 3 秒空档
        val dense = longArrayOf(1_000L, 2_000L, 3_000L, 6_000L)
        val afterFirst = 1_000L + AUTOMIX_YIELD_AFTER_MS
        // 非 strict 会缩小空档直接放行，strict 必须等过下一句
        assertEquals(0L, autoMixLyricWaitMs(afterFirst, dense, 500L, strict = false))
        assertEquals((2_000L - afterFirst) + AUTOMIX_YIELD_AFTER_MS, autoMixLyricWaitMs(afterFirst, dense, 500L, strict = true))
        val afterSecond = 2_000L + AUTOMIX_YIELD_AFTER_MS
        assertEquals((3_000L - afterSecond) + AUTOMIX_YIELD_AFTER_MS, autoMixLyricWaitMs(afterSecond, dense, 500L, strict = true))
        // 3000 → 6000 间隔 3000ms，3600 距下一句 2400ms >= 200 + 500，strict 放行
        assertEquals(0L, autoMixLyricWaitMs(3_000L + AUTOMIX_YIELD_AFTER_MS, dense, 500L, strict = true))
    }

    @Test fun mismatchedTimelineTrackWaitsOnlyInStrictMode() {
        val owner = Any()
        AutoMixYieldGate.registerLyrics(owner, "track-a", lines, ready = true)
        AutoMixYieldGate.updateAnchor("track-b", 12_000L, playing = true)
        assertEquals(0L, AutoMixYieldGate.lyricWaitMs(0L, AUTOMIX_KICKOFF_QUIET_MS, strict = false))
        assertTrue(AutoMixYieldGate.lyricWaitMs(0L, AUTOMIX_KICKOFF_QUIET_MS, strict = true) > 0L)
    }

    @Test fun lyricsSettledSemantics() {
        // 无登记（不在歌词页）→ true
        assertTrue(AutoMixYieldGate.lyricsSettled("track-b"))
        val owner = Any()
        // 停在上一首 → false
        AutoMixYieldGate.registerLyrics(owner, "track-a", lines, ready = true)
        assertFalse(AutoMixYieldGate.lyricsSettled("track-b"))
        // 同首歌但未就绪（加载中）→ false
        AutoMixYieldGate.registerLyrics(owner, "track-b", LongArray(0), ready = false)
        assertFalse(AutoMixYieldGate.lyricsSettled("track-b"))
        // 同首歌且已就绪（含无歌词占位空数组）→ true
        AutoMixYieldGate.registerLyrics(owner, "track-b", LongArray(0), ready = true)
        assertTrue(AutoMixYieldGate.lyricsSettled("track-b"))
        AutoMixYieldGate.clearLyrics(owner)
        assertTrue(AutoMixYieldGate.lyricsSettled("track-b"))
    }

    @Test fun afterTheLastLineNothingToAvoid() {
        assertEquals(0L, autoMixLyricWaitMs(20_000L, lines, 5_000L))
        assertEquals(0L, autoMixLyricWaitMs(1_000L, LongArray(0)))
    }
}
