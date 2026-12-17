package com.musicone.sourceintegration

import com.musicone.playerpage.PlayerSharedScale
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.musicone.MotionAnchor
import com.musicone.PageMotion
import com.musicone.PhonePlayerFlightGeometry
import com.musicone.PhonePlayerFlightRotation
import com.musicone.phonePlayerFlightRotate
import com.musicone.playerSurfaceFlightState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePlayerFlightTest {
    private val host = Rect(0f, 24f, 500f, 1024f)
    private val bar = Rect(20f, 904f, 480f, 984f)

    private fun flight(scope: CoroutineScope, rotation: Int): SourcePlayerFlight {
        val motion = PageMotion(scope, true, 320, 280).apply {
            updateHost(host)
            sources["surface"] = MotionAnchor(bar)
            targets["surface"] = MotionAnchor(host)
            beginDrag()
        }
        val side = PhonePlayerFlightRotation(scope)
        return SourcePlayerFlight(motion, rotation, side, playerSurfaceFlightState(motion, side, rotation))
    }

    @Test fun portraitAndTabletKeepTheStraightFlight() = runBlocking {
        val portrait = flight(this, 0)
        assertFalse(portrait.rotated)
        assertNull(portrait.outline(Size(500f, 1000f)))
        assertNull(portrait.element("cover", Rect(32f, 916f, 88f, 972f), Offset(50f, 100f), Size(300f, 300f)))
        val tablet = SourcePlayerFlight(portrait.motion, 0, null, mutableStateOf(null))
        assertFalse(tablet.rotated)
    }

    @Test fun landscapeOutlineStartsOnTheBarAndEndsAsTheWholePage() = runBlocking {
        for (rotation in listOf(90, -90)) {
            val flight = flight(this, rotation)
            val page = Size(host.height, host.width)
            flight.motion.dragTo(1f)
            near(Rect(Offset.Zero, page), corners(flight.outline(page)!!))
            flight.motion.dragTo(0f)
            // 页面坐标转回物理窗口后，起点必须正好是播放条。
            val physical = corners(flight.outline(page)!!).map {
                host.center + phonePlayerFlightRotate(it - Offset(page.width / 2f, page.height / 2f),
                    Offset.Zero, rotation.toFloat())
            }
            near(bar, physical)
        }
    }

    @Test fun landscapeArtworkLandsOnBothEndpoints() = runBlocking {
        for (rotation in listOf(90, -90)) {
            val flight = flight(this, rotation)
            val source = Rect(32f, 916f, 88f, 972f)
            val origin = Offset(260f, 300f)
            val size = Size(200f, 200f)
            for (progress in listOf(0f, 1f)) {
                flight.motion.dragTo(progress)
                val geometry = flight.element("cover", source, origin, size)!!
                val pose = sourcePlayerSharedPose(source, 8f, origin, size, rotation, progress,
                    PlayerSharedScale.STRETCH, 12f, geometry)
                val physical = listOf(Offset.Zero, Offset(size.width, size.height)).map {
                    val local = pose.translation + phonePlayerFlightRotate(Offset(it.x * pose.scaleX, it.y * pose.scaleY),
                        Offset.Zero, pose.rotation)
                    origin + phonePlayerFlightRotate(local, Offset.Zero, rotation.toFloat())
                }
                near(if (progress == 0f) source else sourcePlayerPhysicalBounds(origin, size, rotation), physical)
            }
        }
    }

    @Test fun physicalBoundsFollowTheRotatedAxes() {
        for (rotation in listOf(0, 90, -90)) {
            val origin = Offset(120f, 340f)
            val size = Size(80f, 30f)
            near(sourcePlayerPhysicalBounds(origin, size, rotation),
                listOf(Offset.Zero, Offset(80f, 30f)).map { origin + phonePlayerFlightRotate(it, Offset.Zero, rotation.toFloat()) })
        }
    }

    @Test fun onlyAnIndependentRootNeedsTheCanvasRotationAdded() {
        assertTrue(sourcePlayerRootIsUpright(Offset(100f, 0f)))
        assertFalse(sourcePlayerRootIsUpright(Offset(0f, 100f)))
        assertFalse(sourcePlayerRootIsUpright(Offset(0f, -100f)))
    }

    private fun corners(geometry: PhonePlayerFlightGeometry) = with(geometry.bounds) {
        listOf(topLeft, topRight, bottomLeft, bottomRight).map { phonePlayerFlightRotate(it, center, geometry.rotation) }
    }

    private fun near(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, .05f)
        assertEquals(expected.y, actual.y, .05f)
    }

    private fun near(expected: Rect, points: List<Offset>) {
        assertEquals(expected.left, points.minOf { it.x }, .05f)
        assertEquals(expected.top, points.minOf { it.y }, .05f)
        assertEquals(expected.right, points.maxOf { it.x }, .05f)
        assertEquals(expected.bottom, points.maxOf { it.y }, .05f)
    }
}
