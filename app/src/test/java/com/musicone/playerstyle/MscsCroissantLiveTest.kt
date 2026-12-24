package com.musicone.playerstyle

import androidx.compose.ui.geometry.Rect
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsCroissantLiveTest {
    private val scope = MscsExtendedScope(emptyMap(), emptySet(), emptyMap(), version = 2, croissant = true)
    private fun shape(body: String) = JSONArray("[$body]")
    private fun expr(raw: String, t: Float) = MscsExpression.parse(JSONArray(raw)).number { t }

    @Test fun stereoKeepsChannelsSeparateAndDropsStaleSamples() {
        val levels = com.musicone.StereoLevels()
        val samples = DoubleArray(8192) { if (it % 2 == 0) kotlin.math.sin(it * .05) else 0.0 }
        levels.offer(samples, 4096, 2, 48000, 0L)
        val out = FloatArray(64)
        levels.read(80000, out)
        assertTrue(out.take(32).any { it > 0 })
        assertTrue(out.drop(32).all { it == 0f })
        levels.read(2000000, out)
        assertTrue(out.all { it == 0f })
        assertEquals(63, stereoIndex("@audio.rightBand.31"))
        assertNull(stereoIndex("@audio.leftBand.32"))
    }

    @Test fun pulseEstimateNeedsRepeatedIntervalsAndClearsAfterSilence() {
        val t = MscsTempo()
        for (i in 0..5) {
            t.advance(500L * i, .9f)
            t.advance(500L * i + 40, 0f)
        }
        assertEquals(120f, t.bpm)
        assertEquals(1f, t.confidence)
        t.advance(5000, 0f)
        assertEquals(0f, t.bpm)
    }

    @Test fun decorativeGateRecoversWithoutQueueingOldFrames() {
        val gate = MscsFrameGate(100f)
        repeat(120) { assertTrue(gate.publish(10.0)) }
        assertTrue(gate.publish(40.0))
        assertFalse(gate.publish(10.0))
        assertTrue(gate.publish(10.0))
    }

    @Test fun fullPageCapsDynamicWorkAndIgnoresStaticCoordinates() {
        val static = shape("""{"kind":"path","points":[0,0,1,1]}""")
        validateMscsDrawing(static, scope)
        assertEquals(0, scope.dynamicDrawWork)
        val heavy = shape("""{"kind":"path","samples":128,"points":[0,0,"@sample.t",["sin","@sample.t"]]}""")
        validateMscsDrawing(heavy, scope)
        assertTrue(runCatching { repeat(100) { validateMscsDrawing(heavy, scope) } }.isFailure)
    }

    @Test fun namedClockPausesReversesAndWraps() {
        val clock = MscsPlayhead(1000f, false)
        clock.seek(.5f)
        assertFalse(clock.advance(250f, 0f))
        assertEquals(.5f, clock.position)
        assertFalse(clock.advance(250f, -1f))
        assertEquals(.25f, clock.position)
        assertTrue(clock.advance(750f, 1f))
        val loop = MscsPlayhead(500f, true)
        assertFalse(loop.advance(100f, -1f))
        assertEquals(.8f, loop.position, .0001f)
    }

    @Test fun importFullLayoutWithCrossElementBindings() {
        val raw = """{"format":"musicone-player","schemaVersion":2,"capability":"croissant","name":"Live","id":"live",
            "layouts":{"phonePortrait":{"variables":{"speed":1},"timelines":{"spin":{"duration":800,"speed":"@var.speed"}},
            "elements":[{"id":"wave","type":"shape","width":0.8,"heightDp":32,"sharedId":"wave-1",
            "draw":[{"kind":"path","points":[0,0,1,1],"markerAt":"@progress.smooth","markerRadius":3}]},
            {"id":"dot","type":"shape","widthDp":8,"heightDp":8,"bind":{"x":{"from":"@path.wave.x","range":[0,1]},
            "opacity":{"from":"@timeline.spin","range":[0.5,1]}}},
            {"id":"bar","type":"progress","width":0.9,"style":{"thumbOpacity":0.5,"trackOpacity":0.25}}]}}}"""
        val pack = MscsArchive.read(raw.byteInputStream())
        val parsed = parseMscsLayout(mscsLayout(pack,"phonePortrait")!!, emptyMap(), emptySet())
        assertEquals("wave-1", parsed.elements.first().sharedId)
        assertEquals(.5f, parsed.elements.last().extras!!.thumbOpacity)
        assertEquals(.25f, parsed.elements.last().extras!!.trackOpacity)
    }

    @Test fun previewSeparatesOriginalLayoutAndVisualBounds() {
        val item = com.musicone.playerstyle.preview.PreviewElement("point", JSONObject().put("type","shape"),
            Rect(41f,12f,61f,32f), layoutBox = Rect(0f,0f,20f,20f))
        val report = com.musicone.playerstyle.preview.PreviewReport(listOf(item), 400f, 500f, 2f)
        val row = report.json().getJSONArray("elements").getJSONObject(0)
        assertEquals(0, row.getJSONArray("dp").getInt(0))
        assertEquals(20.5, row.getJSONArray("boundsDp").getDouble(0), .0001)
    }

    @Test fun timelineClampsInterpolatesAndRejectsDuplicateKeys() {
        val frames = """["frames","@time.elapsed",0,2,200,6,400,0]"""
        assertEquals(2f, expr(frames, -1f))
        assertEquals(4f, expr(frames, 100f))
        assertEquals(3f, expr(frames, 300f))
        assertEquals(0f, expr(frames, 999f))
        assertTrue(runCatching { expr("""["frames",1,1,0,1,1]""", 1f) }.isFailure)
        assertEquals(5f, expr("""["hypot",3,4]""", 0f))
        assertEquals(.5f, expr("""["smoothstep",0.5]""", 0f))
    }

    @Test fun invalidDrawSignalCannotSilentlyResolveToZero() {
        for (signal in listOf("@playing", "@player.unknown", "@sample.t")) {
            assertTrue(runCatching { validateMscsDrawing(shape("""{"kind":"arc","amount":"$signal"}"""), scope) }.isFailure)
        }
        validateMscsDrawing(shape("""{"kind":"arc","amount":"@progress.smooth"}"""), scope)
    }

    @Test fun samplePathAndFollowPointUseOneSignalSet() {
        val rows = shape("""{"kind":"path","samples":64,"points":[0,0.5,"@sample.t",
            ["+",0.5,["*",0.1,["sin",["+",["*",18,"@sample.t"],"@time.elapsed"]]]]],
            "markerRadius":4,"markerAt":"@progress.smooth","mix":"@audio.bass"}""")
        validateMscsDrawing(rows, scope)
        val row = parseMscsDrawing(JSONObject().put("draw", rows), emptyMap()).single()
        assertTrue(row.dynamics.dynamic)
        assertEquals(64, row.dynamics.samples)
        assertTrue(mscsBoundSignals(rows).containsAll(listOf("@time.elapsed", "@progress.smooth", "@audio.bass")))
        rows.getJSONObject(0).put("samples", 4096)
        assertTrue(runCatching { validateMscsDrawing(rows, scope) }.isFailure)
    }

    @Test fun onlyReferencedGeometryIsTracked() {
        val live = MscsLiveInputs(setOf("@element.art.centerX", "@element.title.textWidth"))
        assertEquals(setOf("art", "title"), live.boxes.keys)
        assertEquals(setOf("title"), live.metrics.keys)
        live.boxes.getValue("art").value = Rect(10f, 20f, 60f, 40f)
        assertEquals(35f, live.read("@element.art.centerX"))
        assertFalse(isMscsLiveSignal("@progress"))
        assertFalse(isMscsLiveSignal("@element.art.invalid"))
    }

    @Test fun logicNeedsApiTwoAndDoesNotRequireAViewport() {
        val runtime = JSONObject("""{"language":"luau","entry":"scripts/main.luau","mode":"logic","apiVersion":2}""")
        val pack = MscsPackage(JSONObject("""{"schemaVersion":2,"capability":"croissant"}""").put("runtime", runtime),
            mapOf("scripts/main.luau" to "return function(e) end".encodeToByteArray()))
        assertNotNull(mscsProgram(pack))
        runtime.put("apiVersion", 1)
        assertTrue(runCatching { mscsProgram(pack) }.isFailure)
        runtime.remove("mode")
        assertNotNull(mscsProgram(pack))
    }

    @Test fun slotAndLocalVariablesAreIndependent() {
        val manifest = JSONObject("""{"schemaVersion":2,"capability":"croissant","components":{"panel":{
            "variables":{"value":1},"element":{"type":"group","elements":"@slot.body"}}}}""")
        val layout = JSONObject("""{"elements":[{"id":"one","type":"component","use":"panel",
            "slots":{"body":[{"id":"label","type":"title"}]}}]}""")
        val output = expandMscsLayout(manifest, layout, "phonePortrait")
        assertEquals(1, output.getJSONObject("variables").getInt("one_value"))
        assertEquals("title", output.getJSONArray("elements").getJSONObject(0).getJSONArray("elements").getJSONObject(0).getString("type"))
    }
}
