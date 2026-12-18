package com.musicone.playerstyle

import com.musicone.*
import com.musicone.playerpage.PlayerSharedElement
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsDialTest {
    @Test fun sampleKeepsBothFlightTargetsInEveryMode() {
        val file = listOf(File("../examples/DIAL-01.mscs"), File("examples/DIAL-01.mscs")).first { it.isFile }
        val manifest = file.inputStream().use { MscsArchive.read(it) }.manifest
        val layouts = manifest.getJSONObject("layouts")
        assertEquals(1, layouts.length())
        val layout = layouts.getJSONObject("phonePortrait")
        assertFalse(layout.hostGesture("dismiss"))
        assertNull(mscsPageDrag(layout))
        val values = mapOf("step" to 22, "meter" to true)
        for (active in listOf(emptySet(), setOf("browse"), setOf("seekMode"), setOf("lyrics"), setOf("browse", "seekMode"))) {
            val parsed = parseMscsLayout(layout, values, active)
            val result = mscsSceneElements(parsed.elements, values, active, "phonePortrait")
            assertEquals(1, result.count { it.shared == PlayerSharedElement.ARTWORK })
            assertEquals(1, result.count { it.shared == PlayerSharedElement.PLAY_PAUSE })
            val scene = MscsScene(null, result)
            assertTrue(scene.opening.sharedOnClose)
            for ((width, height) in listOf(320 to 540, 360 to 720, 412 to 846, 480 to 960)) {
                val root = MscsRect(0f, 0f, width.toFloat(), height.toFloat())
                fun bounds(id: String, ref: MscsRect = root): MscsRect {
                    val spec = result.single { it.spec.id == id }.spec
                    val size = mscsOwnSize(spec, ref.width, ref.height, width, height, 1f)
                    return mscsElementRect(spec, MscsSize(size.width!!.toFloat(), size.height!!.toFloat()), ref, 1f)
                }
                val rim = bounds("rim")
                val play = bounds("play", rim)
                val cap = bounds("cap", rim)
                assertEquals(rim.width, rim.height)
                assertTrue(rim.top > bounds("glass").bottom && rim.bottom <= height)
                assertTrue(play.top >= cap.bottom && play.bottom <= height && play.width >= 48f)
                if ("browse" in active) assertTrue(bounds("artwork").bottom <= bounds("list").top)
            }
            val wheel = result.mapNotNull { it.spec.extras?.interaction }.single()
            assertEquals(22f, wheel.step)
            assertEquals(if ("browse" in active) "selection:next" else if ("seekMode" in active) "seek" else "volume:up",
                wheel.actions["clockwise"]?.name)
            assertEquals("browse" in active, result.any { it.spec.extras?.queue?.all == true })
        }
        assertTrue("@audio.level" in mscsBoundSignals(layout))
    }

    @Test fun legacyDefaultsAndInputValidation() {
        assertTrue(JSONObject().hostGesture("dismiss"))
        assertEquals(2f, mscsTurnDelta(359f, 1f))
        assertEquals(-2f, mscsTurnDelta(1f, 359f))
        assertEquals(720f, (0 until 720).sumOf { mscsTurnDelta(it%360f, (it+1)%360f).toDouble() }.toFloat())
        assertThrows(IllegalArgumentException::class.java) { validateMscsControls(JSONObject("""{"hostGestures":{"dismiss":1}}""")) }
        assertThrows(IllegalArgumentException::class.java) { validateMscsControls(JSONObject("""{"commands":{"inc":{"x":1}}}""")) }
        assertTrue(mscsSignalSupported("@audio.left"))
        assertTrue(mscsSignalSupported("@gesture.rotation"))
        assertFalse(mscsSignalSupported("@gesture.unknown"))
        assertTrue(JSONObject("""{"hostGestures":{"dismiss":false}}""").hostGesture("lyrics"))
        assertNull(parseInteraction(JSONObject("""{"doubleTap":"legacy"}"""), emptyMap()))
        val controls = MscsControls()
        controls.configure(JSONObject("""{"variables":{"mode":"选曲","gain":3},"hostGestures":{"artworkSwipe":false}}"""))
        assertFalse(controls.artworkSwipe)
        assertEquals("选择选曲", controls.interpolate("选择[[mode]]"))
        assertEquals(3f, controls.read("@var.gain"))
        controls.configure(null)
        assertTrue(controls.artworkSwipe)
        assertEquals(0f, controls.read("@var.gain"))
    }

    @Test fun expressionsAreBounded() {
        val expr = MscsExpression.parse(JSONArray("""["clamp",["+", "@var.x", 1],0,8]"""))
        assertEquals(8f, expr.number { 9 })
        assertEquals(0f, MscsExpression.parse(JSONArray("""["/",1,0]""")).number { 0 })
        assertEquals("yes", MscsExpression.parse(JSONArray("""["if",[">",3,2],"yes","no"]""")).eval { 0 })
    }

    @Test fun pcmChannelsAndWaveformAreIndependent() {
        lateinit var frame: FloatArray
        val analyzer = AudioLevelsAnalyzer { _, values -> frame = values.copyOf() }
        analyzer.configure(48000)
        val pcm = DoubleArray(16384) { if (it % 2 == 0) .5 else 0.0 }
        analyzer.accept(pcm, pcm.size / 2, 2, 0)
        assertEquals(.5f, frame[AUDIO_LEFT], .0001f)
        assertEquals(0f, frame[AUDIO_RIGHT])
        assertEquals(.5f, frame[AUDIO_PEAK])
        assertEquals(.25f, frame[AUDIO_WAVE])
        analyzer.reset()
        analyzer.accept(DoubleArray(pcm.size), pcm.size / 2, 2, 0)
        assertTrue(frame.all { it == 0f })
    }
}
