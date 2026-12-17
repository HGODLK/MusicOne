package com.musicone.playerstyle

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 清单的校验、状态叠加与取值规则。 */
class MscsExtendedTest {
    private fun manifest(element: String, extra: String = "") = JSONObject("""{"format":"musicone-player",
        "schemaVersion":1,"id":"t","name":"t","version":"1"$extra,
        "layouts":{"phonePortrait":{"elements":[$element]}}}""")

    private fun accepts(element: String, extra: String = ""): JSONObject =
        manifest(element, extra).also { validateMscs(MscsPackage(it, emptyMap())) }

    private fun rejects(element: String, extra: String = "") {
        assertThrows(IllegalArgumentException::class.java) { accepts(element, extra = extra) }
    }

    private fun element(type: String, body: String = "") =
        """{"id":"e","type":"$type","x":0.5,"y":0.5,"widthDp":100,"heightDp":100${if (body.isEmpty()) "" else ",$body"}}"""

    private fun parse(json: JSONObject, active: Set<String>?) = parseMscsLayout(
        json.getJSONObject("layouts").getJSONObject("phonePortrait"), emptyMap(), active).elements.single()

    @Test fun everyElementAcceptsGesturesExceptPlayButton() {
        for (type in listOf("artwork", "title", "artist", "progress", "lyrics", "favorite", "queue", "shape", "quality", "next"))
            accepts(element(type, """"tap":["toggle:lyrics","menu"],"longPress":"none""""))
        rejects(element("playPause", """"tap":"menu""""))
        rejects(element("controls", """"doubleTap":"favorite""""))
        rejects(element("progress", """"swipeLeft":"next""""))
        rejects(element("title", """"tap":"openUrl""""))
        rejects(element("title", """"tap":"toggle:unknown""""))
        rejects(element("title", """"tap":"on:playing""""))
    }

    @Test fun stateOverridesStackAndReleaseFixedSize() {
        val json = accepts(element("artwork", """"style":{"corner":10,"border":2},"states":{
            "paused":{"scale":0.8,"duration":400},"lyrics":{"x":0.1,"widthDp":50},"paused+lyrics":{"opacity":0.5,"style":{"corner":4}}}"""))
        val both = parse(json, setOf("paused", "lyrics"))
        assertEquals(.1f, both.x, .001f)
        assertEquals(.8f, requireNotNull(both.extras).scaleX, .001f)
        assertEquals(2f, both.extras!!.borderDp, .001f)
        assertEquals(400, both.extras!!.timings.getValue("paused").durationMs)
        assertEquals(1f, parse(json, setOf("playing")).extras!!.scaleX, .001f)
    }

    @Test fun actionsAndConditions() {
        assertEquals(MscsAction("toggle", "lyrics"), parseMscsAction("toggle:lyrics"))
        assertEquals(-10_000L, parseMscsAction("seek:-10")!!.seekMs)
        assertNull(parseMscsAction("seek:0"))
        assertTrue(mscsConditionHolds("paused+!favorite", setOf("paused")))
        assertFalse(mscsConditionHolds("paused+!favorite", setOf("paused", "favorite")))
    }

    @Test fun motionsNeedKnownTriggersAndOrderedFrames() {
        accepts(element("shape", """"animate":[{"when":"playing","property":"rotate","to":360,"duration":9000,"loop":true}],
            "bind":{"scale":{"from":"@audio.bass","range":[1,1.2]}}"""))
        rejects(element("shape", """"animate":[{"when":"dancing","property":"rotate","to":1}]"""))
        rejects(element("shape", """"animate":[{"when":"tap","property":"scale","keyframes":[[0,1],[0.8,2]]}]"""))
        rejects(element("shape", """"bind":{"scale":{"from":"@gps","range":[0,1]}}"""))
        assertEquals(setOf("@audio.bass"), mscsBoundSignals(JSONObject("""{"a":[{"bind":{"x":{"from":"@audio.bass","range":[0,1]}}}]}""")))
    }

    @Test fun groupsDoNotNestAndReservedStatesStayWithHost() {
        val child = """{"id":"c","type":"title","x":0.5,"y":0.5}"""
        accepts(element("group", """"elements":[$child]"""))
        rejects(element("group", """"elements":[{"id":"g","type":"group","x":0,"y":0,"elements":[$child]}]"""))
        accepts(element("title", """"tap":"toggle:more""""), extra = ""","states":[{"key":"more","default":true}]""")
        rejects(element("title"), extra = ""","states":[{"key":"playing"}]""")
    }

    @Test fun pageStateRemembersOnlyDeclaredSwitches() {
        var stored: String? = null
        fun page() = MscsPageState(listOf(MscsStateDefinition("keep", false, true), MscsStateDefinition("temp", false, false)), null, { stored }, { stored = it })
        val first = page()
        first.toggle("keep"); first.toggle("temp"); first.set("lyrics", true)
        assertTrue(first.closesLyricsFirst)
        first.reset()
        assertEquals(setOf("playing", "keep"), first.active(playing = true, favorite = false))
        assertTrue(page().isOn("keep"))
        assertFalse(page().isOn("temp"))
    }

    @Test fun ringTextAndCoverRelease() {
        val ring = MscsRingSpec(0f, 360f)
        val size = Size(100f, 100f)
        assertEquals(.25f, mscsRingFraction(Offset(100f, 50f), size, ring), .001f)
        assertEquals(.75f, mscsRingFraction(Offset(0f, 50f), size, ring), .001f)
        assertEquals(1f, mscsRingFraction(Offset(30f, 100f), size, MscsRingSpec(0f, 180f)), .001f)
        assertEquals("A/ {what}", fillMscsText("{title}/{album} {what}") { if (it == "title") "A" else null })
        assertEquals(-1, mscsLyricIndex(listOf(100L, 200L), 50L))
        fun release(distance: Float, velocity: Float, next: Boolean = true) = mscsCoverRelease(distance, velocity, true, next)
        assertEquals(1, release(50f, 0f))
        assertEquals(0, release(50f, 0f, next = false))
        // 歌词页的小封面只有 56dp，轻轻拖 22dp 不切歌。
        assertEquals(0, release(22f, 100f))
        assertEquals(-1, release(-14f, -300f))
        assertEquals(0, release(-11f, -900f))
        assertEquals(0, release(80f, -400f))
    }

    @Test fun blurKeepsFlatColorAndHue() {
        val pixels = IntArray(64) { 0xFF336699.toInt() }
        blurMscsPixels(pixels, 8, 8, 2)
        assertTrue(pixels.all { it == 0xFF336699.toInt() })
        assertEquals("#336699", MscsHsv(210f, 2f / 3f, .6f).hex())
    }
}
