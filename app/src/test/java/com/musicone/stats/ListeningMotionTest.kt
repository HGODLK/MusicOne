package com.musicone.stats

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningMotionTest {
    @Test fun morphContinuesFromTheValueOnScreen() {
        val morph = StatMorph(listOf(0f, 1f))
        morph.begin(listOf(1f, 0f))
        assertEquals(0f, morph[0], 0f)
        morph.advance(.25f)
        assertEquals(.25f, morph[0], .0001f)
        // 中途换目标，第一帧不能跳。
        morph.begin(listOf(.5f, .5f, 1f))
        assertEquals(.25f, morph[0], .0001f)
        assertEquals(.75f, morph[1], .0001f)
        assertEquals(0f, morph[2], 0f)
        morph.advance(1f)
        assertEquals(listOf(.5f, .5f, 1f), List(3) { morph[it] })
    }

    @Test fun tabBlockSlidesBetweenNeighbours() {
        val bounds = listOf(Rect(0f, 0f, 40f, 44f), Rect(48f, 0f, 108f, 44f))
        assertEquals(bounds[0], statTabBounds(bounds, 0f))
        assertEquals(Rect(24f, 0f, 74f, 44f), statTabBounds(bounds, .5f))
        assertEquals(bounds[1], statTabBounds(bounds, 3f))
        assertEquals(Rect.Zero, statTabBounds(emptyList(), 0f))
    }

    @Test fun rowKeepsItsPlaceWhenOrderChangesMidway() {
        val slot = StatRowSlot()
        slot.place(StatReorderPass(false), 0f)
        assertEquals(0f, slot.offset(), 0f)
        assertEquals(1f, slot.alpha(), 0f)
        val down = StatReorderPass(true)
        slot.place(down, 100f)
        assertEquals(-100f, slot.offset(), 0f)
        down.progress = .6f
        assertEquals(-40f, slot.offset(), .001f)
        // 画面上在 60，改去 20：起点仍是 60。
        val up = StatReorderPass(true)
        slot.place(up, 20f)
        assertEquals(40f, slot.offset(), .001f)
        assertTrue(slot.movingUp)
        up.progress = 1f
        assertEquals(0f, slot.offset(), 0f)
    }

    @Test fun rowsFadeInAndOutWithoutJumps() {
        val enter = StatReorderPass(true)
        val slot = StatRowSlot()
        slot.place(enter, 50f)
        assertEquals(0f, slot.alpha(), 0f)
        assertEquals(0f, slot.offset(), 0f)
        enter.progress = .65f
        val seen = slot.alpha()
        val leave = StatReorderPass(true)
        slot.place(leave, null)
        assertEquals(50, slot.restingY())
        assertEquals(seen, slot.alpha(), .001f)
        leave.progress = 1f
        assertEquals(0f, slot.alpha(), 0f)
    }

    @Test fun duplicateNamesStayDistinct() {
        val keys = statUniqueKeys(listOf("本地", "QQ", "本地"))
        assertEquals(3, keys.toSet().size)
        assertEquals("本地", keys[0])
    }
}
