package com.musicone.playerstyle

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.musicone.PlayerProgressMotionState
import com.musicone.phoneTurnLayerRotation
import com.musicone.phoneTurnLayerScale
import com.musicone.phoneTurnLocalOffset
import com.musicone.playerProgressClamp
import com.musicone.PlayerOverscrollStyle
import com.musicone.playerOverscrollPull
import com.musicone.playerProgressOverscrollAnchorX
import com.musicone.playerProgressOverscrollAnchorY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第一轮反馈：转屏角度/物理平移纯函数、进度跳转时序、解析校验与越界弹性。 */
class MscsTurnProgressSeekTest {
    private fun read(elements: String) = MscsArchive.read("""{"format":"musicone-player","schemaVersion":1,"id":"t",
        "name":"t","version":"1","settings":[{"key":"fancy","label":"f","type":"switch"}],
        "layouts":{"phonePortrait":{"background":{"type":"flow"},"elements":[$elements]}}}""".byteInputStream())
    private val play = """{"id":"p","type":"playPause","x":0.5,"y":0.9,"widthDp":64,"heightDp":64}"""

    @Test fun turnAngleInterpolatesAndClamps() {
        assertEquals(90f, mscsTurnAngleAt(90f, 0f, 0f), .001f)
        assertEquals(45f, mscsTurnAngleAt(90f, 0f, .5f), .001f)
        assertEquals(0f, mscsTurnAngleAt(90f, 0f, 1f), .001f)
        assertEquals(90f, mscsTurnAngleAt(90f, 0f, -1f), .001f)
        assertEquals(0f, mscsTurnAngleAt(90f, 0f, 2f), .001f)
    }

    @Test fun turnAngleKeepsSourceAcrossTransientReadsAndClearsAfterSettle() {
        val target = mutableStateOf(90f)
        val raw = mutableStateOf(90f)
        var turning = false
        var active = false
        var progress = 0f
        val start = MscsAngleStart()
        val angle = MscsTurnAngle(target, raw, { turning }, { active }, { progress }, start)
        assertEquals(90f, angle.value, 0f)
        // 转屏开始前记下起始角度，新布局把目标改成 0。
        angle.capture()
        target.value = 0f
        raw.value = 0f
        active = true
        turning = true
        progress = .5f
        assertEquals(45f, angle.value, .001f)
        // 途中偶发读到一次非转向状态，不能把起点清掉。
        turning = false
        assertEquals(0f, angle.value, 0f)
        turning = true
        assertEquals(45f, angle.value, .001f)
        progress = .75f
        assertEquals(22.5f, angle.value, .001f)
        // 转屏结束后才清起点，下一轮重新 capture。
        active = false
        assertEquals(0f, angle.value, 0f)
        active = true
        assertEquals(0f, angle.value, 0f)
    }

    @Test fun fixedOrientationAngleFollowsPhysicalScreen() {
        for (page in listOf(0, 90, -90)) {
            assertEquals(90f, page + mscsFixedLocalAngle(90f, page), .001f)
            assertEquals(-90f, page + mscsFixedLocalAngle(-90f, page), .001f)
        }
        assertEquals(0f, mscsFixedLocalAngle(90f, 90), .001f)
        assertEquals(180f, mscsFixedLocalAngle(90f, -90), .001f)
    }

    @Test fun fixedOrientationTurnOnlyTranslatesInPhysicalSpace() {
        // 锁定时图层不旋转不缩放，但平移按物理窗口坐标换算到画布本地。
        assertEquals(0f, phoneTurnLayerRotation(true, 0f, 90f), 0f)
        assertEquals(-90f, phoneTurnLayerRotation(false, 0f, 90f), 0f)
        assertEquals(1f, phoneTurnLayerScale(true, true, 700f, 520f), 0f)
        assertEquals(700f / 520f, phoneTurnLayerScale(false, true, 700f, 520f), .0001f)
        assertEquals(1f, phoneTurnLayerScale(false, false, 700f, 520f), 0f)
        val down = Offset(0f, 60f)
        val upright = phoneTurnLocalOffset(down, 0f)
        assertEquals(0f, upright.x, .001f)
        assertEquals(60f, upright.y, .001f)
        val clockwise = phoneTurnLocalOffset(down, 90f)
        assertEquals(60f, clockwise.x, .001f)
        assertEquals(0f, clockwise.y, .001f)
        val counter = phoneTurnLocalOffset(down, -90f)
        assertEquals(-60f, counter.x, .001f)
        assertEquals(0f, counter.y, .001f)
    }

    @Test fun turningLayerOnlyNeededWhenLayoutTransformChanges() {
        fun spec(rotate: Float, scale: Float = 1f, opacity: Float = 1f) = MscsElementSpec(
            id = "e", type = "shape", anchor = MscsAnchor.CENTER, relativeTo = null,
            x = .5f, y = .5f, dxDp = 0f, dyDp = 0f, widthFraction = null, heightFraction = null,
            widthDp = 100f, heightDp = 100f, visibleWhen = null, opacity = opacity,
            extras = MscsElementExtras(rotate = rotate, scaleX = scale, scaleY = scale),
        )
        assertTrue(mscsTurnNeedsLayer(spec(90f), spec(0f)))
        assertTrue(mscsTurnNeedsLayer(spec(0f), spec(0f, opacity = .5f)))
        assertFalse(mscsTurnNeedsLayer(spec(90f), spec(90f)))
        assertFalse(mscsTurnNeedsLayer(null, spec(90f)))
    }

    @Test fun turningStageForcesLayerWhenRotateDisappearsInNewLayout() = runBlocking {
        val stage = MscsTurnStage(this, com.musicone.PhonePlayerTurn(this))
        fun scene(rotate: Float?): List<MscsRenderElement> {
            val element = JSONObject().put("id", "veil").put("type", "shape").put("shape", "rect")
                .put("widthDp", 700).put("heightDp", 520)
            if (rotate != null) element.put("rotate", rotate.toDouble())
            val layout = parseMscsLayout(JSONObject().put("elements", JSONArray().put(element)), emptyMap(), emptySet())
            return mscsRenderElements(layout.elements, emptyMap(), emptySet())
        }
        stage.sync(scene(90f), 0)
        assertFalse(stage.turningTransform("veil"))
        // 新布局省略 rotate（默认 0）时仍要保留转屏图层，否则插值角度画不出来、起始角度丢失。
        stage.sync(scene(null), 90)
        assertTrue(stage.turningTransform("veil"))
        assertEquals("veil", stage.nodes.single().key)
    }

    @Test fun seekDurationScalesFrom240To420ByDistance() {
        assertEquals(240, mscsSeekDurationMs(.2f, .2f))
        assertEquals(420, mscsSeekDurationMs(0f, 1f))
        assertEquals(285, mscsSeekDurationMs(.5f, .75f))
        assertEquals(330, mscsSeekDurationMs(.5f, 2f))
        assertEquals(240, mscsSeekDurationMs(0f, 0f))
    }

    @Test fun progressMotionSeekUsesScaledDurationAndCanBeInterrupted() = runBlocking {
        val clock = BroadcastFrameClock()
        withContext(clock) {
            val motion = PlayerProgressMotionState(0f)
            val revision = motion.beginSeek(1f)
            var frames = 0
            var time = 0L
            val job = launch { motion.animateSeek(revision, 420) }
            while (job.isActive && frames < 100) {
                yield()
                time += 16_666_667L
                clock.sendFrame(time)
                yield()
                frames++
            }
            job.join()
            assertEquals(1f, motion.value, .001f)
            // 420ms 按 60 帧约 25 帧。
            assertTrue("frames=$frames", frames in 22..30)

            // 动画途中再次点击：旧动画被打断，新目标从当前位置继续并落到新目标。
            val first = motion.beginSeek(0f)
            var firstResult: Boolean? = null
            var secondResult: Boolean? = null
            val old = launch { firstResult = motion.animateSeek(first, 420) }
            repeat(5) {
                yield(); time += 16_666_667L; clock.sendFrame(time); yield()
            }
            val middle = motion.value
            assertTrue(middle > 0f && middle < 1f)
            val second = motion.beginSeek(.25f)
            val next = launch { secondResult = motion.animateSeek(second, 240) }
            repeat(40) {
                yield(); time += 16_666_667L; clock.sendFrame(time); yield()
            }
            old.join()
            next.join()
            assertTrue(firstResult != true)
            assertEquals(true, secondResult)
            assertEquals(.25f, motion.value, .001f)
            assertFalse(motion.hasPendingSeek())
        }
    }

    @Test fun seekHoldCoversBufferingAndReleasesOnlyWithToken() {
        val motion = PlayerProgressMotionState(.1f)
        val revision = motion.beginSeek(.8f)
        assertEquals(revision, motion.seekRevision)
        val token = motion.holdAt(.8f)
        assertTrue(motion.holding)
        val before = motion.stateRevision
        motion.releaseHold(token)
        assertFalse(motion.holding)
        assertTrue(motion.stateRevision > before)
        val kept = motion.holdAt(.4f)
        motion.releaseHold(token)
        assertTrue(motion.holding)
        motion.releaseHold(kept)
        assertFalse(motion.holding)
        motion.holdAt(.6f)
        motion.abandonSeek()
        assertFalse(motion.holding)
        assertFalse(motion.hasPendingSeek())
        motion.holdAt(.7f)
        motion.clearHold()
        assertFalse(motion.holding)
    }

    @Test fun seekConfirmationToleranceIsDerivedFromSamplePeriodAndRejectsOldEcho() {
        assertEquals(1000f / 240_000f, mscsSeekConfirmTolerance(240_000L), 1e-7f)
        assertEquals(.5f, mscsSeekConfirmTolerance(500L), 0f)
        assertEquals(0f, mscsSeekConfirmTolerance(0L), 0f)
        assertEquals(120L + 1_000L, MSCS_SEEK_HOLD_FALLBACK_MS)
        assertTrue(mscsSeekReached(.5f, .5f, .1f, 240_000L))
        assertFalse(mscsSeekReached(.1f, .5f, .1f, 240_000L))
        // 旧位置回传停在跳转前位置附近，继续占住
        assertFalse(mscsSeekReached(.102f, .5f, .1f, 240_000L))
        // 目标在 0% 和 100%
        assertTrue(mscsSeekReached(0f, 0f, .5f, 60_000L))
        assertTrue(mscsSeekReached(1f, 1f, .5f, 60_000L))
        assertFalse(mscsSeekReached(.6f, 0f, .6f, 60_000L))
        // 短歌容差最多半条轨道，两端不会互相误判
        assertTrue(mscsSeekReached(0f, 0f, 1f, 500L))
        assertFalse(mscsSeekReached(1f, 0f, 1f, 500L))
        assertFalse(mscsSeekReached(0f, 1f, 0f, 500L))
        assertFalse(mscsSeekReached(.2f, 0f, .2f, 1_000L))
        assertTrue(mscsSeekReached(0f, 0f, .2f, 1_000L))
        assertFalse(mscsSeekReached(.8f, 1f, .8f, 1_000L))
        assertTrue(mscsSeekReached(1f, 1f, .8f, 1_000L))
    }

    @Test fun progressSeekReleasesOnConfirmedTargetAndRejectsOldPosition() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        var time = 0L
        suspend fun frames(count: Int) = repeat(count) {
            yield()
            time += 16_666_667L
            clock.sendFrame(time)
            yield()
        }
        val motion = PlayerProgressMotionState(.1f)
        val seek = MscsProgressSeek(motion, scope)
        try {
            // 点击：动画未完时收到目标确认，记下并等动画结束立即释放，不再多停。
            seek.tap(.8f, origin = .1f, trackId = "t", generation = 1L, durationMs = 100_000L) { true }
            assertTrue(motion.holding)
            seek.observe("t", 10_000L, 100_000L, 1L)
            frames(3)
            assertTrue(motion.holding)
            seek.observe("t", 80_000L, 100_000L, 1L)
            frames(40)
            assertEquals(.8f, motion.value, .001f)
            assertFalse(motion.holding)
            // 拖动松手：确认到达立即释放。
            seek.endDrag(.6f, origin = .1f, trackId = "t", generation = 1L, durationMs = 100_000L) { true }
            frames(2)
            assertTrue(motion.holding)
            seek.observe("t", 60_000L, 100_000L, 1L)
            frames(2)
            assertFalse(motion.holding)
            assertEquals(.6f, motion.value, .001f)
            // 播放轮次变化后旧占位失效。
            seek.endDrag(.3f, origin = .6f, trackId = "t", generation = 1L, durationMs = 100_000L) { true }
            frames(2)
            assertTrue(motion.holding)
            seek.observe("t", 30_000L, 100_000L, 2L)
            frames(2)
            assertFalse(motion.holding)
        } finally {
            seek.dispose()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun fixedOrientationAndOverscrollParseAndValidate() {
        assertNotNull(read("""$play,
            {"id":"veil","type":"shape","shape":"rect","x":0.5,"y":1,"widthDp":700,"heightDp":520,
             "rotate":90,"fixedOrientation":true},
            {"id":"bar","type":"progress","x":0.5,"y":0.8,"width":0.8,"heightDp":24,
             "style":{"progress":"vertical","overscroll":true,"thickness":4}}"""))
        val layout = parseMscsLayout(JSONObject().put("elements", JSONArray().apply {
            put(JSONObject().put("id", "veil").put("type", "shape").put("shape", "rect")
                .put("rotate", 90).put("fixedOrientation", true))
            put(JSONObject().put("id", "bar").put("type", "progress")
                .put("style", JSONObject().put("progress", "ring").put("overscroll", true)))
        }), emptyMap(), setOf("playing"))
        assertTrue(layout.elements[0].extras!!.fixedOrientation)
        assertTrue(layout.elements[0].extras!!.moving)
        assertEquals(PlayerOverscrollStyle(), layout.elements[1].style.overscroll)
        assertNull(parseMscsStyle(JSONObject().put("overscroll", true), emptyMap(), extended = false).overscroll)

        assertThrows(IllegalArgumentException::class.java) {
            read("""$play,{"id":"veil","type":"shape","shape":"rect","x":0.5,"y":1,"widthDp":100,"heightDp":100,
                "rotate":90,"fixedOrientation":"yes"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""$play,{"id":"bar","type":"progress","x":0.5,"y":0.8,"width":0.8,"heightDp":24,
                "style":{"progress":"ring","overscroll":"always"}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            read("""$play,{"id":"veil","type":"shape","shape":"rect","x":0.5,"y":1,"widthDp":100,"heightDp":100,
                "states":{"paused":{"fixedOrientation":true}}}""")
        }
    }

    @Test fun overscrollStaysSmallAndCommitClampsToUnitRange() {
        assertEquals(0f, playerOverscrollPull(0f), 0f)
        assertEquals(-playerOverscrollPull(.2f), playerOverscrollPull(-.2f), 1e-6f)
        // 默认手感与原来一致：超出 20% 时伸长 1.5%，再怎么拉也不超过 4%。
        assertEquals(.015f, playerOverscrollPull(.2f) * PlayerOverscrollStyle().stretch, 1e-5f)
        assertTrue(playerOverscrollPull(100f) <= 1f)
        assertTrue(playerOverscrollPull(1f) > playerOverscrollPull(.2f))
        assertTrue(playerOverscrollPull(.2f, PlayerOverscrollStyle(follow = 10f)) > playerOverscrollPull(.2f))
        assertEquals(0f, playerProgressClamp(-.3f), 0f)
        assertEquals(1f, playerProgressClamp(1.4f), 0f)
        assertEquals(.4f, playerProgressClamp(.4f), 0f)
    }

    @Test fun overscrollStretchAnchorsOppositeEndDuringPullAndSpringBack() {
        assertEquals(0f, playerProgressOverscrollAnchorX(.05f), 0f)
        assertEquals(1f, playerProgressOverscrollAnchorX(-.05f), 0f)
        assertEquals(playerProgressOverscrollAnchorX(.08f), playerProgressOverscrollAnchorX(.001f), 0f)
        assertEquals(playerProgressOverscrollAnchorX(-.08f), playerProgressOverscrollAnchorX(-.001f), 0f)
        // 非 inverted：过顶端（正值）固定底端，过底端（负值）固定顶端。
        assertEquals(1f, playerProgressOverscrollAnchorY(.05f, inverted = false), 0f)
        assertEquals(0f, playerProgressOverscrollAnchorY(-.05f, inverted = false), 0f)
        // inverted 方向相反。
        assertEquals(0f, playerProgressOverscrollAnchorY(.05f, inverted = true), 0f)
        assertEquals(1f, playerProgressOverscrollAnchorY(-.05f, inverted = true), 0f)
        assertEquals(playerProgressOverscrollAnchorY(.08f, inverted = true),
            playerProgressOverscrollAnchorY(.001f, inverted = true), 0f)
        assertEquals(playerProgressOverscrollAnchorY(-.08f, inverted = false),
            playerProgressOverscrollAnchorY(-.001f, inverted = false), 0f)
    }

    @Test fun rawProgressFunctionsExposeOverscrollBeyondEnds() {
        assertEquals(1.25f, mscsVerticalRawFraction(-25f, 100f, inverted = false), .001f)
        assertEquals(1f, mscsVerticalProgressFraction(-25f, 100f, inverted = false), .001f)
        assertEquals(-.25f, mscsVerticalRawFraction(125f, 100f, inverted = false), .001f)
        assertEquals(0f, mscsVerticalProgressFraction(125f, 100f, inverted = false), .001f)
        assertEquals(-.25f, mscsVerticalRawFraction(-25f, 100f, inverted = true), .001f)
        assertEquals(1.25f, mscsVerticalRawFraction(125f, 100f, inverted = true), .001f)

        val size = Size(200f, 200f)
        val ring = MscsRingSpec(startAngle = 0f, sweepAngle = 300f)
        fun at(degrees: Float): Offset {
            val radians = Math.toRadians(degrees.toDouble())
            return Offset((100f + 80f * kotlin.math.sin(radians)).toFloat(),
                (100f - 80f * kotlin.math.cos(radians)).toFloat())
        }
        assertEquals(0f, mscsRingFraction(at(0f), size, ring), .001f)
        assertEquals(.5f, mscsRingFraction(at(150f), size, ring), .001f)
        assertEquals(1f, mscsRingFraction(at(300f), size, ring), .001f)
        val pastEnd = mscsRingRawFraction(at(310f), size, ring)
        val beforeStart = mscsRingRawFraction(at(350f), size, ring)
        assertTrue(pastEnd > 1f)
        assertTrue(beforeStart < 0f)
        assertEquals(1f, mscsRingFraction(at(310f), size, ring), .001f)
        assertEquals(0f, mscsRingFraction(at(350f), size, ring), .001f)
        assertEquals(.25f, mscsRingRawFraction(at(90f), size, MscsRingSpec(0f, 360f)), .001f)
    }
}
