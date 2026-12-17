package com.musicone.playerstyle

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsInteractionTest {
    private fun layout(body: String): JSONObject {
        val manifest = JSONObject("""{"format":"musicone-player","schemaVersion":1,"id":"demo","name":"demo",
            "states":[{"key":"detail"}],"layouts":{"phonePortrait":{$body}}}""")
        validateMscs(MscsPackage(manifest, emptyMap()))
        return manifest.getJSONObject("layouts").getJSONObject("phonePortrait")
    }

    private val view = """"elements":[{"id":"cover","type":"artwork","x":0.5,"y":0.5,"widthDp":80,"heightDp":80,
        "swipeUp":"on:lyrics","swipeDown":"off:lyrics","drag":{"state":"detail","direction":"left","distance":"50%"},
        "bind":{"rotate":{"from":"@state.detail","range":[0,90]}},"style":{"shadow":8,"corner":4},
        "states":{"detail":{"x":0.25,"widthDp":40,"rotate":90,"opacity":0.6,"style":{"shadow":24,"corner":16}}}},
        {"id":"words","type":"lyrics","heightDp":200,"visibleWhen":"@detail","style":{"entrance":"native"}}]"""

    @Test fun parsesLayoutAndElementGestures() {
        val json = layout(""""baseColor":"#80112233","drag":{"state":"lyrics","direction":"up"},$view""")
        assertEquals(setOf("detail", "lyrics"), mscsDragStates(json))
        val extras = parseMscsLayout(json, emptyMap(), emptySet()).elements.first().extras!!
        assertEquals(50f, extras.drag!!.travel(2f, 100f, 800f), 0f)
        assertEquals(800f, parseMscsDrag(json)!!.travel(2f, 100f, 800f), 0f)
        assertEquals(setOf(MscsGesture.SWIPE_UP, MscsGesture.SWIPE_DOWN), extras.gestures.keys)
        assertEquals("@state.detail", extras.binds.single().source)
        assertNull(parseMscsLayout(json, emptyMap()).elements.first().extras)
    }

    @Test fun rejectsInvalidGesturesAndUnknownSignals() {
        listOf(view.replace("50%", "0%"), view.replace("left", "diagonal"), view.replace("@state.detail", "@state.unknown"),
            view.replace("native", "bad"), view.replace("artwork", "progress"), view.replace("artwork", "playPause"),
            """"baseColor":"invalid",$view""", """"drag":{"state":"playing","direction":"up"},$view""",
            """"drag":{"state":"lyrics","direction":"up","threshold":1},$view""").forEach {
            assertThrows(IllegalArgumentException::class.java) { layout(it) }
        }
    }

    @Test fun opaqueBaseAndShadowFollowOpening() {
        assertEquals(Color.Black, mscsBaseColor(null))
        assertEquals(Color(0xff112233), mscsBaseColor(Color(0x80112233)))
        assertEquals(0f, mscsShadowAlpha(0f), 0f)
        assertEquals(1f, mscsShadowAlpha(1f), 0f)
        assertTrue(mscsShadowAlpha(.5f) in .01f.. .99f)
        assertTrue((0..99).all { mscsShadowAlpha(it / 100f) <= mscsShadowAlpha((it + 1) / 100f) })
    }

    @Test fun gesturesUseVisualAxesAndReverseOnlyWhenEnabled() {
        val page = MscsPageState(emptyList(), null, { null }, {})
        for ((dir, delta) in mapOf("left" to Offset(-10f, 3f), "right" to Offset(10f, 1f),
            "up" to Offset(1f, -10f), "down" to Offset(0f, 10f))) {
            val spec = MscsDragSpec("lyrics", dir)
            assertEquals(10f, spec.project(delta), 0f)
            assertTrue(spec.accepts(delta, page))
            assertEquals("SWIPE_${dir.uppercase()}", mscsSwipe(delta).name)
            page.set("lyrics", true)
            assertTrue(spec.accepts(-delta, page))
            assertFalse(spec.copy(reverse = false).accepts(-delta, page))
            page.reset()
        }
    }

    @Test fun releaseCommitsOnceAndRegrabIgnoresStaleAnimation() {
        val writes = mutableListOf<String>()
        val page = MscsPageState(listOf(MscsStateDefinition("detail", false, true)), null, { null }, { writes.add(it) })
        val spec = MscsDragSpec("detail", "up")
        val first = page.begin(spec, 300f, 1f)
        first.move(30f)
        first.finish(800f)
        assertTrue(first.release!!.open)
        val next = page.begin(spec, 300f, 1f)
        assertEquals(.1f, next.progress, .001f)
        page.commit(first, first.release!!)
        assertTrue(writes.isEmpty())
        next.move(170f)
        next.finish(0f)
        page.commit(next, next.release!!)
        assertEquals(1, writes.size)
        assertEquals("detail", page.topPanel(setOf("detail")))
        val back = page.begin(spec, 300f, 1f)
        back.move(-260f)
        back.finish(-900f, cancelled = true)
        assertTrue(back.release!!.open)
        page.commit(back, back.release!!)
        assertEquals(1, writes.size)
    }

    @Test fun previewInterpolatesGeometryAppearanceAndVisibility() {
        val json = layout(view)
        fun scene(active: Set<String>) = mscsRenderElements(parseMscsLayout(json, emptyMap(), active).elements, emptyMap(), active)
        val travel = MscsTravel(MscsDragSpec("detail", "up"), false, 200f, 1f)
        val specs = mscsPreviewElements(scene(emptySet()), scene(setOf("detail")), travel, listOf("cover", "words")).map { it.spec }
        travel.move(100f)
        val preview = specs.first().extras!!.preview!!
        // 旋转、透明度、阴影、圆角改在放置/图层/绘制阶段连续读取，这里直接核对取值。
        assertEquals(45f, preview.mix { it.extras!!.rotate }, .01f)
        assertEquals(.8f, preview.mix { it.opacity }, .01f)
        assertEquals(16f, preview.shadowAt()!!.radiusDp, .01f)
        assertEquals(10f, preview.mix { it.style.corner ?: 16f }, .01f)
        assertEquals(.5f, specs.last().extras!!.preview!!.presence, .01f)
        assertTrue(specs.last().extras!!.nativeEntrance())
        fun rect(on: Boolean) = mscsPreviewRects(specs, MscsRect(0f, 0f, 400f, 800f), 1f, on) { MscsSize(80f, 80f) }.getValue("cover")
        assertEquals(80f, rect(false).width, .01f)
        assertEquals(40f, rect(true).width, .01f)
        travel.move(-100f)
        assertEquals(0f, specs.last().extras!!.preview!!.presence, 0f)
    }
}
