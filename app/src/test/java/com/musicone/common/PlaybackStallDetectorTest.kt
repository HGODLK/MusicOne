package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 输出卡住判定：正常推进、暂停／缓冲、换歌都不误判；卡住时恢复，同一首最多两次且用完只报一次。 */
class PlaybackStallDetectorTest {
    private val detector = PlaybackStallDetector()

    @Test fun normalPlaybackIsNotAStall() {
        for (t in 0..10) assertNull(detector.observe(true, "a", t * 1_000L, t * 1_000L, 1f))
    }

    @Test fun frozenPositionWhilePlayingIsRecoveredTwiceThenReportedOnce() {
        assertNull(detector.observe(true, "a", 5_000L, 0L, 1f))
        assertNull(detector.observe(true, "a", 5_100L, 2_000L, 1f))
        val first = detector.observe(true, "a", 5_200L, 3_000L, 1f)
        assertNotNull(first)
        assertTrue(first!!.recover)
        assertEquals(1, first.attempt)
        assertEquals(200L, first.advancedMs)

        assertNull("跳转后重新起算", detector.observe(true, "a", 5_200L, 4_000L, 1f))
        assertTrue(detector.observe(true, "a", 5_200L, 7_000L, 1f)!!.recover)
        assertNull(detector.observe(true, "a", 5_200L, 8_000L, 1f))
        val exhausted = detector.observe(true, "a", 5_200L, 11_000L, 1f)
        assertFalse(exhausted!!.recover)
        assertNull(detector.observe(true, "a", 5_200L, 12_000L, 1f))
        assertNull("用完只报一次", detector.observe(true, "a", 5_200L, 15_000L, 1f))
    }

    @Test fun positionBouncingBackAndForthStillCountsAsStuck() {
        assertNull(detector.observe(true, "a", 10_000L, 0L, 1f))
        assertNull(detector.observe(true, "a", 10_400L, 1_000L, 1f))
        assertNull(detector.observe(true, "a", 9_900L, 2_000L, 1f))
        assertNotNull(detector.observe(true, "a", 10_300L, 3_000L, 1f))
    }

    @Test fun pausedBufferingOrNewTrackRestartTheWindow() {
        assertNull(detector.observe(true, "a", 0L, 0L, 1f))
        assertNull(detector.observe(false, "a", 0L, 2_000L, 1f))
        assertNull(detector.observe(true, "a", 0L, 4_000L, 1f))
        assertNull("暂停后重新起算", detector.observe(true, "a", 0L, 6_000L, 1f))
        assertNull("换歌重新起算", detector.observe(true, "b", 0L, 7_500L, 1f))
        assertNull(detector.observe(true, "b", 100L, 9_000L, 1f))
        detector.rebase()
        assertNull(detector.observe(true, "b", 100L, 12_000L, 1f))
    }

    @Test fun recoveryBudgetIsPerTrack() {
        detector.observe(true, "a", 0L, 0L, 1f)
        assertTrue(detector.observe(true, "a", 0L, 3_000L, 1f)!!.recover)
        detector.observe(true, "a", 0L, 4_000L, 1f)
        assertTrue(detector.observe(true, "a", 0L, 7_000L, 1f)!!.recover)
        detector.observe(true, "b", 0L, 8_000L, 1f)
        assertEquals(1, detector.observe(true, "b", 0L, 11_000L, 1f)!!.attempt)
    }

    @Test fun newMediaItemRestoresTheRecoveryBudget() {
        detector.observe(true, "a", 0L, 0L, 1f)
        assertTrue(detector.observe(true, "a", 0L, 3_000L, 1f)!!.recover)
        detector.observe(true, "a", 0L, 4_000L, 1f)
        assertTrue(detector.observe(true, "a", 0L, 7_000L, 1f)!!.recover)
        // 切走再切回同一首：换了新条目，跳转次数重新计
        detector.newMedia()
        detector.observe(true, "a", 0L, 8_000L, 1f)
        val again = detector.observe(true, "a", 0L, 11_000L, 1f)!!
        assertTrue(again.recover)
        assertEquals(1, again.attempt)
    }
}

/** 缓冲卡住判定：读得进数据、没在等播放、换歌都不误判；一点数据都读不进超过时限才报，同一段只报一次。 */
class PlaybackBufferingStallDetectorTest {
    private val detector = PlaybackBufferingStallDetector()
    private val limit = PlaybackBufferingStallDetector.STALL_MS

    @Test fun noDataWhileWaitingIsReportedOnce() {
        assertNull(detector.observe(true, "a", 30_000L, 0L))
        assertNull(detector.observe(true, "a", 30_000L, limit - 1))
        val stall = detector.observe(true, "a", 30_000L, limit)
        assertNotNull(stall)
        assertEquals(limit, stall!!.elapsedMs)
        assertEquals(30_000L, stall.bufferedPositionMs)
        assertNull("同一段缓冲只报一次", detector.observe(true, "a", 30_000L, limit * 2))
    }

    @Test fun slowButMovingBufferIsNotAStall() {
        for (t in 0..30) assertNull(detector.observe(true, "a", 30_000L + t * 10L, t * 1_000L))
    }

    @Test fun notWaitingOrNewTrackRestartsTheWindow() {
        assertNull(detector.observe(true, "a", 0L, 0L))
        assertNull("暂停不算", detector.observe(false, "a", 0L, limit - 1))
        assertNull(detector.observe(true, "a", 0L, limit))
        assertNull("暂停后重新起算", detector.observe(true, "a", 0L, limit * 2 - 1))
        assertNull("换歌重新起算", detector.observe(true, "b", 0L, limit * 2))
        assertNotNull(detector.observe(true, "b", 0L, limit * 3))
        detector.reset()
        assertNull("重置后重新起算", detector.observe(true, "b", 0L, limit * 4))
    }
}

/** 卡住升级恢复记账：同一首最多两次，换别的歌出声后清零。 */
class PlaybackStuckRecoveryTest {
    @Test fun sameTrackIsLimitedUntilAnotherTrackPlays() {
        val recovery = PlaybackStuckRecovery()
        assertTrue(recovery.mayRecover("a"))
        recovery.playing("a")
        assertTrue("同一首恢复后又出声，不清零", recovery.mayRecover("a"))
        assertFalse(recovery.mayRecover("a"))
        recovery.playing("b")
        assertTrue("别的歌出声后切回来重新给机会", recovery.mayRecover("a"))
    }

    @Test fun differentTrackHasItsOwnBudget() {
        val recovery = PlaybackStuckRecovery(limit = 1)
        assertTrue(recovery.mayRecover("a"))
        assertFalse(recovery.mayRecover("a"))
        assertTrue(recovery.mayRecover("b"))
    }
}
