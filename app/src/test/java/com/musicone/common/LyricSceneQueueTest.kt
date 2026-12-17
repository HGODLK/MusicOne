package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSceneQueueTest {
    @Test
    fun focusedRowBuildsFirstAndOthersTakeOneFrameEach() {
        val frames = ArrayDeque<() -> Unit>()
        val queue = LyricSceneQueue { frames.addLast(it) }
        // 第一帧：上一句先画，也要让给当前句。
        assertFalse(queue.admit(focused = false, asked = false))
        assertTrue(queue.admit(focused = true, asked = false))
        assertFalse(queue.admit(focused = false, asked = false))
        assertEquals(1, frames.size)
        // 第二帧只放行一句，第三帧轮到剩下的。
        frames.removeFirst()()
        assertTrue(queue.admit(focused = false, asked = true))
        assertFalse(queue.admit(focused = false, asked = true))
        frames.removeFirst()()
        assertTrue(queue.admit(focused = false, asked = true))
    }

    @Test
    fun glowFadesInOnlyWhenItWasLate() {
        assertEquals(1f, lyricGlowReveal(false, 100L, 100L), 0f)
        assertEquals(0f, lyricGlowReveal(true, 100L, 100L), 0f)
        assertEquals(.5f, lyricGlowReveal(true, 0L, LYRIC_GLOW_REVEAL_NANOS / 2), .001f)
        assertEquals(1f, lyricGlowReveal(true, 0L, LYRIC_GLOW_REVEAL_NANOS * 3), 0f)
    }
}
