package com.musicone

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LyricWindowStandbyTest {
    private fun presentation(duration: Long = 200_000L) = LyricPresentation("next", MusicSource.QQ, duration,
        listOf(TimedLyric(1_000L, "第一句"), TimedLyric(4_000L, "第二句")))

    /** 保持期超过 3 秒后接用预建窗口，不能因为创建时开始的计时已用完而立即超时降级为渐变。 */
    @Test fun takeoverRestartsPreparationBudgetAndAdmitsAllRows() = runBlocking {
        var now = 0L
        val budget = LyricPreparationBudget({ now })
        now += 5_000_000_000L
        assertEquals(0L, budget.remainingMillis())
        budget.restart()
        assertEquals(3_000L, budget.remainingMillis())

        val standby = LyricWindowStandby()
        standby.prepare(presentation(), 1f)
        val window = checkNotNull(standby.window)
        assertFalse(window.rowAdmission.admits(0))
        // 起播后时长被修正也照样接用，并改绑到最新目标。
        val target = presentation(duration = 201_000L)
        assertSame(window, standby.match(target, 1f))
        assertEquals(target, window.presentation)
        assertTrue(window.rowAdmission.admits(100))
        assertNull(standby.match(target, 2f))
        assertTrue(standby.keepsTrack("next"))
    }

    /** 预建窗口每帧只放行两行，放到上限后全部放行。 */
    @Test fun admissionGrowsTwoRowsPerFrame() = runBlocking {
        val clock = BroadcastFrameClock()
        val admission = LyricRowAdmission().apply { restrict() }
        val job = launch(clock) { admission.grow(6) }
        var time = 0L
        suspend fun frame() { yield(); time += 8_333_333L; clock.sendFrame(time); yield() }
        assertFalse(admission.admits(0))
        frame()
        assertTrue(admission.admits(1))
        assertFalse(admission.admits(2))
        repeat(3) { frame() }
        job.join()
        assertTrue(admission.admits(1_000))
    }

    /** 预建只在两句之间的空档进行：刚切句或下一句马上到时都要等。 */
    @Test fun quietGapAvoidsLineSteps() {
        val lines = listOf(1_000L, 4_000L, 4_800L)
        assertTrue(lyricQuietGap(lines, 2_000L))
        assertFalse(lyricQuietGap(lines, 1_300L))
        assertFalse(lyricQuietGap(lines, 3_500L))
        assertFalse(lyricQuietGap(lines, 4_200L))
        assertTrue(lyricQuietGap(lines, 6_000L))
        assertFalse(lyricQuietGap(lines, 500L))
        assertTrue(lyricQuietGap(lines, 0L))
    }
}
