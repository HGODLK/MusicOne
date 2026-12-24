package com.musicone

import org.junit.Assert.*
import org.junit.Test

class MarqueeTurnHandoffTest {
    private val moving = SoftMarqueeTurnSnapshot("标题", 60f, 300, 180)
    private val still = SoftMarqueeTurnSnapshot("歌手", 0f, 200, 200)

    @Test fun movingToMovingKeepsCharacterAndLoopDistance() {
        assertEquals(90f, marqueeTurnOffset(moving, 450, 240, 240f, 1f), .01f)
        val ending = moving.copy(offset = 350f)
        assertEquals(315f, marqueeTurnOffset(ending, 300, 75, 75f, 1f), .01f)
    }

    @Test fun movingToStillFinishesAtTheNearestCopy() {
        assertEquals(30f, marqueeTurnOffset(moving, 300, 300, 240f, .5f), .01f)
        assertEquals(0f, marqueeTurnOffset(moving, 300, 300, 300f, 1f), .01f)
        val state = SoftMarqueeState(true)
        state.resize(300, 300)
        state.finishTurn(moving.copy(offset = 350f))
        assertEquals(0f, state.offset, .01f)
    }

    @Test fun stillToMovingShrinksWindowBeforeScrolling() {
        assertEquals(200f, marqueeVisibleWidth(still, 200, 120, 0f), .01f)
        assertEquals(160f, marqueeVisibleWidth(still, 200, 120, .5f), .01f)
        assertEquals(0f, marqueeTurnOffset(still, 200, 120, 120f, 1f), .01f)
    }

    @Test fun stillToStillKeepsFullWindow() {
        assertEquals(200f, marqueeVisibleWidth(still, 200, 200, .5f), .01f)
        assertEquals(0f, marqueeTurnOffset(still, 200, 200, 200f, .5f), .01f)
    }
}
