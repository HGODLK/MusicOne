package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioEffectSliderScaleTest {
    private val gain = AudioEffectSliderScale.GAIN

    @Test fun dragPositionFollowsFingerWithoutStepJumps() {
        // 手指在 0.5dB 台阶之间移动时，显示位置连续变化，不跳档
        assertEquals(.8f, gain.dragFraction(.8f), 1e-6f)
        assertEquals(.79f, gain.dragFraction(.79f), 1e-6f)
        assertEquals(gain.value(.8f), gain.value(.79f), 0.0)
    }

    @Test fun dragPositionSnapsOnlyInsideTheMagnetZone() {
        // ±12dB 下 0.01 约 0.24dB，落在磁吸区内显示为中线；离开磁吸区后恢复跟手
        assertEquals(.5f, gain.dragFraction(.51f), 1e-6f)
        assertEquals(0.0, gain.value(.51f), 0.0)
        assertEquals(.6f, gain.dragFraction(.6f), 1e-6f)
    }

    @Test fun dragPositionIsClampedToTrack() {
        assertEquals(0f, gain.dragFraction(-.2f), 0f)
        assertEquals(1f, gain.dragFraction(1.3f), 0f)
        assertEquals(.3f, AudioEffectSliderScale.PEQ_FREQUENCY.dragFraction(.3f), 1e-6f)
    }
}
