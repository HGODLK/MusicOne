package com.musicone

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricWordEffectsTest {
    private fun bind(property: LyricWordProperty, source: LyricWordSignal, vararg points: Pair<Float, Float>) =
        LyricWordBind(property, source, LyricBindCurve(points.map { it.first }, points.map { it.second }))

    @Test fun curveInterpolatesBetweenPointsAndHoldsEnds() {
        val curve = LyricBindCurve(listOf(-2f, 0f, 4f), listOf(10f, 0f, 40f))
        assertEquals(10f, curve.at(-9f), 0f)
        assertEquals(5f, curve.at(-1f), .0001f)
        assertEquals(20f, curve.at(2f), .0001f)
        assertEquals(40f, curve.at(99f), 0f)
    }

    @Test fun poseMultipliesFactorsOfOnePropertyAndScalesAxesSeparately() {
        val binds = listOf(
            bind(LyricWordProperty.SCALE_X, LyricWordSignal.PROGRESS, 0f to 1f, 1f to 1.2f),
            bind(LyricWordProperty.SCALE_Y, LyricWordSignal.PROGRESS, 0f to 1f, 1f to .9f),
            bind(LyricWordProperty.GLOW, LyricWordSignal.ACTIVE, 0f to 0f, 1f to 12f),
            bind(LyricWordProperty.GLOW, LyricWordSignal.DURATION, 300f to 0f, 900f to 1f))
        val short = lyricWordPose(binds, .5f, 300f, 1f)
        val long = lyricWordPose(binds, .5f, 900f, 1f)
        assertEquals(0f, short.glowDp, .0001f)
        assertEquals(12f, long.glowDp, .001f)
        assertEquals(1.1f, long.scaleX, .0001f)
        assertEquals(.95f, long.scaleY, .0001f)
        assertEquals(0f, long.yDp, 0f)
    }

    @Test fun heldPoseReturnsToRestAsTheLineLeaves() {
        val binds = listOf(bind(LyricWordProperty.Y, LyricWordSignal.PROGRESS, 0f to 0f, 1f to -3f))
        assertEquals(-3f, lyricWordPose(binds, 1f, 0f, 1f).yDp, 0f)
        assertEquals(-1.5f, lyricWordPose(binds, 1f, 0f, .5f).yDp, 0f)
        assertEquals(0f, lyricWordPose(binds, 1f, 0f, 0f).yDp, 0f)
    }

    @Test fun softEdgeDefaultsToClassicAndZeroIsNearlyHard() {
        assertEquals(LYRIC_WORD_SWEEP_WIDTH, lyricWordSweepWidth(null, 200f), 0f)
        assertEquals(.1f, lyricWordSweepWidth(20f, 200f), .0001f)
        val hard = lyricWordSweepWidth(0f, 200f)
        assertEquals(1f, lyricWordSweepAlpha(.5f, .49f, 1f, true, hard), .0001f)
        assertEquals(.7f, lyricWordSweepAlpha(.5f, .51f, 1f, true, hard), .0001f)
        assertEquals(.7f, lyricWordSweepAlpha(0f, 0f, 1f, true, hard), .0001f)
        assertEquals(1f, lyricWordSweepAlpha(1f, 1f, 1f, true, hard), .0001f)
    }

    @Test fun glowMixPassesThroughEveryLevelContinuously() {
        assertEquals(-1 to 0f, lyricGlowMix(0f, 12f))
        assertEquals(-1 to .5f, lyricGlowMix(1.5f, 12f))
        assertEquals(2 to 1f, lyricGlowMix(12f, 12f))
    }

    @Test fun clustersKeepAccentsEmojiAndJoinedScriptsWhole() {
        assertEquals(listOf(0..0, 1..1, 2..2, 3..4), lyricCharacterClusters("love ", 0, 5))
        assertEquals(2, lyricCharacterClusters("éa", 0, 3).size)
        assertEquals(2, lyricCharacterClusters("a😀", 0, 3).size)
        assertTrue(lyricCharacterClusters("سلام", 0, 4).isEmpty())
        assertTrue(lyricCharacterClusters("a", 0, 1).isEmpty())
    }

    private fun part(rtl: Boolean) = LyricWordRenderPart(0, Path(), Rect(10f, 0f, 110f, 20f), TextRange(0, 3),
        .5f, 1f, rtl, 10f, 110f)

    private val boxes = listOf(Rect(10f, 0f, 30f, 20f), Rect(30f, 0f, 70f, 20f), Rect(70f, 0f, 110f, 20f))

    @Test fun piecesTileTheWordAndShareProgressByWidth() {
        val pieces = lyricWordPieces(part(rtl = false), boxes)
        assertEquals(listOf(10f, 30f, 70f), pieces.map { it.bounds.left })
        assertEquals(110f, pieces.last().bounds.right, 0f)
        pieces.zipWithNext().forEach { (a, b) ->
            assertEquals(a.bounds.right, b.bounds.left, 0f)
            assertEquals(a.end, b.start, .0001f)
        }
        assertEquals(.5f, pieces.first().start, 0f)
        assertEquals(.6f, pieces.first().end, .0001f)
        assertEquals(1f, pieces.last().end, 0f)
    }

    @Test fun rtlPiecesStartFromTheRightAndUnreliableBoxesFallBack() {
        val pieces = lyricWordPieces(part(rtl = true), boxes)
        assertEquals(.5f, pieces.last().start, .0001f)
        assertEquals(1f, pieces.first().end, .0001f)
        assertTrue(lyricWordPieces(part(rtl = false), listOf(boxes[0], Rect.Zero)).isEmpty())
        assertTrue(lyricWordPieces(part(rtl = false), listOf(boxes[0], boxes[0])).isEmpty())
    }
}
