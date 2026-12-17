package com.musicone

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class PhoneCustomPlayerRotationTest {
    @Test fun customRotationFollowsSensorDirectionOnlyWhenPortraitLockAllowsIt() = runBlocking {
        val presentation = PhonePlayerPresentation(this).apply {
            isPhone = true
        }
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(90, presentation.customRotation)
        presentation.customLandscapeAllowed = false
        assertEquals(0, presentation.customRotation)
        presentation.updateCustomPresentation(-90, mounted = true)
        assertEquals(0, presentation.customRotation)
        presentation.customLandscapeAllowed = true
        assertEquals(-90, presentation.customRotation)
        presentation.isPhone = false
        assertEquals(0, presentation.customRotation)
    }

    @Test fun portraitLockAlsoResetsMountedCustomPresentationAndOpeningTarget() = runBlocking {
        val presentation = PhonePlayerPresentation(this).apply {
            isPhone = true
            customPlayer = true
            nativeOrientation = PhonePlayerNativeOrientation(90, true)
        }
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(90, presentation.rotationDegrees)
        presentation.customLandscapeAllowed = false
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(0, presentation.rotationDegrees)
        presentation.prepareOpen()
        assertEquals(0, presentation.rotationDegrees)
        presentation.customLandscapeAllowed = true
        presentation.nativeOrientation = PhonePlayerNativeOrientation(-90, true)
        presentation.updateCustomPresentation(-90, mounted = true)
        assertEquals(-90, presentation.rotationDegrees)
        presentation.prepareOpen()
        assertEquals(-90, presentation.rotationDegrees)
    }

    @Test fun bothLandscapeDirectionsAnimateContinuouslyAndInterruptionsKeepMomentum() = runBlocking {
        val frames = Frames(CoroutineScope(coroutineContext))
        try {
            val rotation = PhoneCustomPlayerRotation(frames.scope, 0)
            rotation.retarget(90)
            frames.advance(6)
            val beforeReverse = rotation.currentAngle
            assertTrue("起步后应在途中：$beforeReverse", beforeReverse > 0f && beforeReverse < 90f)
            rotation.retarget(-90)
            assertEquals(-90, rotation.targetRotation)
            frames.advance(1)
            assertEquals(beforeReverse, rotation.currentAngle, .001f)
            frames.advance(1)
            // 打断后仍保留原方向速度，不能从当前角度直接向下跳。
            assertTrue("打断应保留原速度：$beforeReverse -> ${rotation.currentAngle}",
                rotation.currentAngle > beforeReverse)
            frames.advance(6)
            val afterReverse = rotation.currentAngle
            assertTrue("应已反向：$beforeReverse -> $afterReverse", afterReverse < beforeReverse)
            rotation.retarget(90)
            assertEquals(afterReverse, rotation.currentAngle, .001f)
            frames.advance(240)
            assertEquals(90f, rotation.currentAngle, .1f)
            assertFalse(rotation.moving)
            rotation.retarget(-90)
            frames.advance(240)
            assertEquals(-90f, rotation.currentAngle, .1f)
            rotation.retarget(0)
            frames.advance(240)
            assertEquals(0f, rotation.currentAngle, .1f)
        } finally {
            coroutineContext.cancelChildren()
        }
    }

    @Test fun reducedMotionSnapsBothLandscapeDirectionsWithoutWaitingForFrames() = runBlocking {
        val previous = ExperiencePreferences.options
        val frames = Frames(CoroutineScope(coroutineContext))
        try {
            ExperiencePreferences.update(previous.copy(reduceMotion = true))
            val rotation = PhoneCustomPlayerRotation(frames.scope, 0)
            rotation.retarget(90)
            frames.advance(1)
            assertEquals(90f, rotation.currentAngle, 0f)
            rotation.retarget(-90)
            frames.advance(1)
            assertEquals(-90f, rotation.currentAngle, 0f)
            rotation.retarget(0)
            frames.advance(1)
            assertEquals(0f, rotation.currentAngle, 0f)
        } finally {
            ExperiencePreferences.update(previous)
            coroutineContext.cancelChildren()
        }
    }

    @Test fun targetFormsSwapSizeAndIntermediateAnglesStillCoverEveryHostCorner() {
        val portrait = phoneCustomPlayerChildSize(400, 800, 0)
        assertEquals(400, portrait.width)
        assertEquals(800, portrait.height)
        for (direction in listOf(-90, 90)) {
            val landscape = phoneCustomPlayerChildSize(400, 800, direction)
            assertEquals(800, landscape.width)
            assertEquals(400, landscape.height)
        }
        for (landscape in listOf(false, true)) {
            val contentWidth = if (landscape) 800f else 400f
            val contentHeight = if (landscape) 400f else 800f
            val hostWidth = if (landscape) contentHeight else contentWidth
            val hostHeight = if (landscape) contentWidth else contentHeight
            val restingAngles = if (landscape) listOf(-90f, 90f) else listOf(0f)
            for (angle in restingAngles)
                assertEquals(1f, phoneCustomPlayerCoverScale(angle, contentWidth, contentHeight, landscape), .0001f)
            // 正反横屏互转经过 0 度时，横屏内容也需要放大到覆盖整个竖屏窗口。
            if (landscape) assertEquals(2f,
                phoneCustomPlayerCoverScale(0f, contentWidth, contentHeight, true), .0001f)
            for (angle in listOf(-89f, -45f, 45f, 89f)) {
                val scale = phoneCustomPlayerCoverScale(angle, contentWidth, contentHeight, landscape)
                assertTrue("angle=$angle landscape=$landscape scale=$scale", scale > 1f)
                val radians = angle * Math.PI / 180.0
                for ((x, y) in listOf(
                    -hostWidth / 2f to -hostHeight / 2f, hostWidth / 2f to -hostHeight / 2f,
                    -hostWidth / 2f to hostHeight / 2f, hostWidth / 2f to hostHeight / 2f,
                )) {
                    // 把窗口角点反转到内容本地坐标，验证缩放后的内容仍能覆盖。
                    val localX = x * cos(radians) + y * sin(radians)
                    val localY = -x * sin(radians) + y * cos(radians)
                    assertTrue(abs(localX) <= contentWidth / 2f * scale + .001f)
                    assertTrue(abs(localY) <= contentHeight / 2f * scale + .001f)
                }
            }
        }
    }

    private class Frames(parent: CoroutineScope) {
        private val clock = BroadcastFrameClock()
        val scope = CoroutineScope(parent.coroutineContext + clock)
        private var time = 0L

        suspend fun advance(count: Int) {
            repeat(count) {
                yield()
                time += 16_666_667L
                clock.sendFrame(time)
                Snapshot.sendApplyNotifications()
                yield()
            }
        }
    }
}
