package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 媒体音量档位换算、跨档去重、静音、固定音量设备与监听开关。 */
class MediaVolumeControlTest {
    internal class FakeMediaVolumePlatform : MediaVolumePlatform {
        var min = 0
        var max = 15
        var value = 8
        var muted = false
        var fixed = false
        var local = false
        val writes = mutableListOf<Int>()
        var observing = false
        var onChange: (() -> Unit)? = null

        override fun read() = MediaVolumeLevel(value, min, max, muted, local)

        override fun writeStep(step: Int): Boolean {
            writes += step
            if (fixed && !local) return false
            value = step.coerceIn(min, max)
            muted = false
            return true
        }

        override fun startObserving(onChange: () -> Unit) {
            observing = true
            this.onChange = onChange
        }

        override fun stopObserving() {
            observing = false
            onChange = null
        }

        fun external(step: Int, nowMuted: Boolean = muted) {
            value = step.coerceIn(min, max)
            muted = nowMuted
            onChange?.invoke()
        }
    }

    @Test fun minimumVolumeAboveZeroStillFillsFullRange() {
        assertEquals(.6f, mediaVolumeFraction(8, 2, 12), .0001f)
        assertEquals(0f, mediaVolumeFraction(2, 2, 12), 0f)
        assertEquals(1f, mediaVolumeFraction(12, 2, 12), 0f)
        assertEquals(2, mediaVolumeStep(0f, 2, 12))
        assertEquals(7, mediaVolumeStep(.5f, 2, 12))
        assertEquals(12, mediaVolumeStep(1f, 2, 12))
        assertEquals(12, mediaVolumeStep(9f, 2, 12))
        assertEquals(2, mediaVolumeStep(-1f, 2, 12))
    }

    @Test fun stepGateSkipsRepeatedStepAcrossDrag() {
        val platform = FakeMediaVolumePlatform().apply { min = 0; max = 10; value = 5 }
        val controller = MediaVolumeController(platform)
        val gate = VolumeStepGate()
        gate.start(controller.level())
        val targets = listOf(.51f, .54f, .56f, .58f, .52f, .49f).mapNotNull { gate.next(it, controller.level()) }
        assertEquals(listOf(6, 5), targets)
        targets.forEach(controller::writeStep)
        assertEquals(listOf(6, 5), platform.writes)
    }

    @Test fun mutedVolumeShowsZeroAndRewritesToUnmute() {
        val platform = FakeMediaVolumePlatform().apply { min = 0; max = 10; value = 5; muted = true }
        val controller = MediaVolumeController(platform)
        assertEquals(0f, controller.level().fraction, 0f)
        val gate = VolumeStepGate()
        gate.start(controller.level())
        assertEquals(5, gate.next(.5f, controller.level()))
        assertTrue(controller.writeStep(5))
        assertFalse(platform.muted)
        assertEquals(.5f, controller.level().fraction, .0001f)
    }

    @Test fun fixedDeviceWithoutLocalGainReportsNoChange() {
        val platform = FakeMediaVolumePlatform().apply { min = 0; max = 15; value = 9; fixed = true }
        val controller = MediaVolumeController(platform)
        val before = controller.level()
        assertFalse(controller.writeStep(3))
        assertEquals(9, controller.level().value)
        assertEquals(before.fraction, controller.level().fraction, 0f)
        // USB 独占退回本地档位时同一个写入会真正改变实际音量。
        platform.local = true
        platform.fixed = true
        assertTrue(controller.writeStep(3))
        assertEquals(3, controller.level().value)
        assertEquals(.2f, controller.level().fraction, .0001f)
        assertTrue(controller.level().local)
    }

    @Test fun usbLocalLevelUsesItsOwnRangeAndDrivesEffectiveVolume() {
        val platform = FakeMediaVolumePlatform().apply { min = 0; max = 15; value = 6; local = true }
        val controller = MediaVolumeController(platform)
        assertEquals(.4f, controller.level().fraction, .0001f)
        assertTrue(controller.writeStep(12))
        assertEquals(.8f, controller.level().fraction, .0001f)
        assertEquals(listOf(12), platform.writes)
    }

    @Test fun listenersOnlyRegisteredWhileObserved() {
        val platform = FakeMediaVolumePlatform()
        val controller = MediaVolumeController(platform)
        assertFalse(platform.observing)
        assertEquals(0, controller.observerCount())
        var changed = 0
        val listener: () -> Unit = { changed++ }
        controller.addObserver(listener)
        assertTrue(platform.observing)
        assertEquals(1, controller.observerCount())
        platform.external(4)
        assertEquals(1, changed)
        controller.removeObserver(listener)
        assertFalse(platform.observing)
        assertEquals(0, controller.observerCount())
        assertTrue(mscsVolumeSignalActive(true, true))
        assertFalse(mscsVolumeSignalActive(false, true))
        assertFalse(mscsVolumeSignalActive(true, false))
        assertNull(platform.onChange)
    }

    @Test fun draggingStateTracksPressCount() {
        val controller = MediaVolumeController(FakeMediaVolumePlatform())
        assertFalse(controller.dragging.value)
        controller.beginPress()
        assertTrue(controller.dragging.value)
        controller.beginPress()
        controller.endPress()
        assertTrue(controller.dragging.value)
        controller.endPress()
        assertFalse(controller.dragging.value)
        controller.endPress()
        assertFalse(controller.dragging.value)
    }
}
