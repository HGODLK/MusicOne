package com.musicone

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricRubyMotionTest {
    private val lift = LyricWordBind(LyricWordProperty.Y, LyricWordSignal.PROGRESS, LyricBindCurve(listOf(0f, 1f), listOf(0f, -4f)))
    private fun anchor(vararg follows: LyricRubyFollow) = LyricRubyBinding(Offset.Zero, follows.toList())

    @Test fun rubyMovesExactlyWithItsWord() {
        val bindings = LyricWordBindings(listOf(lift))
        val ruby = lyricRubyPose(anchor(LyricRubyFollow(2, 1f, 0f, 1f, 300f)), bindings, 1f) { .5f }
        assertEquals(lyricWordPose(bindings.binds, .5f, 300f, 1f).yDp, ruby.yDp, 0f)
        assertEquals(1f, ruby.scaleX, 0f)
        assertEquals(1f, ruby.alpha, 0f)
    }

    @Test fun rubyAcrossWordsTakesTheWeightedAverage() {
        val ruby = lyricRubyPose(anchor(LyricRubyFollow(0, .25f, 0f, 1f, 0f), LyricRubyFollow(1, .75f, 0f, 1f, 0f)),
            LyricWordBindings(listOf(lift)), 1f) { if (it == 0) 1f else 0f }
        assertEquals(-1f, ruby.yDp, .001f)
    }

    @Test fun splitCharactersUseTheirOwnPartOfTheWord() {
        val second = anchor(LyricRubyFollow(0, 1f, .5f, 1f, 0f))
        val bindings = LyricWordBindings(listOf(lift), splitChars = true)
        assertEquals(0f, lyricRubyPose(second, bindings, 1f) { .5f }.yDp, 0f)
        assertEquals(-2f, lyricRubyPose(second, bindings, 1f) { .75f }.yDp, .001f)
    }

    @Test fun untimedWordsStayAtRest() {
        val ruby = lyricRubyPose(anchor(LyricRubyFollow(-1, 1f, 0f, 1f, 0f)), LyricWordBindings(listOf(lift)), 1f) { 1f }
        assertEquals(0f, ruby.yDp, 0f)
        assertEquals(1f, ruby.scaleY, 0f)
    }
}
