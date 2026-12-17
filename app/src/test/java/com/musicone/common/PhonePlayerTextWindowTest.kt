package com.musicone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePlayerTextWindowTest {
    @Test
    fun coverUsesWideWidthAndHeaderKeepsItsOwn() {
        var progress by mutableFloatStateOf(0f)
        val window = PhonePlayerTextWindow { progress }
        assertEquals(850, window.measure(850, 580))
        assertEquals(-1, window.visible.value)
        assertEquals(700, window.shown(700))

        progress = .5f
        assertEquals(850, window.measure(850, 580))
        assertEquals(715, window.visible.value)
        assertEquals(700, window.shown(700))
        assertEquals(715, window.shown(850))

        progress = 1f
        assertEquals(580, window.measure(850, 580))
        assertEquals(-1, window.visible.value)
    }

    /** 封面页放得下就不滚，收到页眉那么窄时才进跑马灯。 */
    @Test
    fun marqueeFollowsVisibleWidth() {
        var progress by mutableFloatStateOf(0f)
        val window = PhonePlayerTextWindow { progress }
        val marquee = SoftMarqueeState(keeps = true, handWindow = window.visible)
        marquee.resize(700, minOf(700, window.measure(850, 580)))
        assertFalse(marquee.overflows)
        progress = .2f
        assertFalse(marquee.overflows)
        assertEquals(700, marquee.effectiveWindow)
        progress = .8f
        assertTrue(marquee.overflows)
        progress = 1f
        marquee.resize(700, minOf(700, window.measure(850, 580)))
        assertTrue(marquee.overflows)
    }
}
