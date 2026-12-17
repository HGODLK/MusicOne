package com.musicone.playerstyle

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.musicone.MediaVolumeController
import com.musicone.MediaVolumeControlTest.FakeMediaVolumePlatform
import com.musicone.sourceintegration.HostElementStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音量条：schema、解析、状态快速通路、手势让行、拖动落档与 @volume 监听开关。 */
class MscsVolumeTest {
    private fun manifest(element: String, extra: String = "") = JSONObject("""{"format":"musicone-player",
        "schemaVersion":1,"id":"t","name":"t","version":"1"$extra,
        "layouts":{"phonePortrait":{"elements":[$element]}}}""")

    private fun accepts(element: String, extra: String = ""): JSONObject =
        manifest(element, extra).also { validateMscs(MscsPackage(it, emptyMap())) }

    private fun rejects(element: String, extra: String = "") {
        assertThrows(IllegalArgumentException::class.java) { accepts(element, extra) }
    }

    private fun element(type: String, body: String = "") =
        """{"id":"v","type":"$type","x":0.5,"y":0.5,"widthDp":200,"heightDp":24${if (body.isEmpty()) "" else ",$body"}}"""

    private fun parse(json: JSONObject, active: Set<String>? = setOf("playing")) =
        parseMscsLayout(json.getJSONObject("layouts").getJSONObject("phonePortrait"), emptyMap(), active).elements.single()

    @Test fun volumeTypeAcceptsProgressStyleOrientationsAndHostState() {
        accepts(element("volume"))
        val line = parse(accepts(element("volume",
            """"style":{"thickness":4,"color":"#FFFFFF","trackColor":"#33FFFFFF","thumb":"@cover","thumbSize":20,"overscroll":true},
               "states":{"volumeChanging":{"style":{"thickness":8,"color":"#FF0000"}}},"visibleWhen":"@volumeChanging",
               "bind":{"scale":{"from":"@volume","range":[1,1.2]}}""")))
        assertEquals(4f, line.style.thickness!!, .01f)
        assertEquals(com.musicone.PlayerOverscrollStyle(), line.style.overscroll)
        assertTrue(line.extras!!.touch)
        assertNotNull(line.extras!!.thumb)

        val ring = parse(accepts(element("volume",
            """"style":{"progress":"ring","startAngle":-90,"sweepAngle":270,"overscroll":true,"touch":false}""")))
        assertNotNull(ring.extras!!.ring)
        assertEquals(-90f, ring.extras!!.ring!!.startAngle, 0f)
        assertEquals(270f, ring.extras!!.ring!!.sweepAngle, 0f)
        assertFalse(ring.extras!!.ring!!.touch)
        assertFalse(ring.extras!!.touch)

        val bar = parse(accepts(element("volume",
            """"style":{"progress":"vertical","inverted":true,"thickness":3,"touch":false}""")))
        assertNotNull(bar.extras!!.verticalProgress)
        assertTrue(bar.extras!!.verticalProgress!!.inverted)
        assertFalse(bar.extras!!.verticalProgress!!.touch)
    }

    @Test fun volumeTypeRejectsBadStyleAndIllegalBindings() {
        rejects(element("volume", """"style":{"progress":"arc"}"""))
        rejects(element("volume", """"style":{"overscroll":"always"}"""))
        rejects(element("volume", """"swipeLeft":"next""""))
        rejects(element("volume", """"drag":{"state":"lyrics","direction":"left","distance":"50%"}"""))
        rejects(element("volume", """"bind":{"scale":{"from":"@loudness","range":[1,1.2]}}"""))
        rejects(element("volume", """"visibleWhen":"@volume""""))
    }

    @Test fun volumeSignalIsBoundAndSupported() {
        assertTrue(mscsSignalSupported("@volume"))
        val layout = accepts(element("volume", """"bind":{"scale":{"from":"@volume","range":[1,1.2]}}"""))
            .getJSONObject("layouts").getJSONObject("phonePortrait")
        assertEquals(setOf("@volume"), mscsBoundSignals(layout))
    }

    @Test fun volumeChangingJoinsHostFlagsAndWarmsNextStates() {
        assertTrue("volumeChanging" in MSCS_HOST_FLAGS)
        val runtime = MscsRuntime(
            MscsAssets(emptyMap(), null, null),
            MscsPageState(emptyList(), null, { null }, {}),
            emptySet(),
            setOf("volumeChanging"),
        )
        runtime.volumeChanging = true
        assertTrue("volumeChanging" in runtime.active(playing = true, favorite = false, dark = false, synced = false))
        runtime.volumeChanging = false
        assertFalse("volumeChanging" in runtime.active(playing = true, favorite = false, dark = false, synced = false))
        val page = MscsPageState(emptyList(), null, { null }, {})
        assertTrue(setOf("playing", "volumeChanging") in page.nextStates(setOf("playing"), setOf("volumeChanging")))
        assertFalse(setOf("playing", "volumeChanging") in page.nextStates(setOf("playing")))
    }

    @Test fun volumeChangingAppearanceSwitchUsesFastPath() = runBlocking {
        val layout = JSONObject("""{"elements":[{"id":"v","type":"volume","x":0.5,"y":0.5,"width":0.6,"heightDp":24,
            "style":{"thickness":4},"states":{"volumeChanging":{"style":{"thickness":8,"color":"#FF0000"}}}}]}""")
        val off = parseMscsLayout(layout, emptyMap(), setOf("playing"))
        val on = parseMscsLayout(layout, emptyMap(), setOf("playing", "volumeChanging"))
        assertTrue(mscsAppearanceOnlyChange(off.elements.single(), on.elements.single()))
        val scope = CoroutineScope(coroutineContext)
        val stage = MscsTurnStage(scope, null)
        stage.sync(mscsRenderElements(off.elements, emptyMap(), setOf("playing")), 0,
            MscsStageEpoch(layout, setOf("playing")))
        val nodes = stage.nodes
        val generation = stage.generation
        stage.sync(mscsRenderElements(on.elements, emptyMap(), setOf("playing", "volumeChanging")), 0,
            MscsStageEpoch(layout, setOf("playing", "volumeChanging")))
        assertEquals(generation, stage.generation)
        assertSame(nodes, stage.nodes)
        assertEquals(8f, stage.nodes.single().current.spec.style.thickness!!, .01f)
    }

    @Test fun volumeDragYieldsWholePageGesturesAndTouchZone() {
        assertTrue("volume" in MSCS_CONTROL_TYPES)
        val router = MscsDragRouter()
        router.onVolume = true
        assertTrue(router.yields(vertical = true, opensLyrics = true))
        assertTrue(router.yields(vertical = false, opensLyrics = false))
        assertFalse(mscsCanDismissFrom(100f, 800f, router.apply { onControls = true }))
        router.pressed()
        assertFalse(router.onVolume)
        assertFalse(router.onControls)
    }

    @Test fun volumePreviewAndHandMatchProgressPaths() {
        fun spec(type: String, style: HostElementStyle, extras: MscsElementExtras,
            widthDp: Float? = 200f, heightDp: Float? = 24f) = MscsElementSpec(
            id = "v", type = type, anchor = MscsAnchor.CENTER, relativeTo = null,
            x = .5f, y = .5f, dxDp = 0f, dyDp = 0f, widthFraction = null, heightFraction = null,
            widthDp = widthDp, heightDp = heightDp, visibleWhen = null, style = style, extras = extras,
        )
        val ringExtras = MscsElementExtras(ring = MscsRingSpec(0f, 360f, true))
        val ringOff = spec("volume", HostElementStyle(thickness = 4f), ringExtras, 252f, 252f)
        val ringOn = spec("volume", HostElementStyle(thickness = 2.5f), ringExtras, 68f, 68f)
        val travel = MscsTravel(MscsDragSpec("lyrics", "up"), false, 100f, 1f).also { it.move(50f) }
        val preview = MscsPreview({ travel }, 0f, ringOff, ringOn)
        assertTrue(preview.thicknessLive)
        assertEquals(3.25f, preview.thicknessAt()!!, .001f)
        assertEquals(MscsHandKind.UNIFORM, mscsDeferredKind(ringOff, Rect(0f, 0f, 252f, 252f), Rect(0f, 0f, 68f, 68f)))
        val bar = spec("volume", HostElementStyle(thickness = 2f), MscsElementExtras(verticalProgress = MscsVerticalProgressSpec()))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(bar, Rect(0f, 0f, 200f, 24f), Rect(0f, 0f, 160f, 24f)))
    }

    @Test fun draggingWritesOnlyOnStepChangeIgnoresExternalAndLandsOnActual() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        var time = 0L
        suspend fun frames(count: Int) = repeat(count) {
            yield(); time += 16_666_667L; clock.sendFrame(time); yield()
        }
        val fake = FakeMediaVolumePlatform().apply { min = 0; max = 10; value = 5 }
        val controller = MediaVolumeController(fake)
        val state = MscsVolumeState(controller, scope, controller.level().fraction)
        try {
            state.press()
            assertTrue(controller.dragging.value)
            state.dragTo(.51f, 0f, null)
            state.dragTo(.55f, 0f, null)
            state.dragTo(.58f, 0f, null)
            assertEquals(listOf(6), fake.writes)
            assertEquals(.58f, state.fraction(), .001f)
            // 拖动期间外部回报不抢滑块。
            fake.external(2)
            state.observe(controller.level().fraction)
            assertEquals(.58f, state.fraction(), .001f)
            state.endDrag(.58f)
            assertFalse(controller.dragging.value)
            frames(40)
            assertEquals(.6f, state.fraction(), .01f)
        } finally {
            state.dispose()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun releaseSettlesToActualWhenFixedDeviceCannotWrite() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        var time = 0L
        suspend fun frames(count: Int) = repeat(count) {
            yield(); time += 16_666_667L; clock.sendFrame(time); yield()
        }
        val fake = FakeMediaVolumePlatform().apply { min = 0; max = 10; value = 4; fixed = true }
        val controller = MediaVolumeController(fake)
        val state = MscsVolumeState(controller, scope, controller.level().fraction)
        try {
            assertEquals(.4f, state.fraction(), .001f)
            state.press()
            state.dragTo(.8f, 0f, null)
            assertEquals(.8f, state.fraction(), .001f)
            state.endDrag(.8f)
            frames(40)
            assertEquals(.4f, state.fraction(), .01f)
        } finally {
            state.dispose()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun muteAndMinimumRangeWorkThroughVolumeState() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        var time = 0L
        suspend fun frames(count: Int) = repeat(count) {
            yield(); time += 16_666_667L; clock.sendFrame(time); yield()
        }
        val fake = FakeMediaVolumePlatform().apply { min = 2; max = 12; value = 5; muted = true }
        val controller = MediaVolumeController(fake)
        val state = MscsVolumeState(controller, scope, controller.level().fraction)
        try {
            assertEquals(0f, state.fraction(), 0f)
            state.press()
            state.tap(.5f)
            frames(40)
            assertFalse(fake.muted)
            assertEquals(7, fake.value)
            assertEquals(.5f, state.fraction(), .01f)
        } finally {
            state.dispose()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun volumeSignalListensOnlyWhenUsedAndVisible() {
        val fake = FakeMediaVolumePlatform()
        val controller = MediaVolumeController(fake)
        val signal = MscsVolumeSignal(controller, .3f)
        assertEquals(.3f, signal.value(), 0f)
        signal.setActive(false)
        assertEquals(0, controller.observerCount())
        assertFalse(fake.observing)
        signal.setActive(true)
        assertEquals(1, controller.observerCount())
        assertTrue(fake.observing)
        signal.setActive(false)
        assertEquals(0, controller.observerCount())
        assertFalse(fake.observing)
    }
}
