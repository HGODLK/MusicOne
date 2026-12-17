package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.sourceintegration.HostElementStyle
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsHostPlayPauseTest {
    private fun elements(body: String, active: Set<String>? = emptySet()) =
        parseMscsLayout(JSONObject("""{"elements":[$body]}"""), emptyMap(), active).elements

    private fun scene(body: String = "", active: Set<String>? = emptySet(), form: String = "phonePortrait") =
        mscsSceneElements(elements(body, active), emptyMap(), active, form)

    private fun play(result: List<MscsRenderElement>) =
        result.single { it.shared == PlayerSharedElement.PLAY_PAUSE }.spec

    @Test fun explicitPlayKeepsItsLayoutAndIdentity() {
        val original = elements("""{"id":"play","type":"playPause","x":0.2,"y":0.7,"widthDp":72,"heightDp":72}""")
        val result = mscsSceneElements(original, emptyMap(), emptySet(), "phonePortrait")
        assertEquals(original.single(), play(result))
        assertEquals(1, result.size)
    }

    @Test fun omittedPlayIsProvidedForBothSchemaVersions() {
        for (active in listOf(null, emptySet<String>())) {
            val result = scene(active = active)
            assertEquals(1, result.size)
            assertEquals("playPause", play(result).type)
            assertEquals(1f, play(result).opacity)
            assertEquals(active == null, play(result).extras == null)
        }
    }

    @Test fun defaultsCoverEveryDeviceForm() {
        for (form in listOf("phonePortrait", "phoneLandscape", "phoneLandscapeReverse", "tabletPortrait", "tabletLandscape")) {
            val spec = play(scene(form = form))
            assertEquals(if (form.startsWith("phoneLandscape")) 56f else 64f, spec.widthDp!!, 0f)
            assertEquals(spec.widthDp, spec.heightDp)
            assertTrue(spec.x in 0f..1f && spec.y in 0f..1f)
        }
    }

    @Test fun controlsProvideTheCenterSlot() {
        val result = scene("""{"id":"transport","type":"controls","x":0.5,"y":0.8,"widthDp":300,"heightDp":70}""")
        assertEquals(2, result.size)
        val spec = play(result)
        assertEquals("transport", spec.relativeTo)
        assertEquals(.5f, spec.x, 0f)
        assertEquals(.5f, spec.y, 0f)
        assertEquals(56f, spec.widthDp!!, 0f)
    }

    @Test fun groupedPlayImageBecomesSharedHostButtonAtTheSamePosition() {
        val body = """{"id":"transport","type":"group","x":0.5,"y":0.8,"widthDp":300,"heightDp":84,
            "elements":[{"id":"play","type":"image","anchor":"centerLeft","x":0,"y":0.5,"dx":122,
            "widthDp":56,"heightDp":56,"tap":"playPause","asset":"play.png","scale":0.94}]}"""
        val parsed = elements(body)
        val result = mscsSceneElements(parsed, emptyMap(), emptySet(), "phonePortrait")
        val spec = play(result)
        val child = parsed.single().extras!!.children.single()
        assertEquals("transport", spec.relativeTo)
        assertEquals(child.anchor, spec.anchor)
        assertEquals(child.dxDp, spec.dxDp, 0f)
        assertEquals(child.widthDp, spec.widthDp)
        assertEquals(HostElementStyle.None, spec.style)
        assertEquals(MscsElementExtras.None, spec.extras)
        assertTrue(result.first { it.spec.type == "group" }.spec.extras!!.children.isEmpty())
    }

    @Test fun groupedExplicitPlayAlsoParticipatesInHostAnimation() {
        val result = scene("""{"id":"g","type":"group","elements":[{"id":"p","type":"playPause","widthDp":60,"heightDp":60}]}""")
        assertEquals("g", play(result).relativeTo)
        assertEquals(60f, play(result).widthDp!!, 0f)
        assertTrue(result.first { it.spec.type == "group" }.spec.extras!!.children.isEmpty())
    }

    @Test fun compoundImageGesturesArePreserved() {
        val result = scene("""{"id":"image","type":"image","tap":["playPause","toggle:detail"],"asset":"play.png"}""")
        assertTrue(result.any { it.spec.id == "image" && it.spec.type == "image" })
        assertEquals("playPause", play(result).type)
    }

    @Test fun hiddenExplicitPlayHasAStableFallbackDuringDrag() {
        val body = """{"id":"p","type":"playPause","visibleWhen":"@detail","widthDp":64,"heightDp":64}"""
        val off = scene(body)
        val on = scene(body, setOf("detail"))
        assertEquals(play(off).id, play(on).id)
        val travel = MscsTravel(MscsDragSpec("detail", "up"), false, 200f, 1f)
        val preview = mscsPreviewElements(off, on, travel, (off + on).map { it.spec.id }.distinct())
        assertNotNull(play(preview).extras!!.preview)
    }

    @Test fun generatedIdsDoNotCollideAndSiblingReferenceChainsAreRetained() {
        val result = scene("""{"id":"@host-play","type":"shape"},
            {"id":"g","type":"group","elements":[
            {"id":"a","type":"shape","widthDp":100,"heightDp":80},
            {"id":"b","type":"shape","relativeTo":"a","widthDp":50,"heightDp":40},
            {"id":"p","type":"image","relativeTo":"b","widthDp":56,"heightDp":56,"tap":"playPause"}]}""")
        assertEquals(result.size, result.map { it.spec.id }.distinct().size)
        val parent = result.single { it.spec.id == play(result).relativeTo }.spec
        assertEquals("shape", parent.type)
        assertEquals(50f, parent.widthDp!!, 0f)
        val grandparent = result.single { it.spec.id == parent.relativeTo }.spec
        assertEquals("g", grandparent.relativeTo)
    }
}
