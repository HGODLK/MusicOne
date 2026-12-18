package com.musicone.sourceintegration

import com.musicone.playerpage.PlayerSharedScale
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.musicone.MotionAnchor
import com.musicone.PageMotion
import com.musicone.PhonePlayerFlightRotation
import com.musicone.PhonePlayerTurn
import com.musicone.PhoneTurnPose
import com.musicone.phonePlayerFlightRotate
import com.musicone.playerSurfaceFlightState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePlayerTurnHandoffTest {
    private val host = Rect(0f, 24f, 500f, 1024f)
    private val bar = Rect(20f, 904f, 480f, 984f)
    private val source = Rect(32f, 916f, 88f, 972f)

    /** 横竖屏各转到一半时收起：第一帧必须正好停在眼前的位置，收到底必须正好落回播放条。 */
    @Test fun closingMidTurnStartsFromTheVisiblePoseAndLandsOnTheBar() = runBlocking {
        for (target in listOf(90, -90, 0)) for (scale in PlayerSharedScale.entries) {
            val frames = Frames(this)
            try {
                val from = if (target == 0) 90 else 0
                val turn = PhonePlayerTurn(frames.scope)
                val token = Any()
                val size = Size(200f, 200f)
                val origins = mapOf(0 to Offset(150f, 160f), 90 to Offset(460f, 300f), -90 to Offset(60f, 700f))
                fun pose(rotation: Int): PhoneTurnPose {
                    val origin = origins.getValue(rotation)
                    val fraction = Offset(if (scale == PlayerSharedScale.UNIFORM) 0f else .5f, .5f)
                    val pivot = origin + phonePlayerFlightRotate(
                        Offset(size.width * fraction.x, size.height * fraction.y), Offset.Zero, rotation.toFloat())
                    return PhoneTurnPose(pivot, size, rotation.toFloat(), fraction)
                }
                turn.reset(from)
                turn.register("art", token, pose(from), from)
                turn.begin(target)
                turn.register("art", token, pose(target), target)
                frames.advance(8)
                assertTrue(turn.isTurning)

                val motion = PageMotion(frames.scope, true, 320, 280).apply {
                    updateHost(host)
                    sources["surface"] = MotionAnchor(bar)
                    targets["surface"] = MotionAnchor(host)
                }
                val side = PhonePlayerFlightRotation(frames.scope)
                val handoff = SourcePlayerTurnHandoff().apply { attach(turn) { if (it == "cover") "art" else null } }
                assertTrue(handoff.begin(side))
                val seen = requireNotNull(turn.currentPose("art"))
                assertTrue(motion.beginDrag())
                val flight = SourcePlayerFlight(motion, target, side, playerSurfaceFlightState(motion, side, target))
                assertTrue(flight.rotated)

                fun drawn(progress: Float): List<Offset> {
                    motion.dragTo(progress)
                    val origin = origins.getValue(target)
                    val shared = sourcePlayerSharedPose(source, 16f, origin, size, target, progress, scale, 12f,
                        flight.element("cover", source, origin, size), flight.liveScale("cover", size))
                    return listOf(Offset.Zero, Offset(size.width, 0f), Offset(size.width, size.height), Offset(0f, size.height)).map {
                        val local = shared.translation + phonePlayerFlightRotate(
                            Offset(it.x * shared.scaleX, it.y * shared.scaleY), Offset.Zero, shared.rotation)
                        origin + phonePlayerFlightRotate(local, Offset.Zero, target.toFloat())
                    }
                }
                near(corners(seen), drawn(1f))
                near(listOf(source.topLeft, source.topRight, source.bottomRight, source.bottomLeft), drawn(0f))
                // 定住以后转屏不再自己往前走。
                frames.advance(20)
                assertEquals(seen.rotation, turn.currentPose("art")!!.rotation, 0f)
                side.complete()
                assertFalse(side.handoffActive)
                frames.advance(240)
                assertEquals(target.toFloat(), turn.currentPose("art")!!.rotation, .05f)
            } finally { coroutineContext.cancelChildren() }
        }
    }

    @Test fun nothingIsTakenOverWhenThePageIsNotTurning() = runBlocking {
        val frames = Frames(this)
        try {
            val side = PhonePlayerFlightRotation(frames.scope)
            val handoff = SourcePlayerTurnHandoff()
            assertFalse(handoff.begin(side))
            val turn = PhonePlayerTurn(frames.scope)
            turn.reset(0)
            handoff.attach(turn) { it }
            assertFalse(handoff.begin(side))
            assertFalse(handoff.begin(null))
            assertFalse(side.handoffActive)
            handoff.detach(turn)
            assertFalse(handoff.turning)
        } finally { coroutineContext.cancelChildren() }
    }

    @Test fun inputDuringTheTransitionIsIgnoredInsteadOfThrowing() {
        assertTrue(sourcePlayerAcceptsInput(interactive = true, expanded = true, failed = false))
        assertFalse(sourcePlayerAcceptsInput(interactive = false, expanded = true, failed = false))
        assertFalse(sourcePlayerAcceptsInput(interactive = true, expanded = false, failed = false))
        assertFalse(sourcePlayerAcceptsInput(interactive = true, expanded = true, failed = true))
    }

    @Test fun nonSquareArtworkSlotCropsToLiveScreenAspectWhenLandingOnSquareBar() {
        // 宽幅与竖幅自定义封面槽位落地到 48x48 迷你条时，实时屏幕宽高比均收敛为 1:1，裁切区域与迷你条完全一致。
        val barSide = 48f
        for (slot in listOf(Size(972f, 500f), Size(500f, 972f), Size(972f, 1005.6f))) {
            val landingStretch = Offset(barSide / slot.width, barSide / slot.height)
            val aspect = requireNotNull(hostFlightAspectRatio(slot, landingStretch))
            assertEquals(1f, aspect, 1e-4f)
            val (squareOffset, squareSize) = com.musicone.coverBitmapSourceRect(1000, 1000, aspect)
            assertEquals(0, squareOffset.x)
            assertEquals(0, squareOffset.y)
            assertEquals(1000, squareSize.width)
            assertEquals(1000, squareSize.height)
            // 非正方形原图（16:9）落地到正方形迷你条时，也严格居中裁为正方形。
            val (wideOffset, wideSize) = com.musicone.coverBitmapSourceRect(1600, 900, aspect)
            assertEquals(350, wideOffset.x)
            assertEquals(0, wideOffset.y)
            assertEquals(900, wideSize.width)
            assertEquals(900, wideSize.height)
        }
    }

    @Test fun faceTransformSettlesSmoothlyBeforeLandingTail() {
        assertEquals(0f, com.musicone.playerstyle.mscsFaceTransformAmount(0f), 1e-5f)
        assertEquals(0f, com.musicone.playerstyle.mscsFaceTransformAmount(.12f), 1e-5f)
        val mid = com.musicone.playerstyle.mscsFaceTransformAmount(.56f)
        assertEquals(.5f, mid, 1e-4f)
        assertEquals(1f, com.musicone.playerstyle.mscsFaceTransformAmount(1f), 1e-5f)
    }

    private fun corners(pose: PhoneTurnPose): List<Offset> {
        val start = pose.pivot - Offset(pose.size.width * pose.pivotFraction.x, pose.size.height * pose.pivotFraction.y)
        return listOf(start, start + Offset(pose.size.width, 0f), start + Offset(pose.size.width, pose.size.height),
            start + Offset(0f, pose.size.height)).map { phonePlayerFlightRotate(it, pose.pivot, pose.rotation) }
    }

    private fun near(expected: List<Offset>, actual: List<Offset>) = expected.zip(actual).forEach { (a, b) ->
        assertEquals("$expected / $actual", a.x, b.x, .2f)
        assertEquals("$expected / $actual", a.y, b.y, .2f)
    }

    private class Frames(parent: CoroutineScope) {
        private val clock = BroadcastFrameClock()
        val scope = CoroutineScope(parent.coroutineContext + clock)
        private var time = 0L

        suspend fun advance(count: Int) = repeat(count) {
            yield()
            time += 16_666_667L
            clock.sendFrame(time)
            Snapshot.sendApplyNotifications()
            yield()
        }
    }
}
