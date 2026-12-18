package com.musicone.playerstyle

import com.musicone.*
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CroissantCompositionTest {
    private fun pack(body: String, extra: String = "") = MscsPackage(JSONObject("""{
        "format":"musicone-player","schemaVersion":2,"capability":"croissant","id":"sample","name":"样例","version":"1",
        $extra "layouts":{"phonePortrait":{"elements":[$body]}}}"""), emptyMap())

    @Test fun independentInstancesAndTemplateData() {
        val p = pack("""{"id":"cell","type":"repeat","items":[{"key":"a","title":"周一"},{"key":"b","title":"周二"}],
            "template":{"type":"component","use":"label","props":{"title":"@prop.title"}}}""",
            """"tokens":{"ink":"#FFFFFF"},"components":{"label":{"variables":{"lit":0},
            "commands":{"flip":{"lit":["not","@local.lit"]}},"element":{"type":"text","text":"@prop.title","tap":"local:flip",
            "style":{"color":"@token.ink"},"x":0.5,"y":0.5,"widthDp":60,"heightDp":30,
            "bind":{"opacity":{"from":"@local.lit","range":[0.4,1]}}}}},""")
        val original = p.manifest.toString()
        val doc = mscsLayout(p, "phonePortrait")!!
        val cells = doc.getJSONArray("elements")
        assertEquals("run:cell_b_flip", cells.getJSONObject(1).getString("tap"))
        assertEquals("周二", cells.getJSONObject(1).getString("text"))
        assertEquals("@var.cell_a_lit", cells.getJSONObject(0).getJSONObject("bind").getJSONObject("opacity").getString("from"))
        assertTrue(doc.getJSONObject("commands").getJSONObject("cell_b_flip").has("cell_b_lit"))
        assertEquals(2, doc.getJSONObject("variables").length())
        assertEquals(original, p.manifest.toString())
        assertEquals(2, mscsLayout(p, "phonePortrait")!!.getJSONArray("elements").length())
    }

    @Test fun refusesRecursiveComponents() {
        val p = pack("""{"type":"component","use":"loop","id":"a"}""",
            """"components":{"loop":{"element":{"type":"component","use":"loop"}}},""")
        assertThrows(IllegalArgumentException::class.java) { validateMscs(p) }
    }

    @Test fun nestedSignalsAreSubscribedAndMapped() {
        val p = pack("""{"type":"shape","shape":"circle","id":"dial","x":0.5,"y":0.5,"widthDp":40,"heightDp":40,
            "bind":{"rotate":{"from":["+","@progress",["*",0.5,"@audio.bass"]],"in":[0,1,1.5],"range":[0,90,180]}}}""")
        val layout = mscsLayout(p, "phonePortrait")!!
        val b = parseMscsBinds(layout.getJSONArray("elements").getJSONObject(0)).single()
        assertTrue("@audio.bass" in mscsBoundSignals(layout))
        val value = b.expression!!.number { if (it == "@progress") 1f else .5f }
        assertEquals(135f, b.curve!!.at(value), .001f)
    }

    @Test fun shortWordsKeepMovingAfterSweepEnds() {
        val p = pack("""{"id":"line","type":"lyrics","x":0.5,"y":0.5,"widthDp":300,"heightDp":160,
            "wordBind":{"y":{"from":"@word.elapsed","in":[0,200,400],"range":[0,-1,-2]}}}""")
        val binding = parseMscsWordBinds(mscsLayout(p,"phonePortrait")!!.getJSONArray("elements").getJSONObject(0))
        assertEquals(-1f, lyricWordPose(binding.binds, 1f, 80f, 1f, 200f).yDp, .001f)
        assertEquals(-2f, lyricWordPose(binding.binds, 1f, 80f, 1f, 400f).yDp, .001f)
        p.manifest.remove("capability")
        p.manifest.put("schemaVersion", 1)
        assertThrows(IllegalArgumentException::class.java) { validateMscs(p) }
    }

    @Test fun waveBridgeIsOptionalAndRequiresAnOverlappingV2Wave() {
        fun element(value: String, overlap: Double = 1.0) = JSONObject("""{"wordBind":{"overlap":$overlap,"bridgeMs":$value}}""")
        assertEquals(0L, parseMscsWordBinds(JSONObject()).bridgeMs)
        assertThrows(IllegalArgumentException::class.java) { validateMscsLyricBinds(element("80"), "词") }
        for (bad in listOf("-1", "151", "1.5", "true")) {
            assertThrows(IllegalArgumentException::class.java) { validateMscsLyricBinds(element(bad), "词", true) }
        }
        assertThrows(IllegalArgumentException::class.java) { validateMscsLyricBinds(element("80", 0.0), "词", true) }
        validateMscsLyricBinds(element("80"), "词", true)
        assertEquals(80L, parseMscsWordBinds(element("80")).bridgeMs)
    }

    @Test fun sampleWorksInEveryForm() {
        val root = listOf(File(".."), File(".")).first { File(it, "测试播放器/播放器/GPT 6.3 Astra（疑似AM）.mscs").isFile }
        val pack = File(root, "测试播放器/播放器/GPT 6.3 Astra（疑似AM）.mscs").inputStream().use(MscsArchive::read)
        for (form in listOf("phonePortrait", "phoneLandscape", "tabletPortrait", "tabletLandscape")) {
            val layout = requireNotNull(mscsLayout(pack, form))
            val elements = parseMscsLayout(layout, mapOf("translation" to true, "spacing" to 20, "farBlur" to true), setOf("playing", "lyrics")).elements
            assertTrue(elements.any { it.type == "artwork" })
            assertTrue(elements.any { it.type == "playPause" })
            val bindings = elements.single { it.type == "lyrics" }.extras!!.wordBinds
            assertTrue(bindings.splitChars && bindings.overlap > 0f)
            assertEquals(150L, bindings.bridgeMs)
            assertEquals(-3.2f, lyricWordPose(bindings.binds, 1f, 520f, 1f).yDp, .001f)
            assertTrue(bindings.binds.any { it.source == LyricWordSignal.ELAPSED })
            // 同一时刻，前一个字已经抬起，下个词的首字也开始跟随；停顿后不能提前动。
            val ranges = listOf("love", "中文", "かな").mapIndexed { index, text ->
                val start = listOf(0L, 400L, 1200L)[index]
                LyricHighlightRange(index * 4, index * 4 + text.length, LyricWord(start, start + 400L, text))
            }
            val cells = (0..3).map { LyricWaveCell(0, it / 4f, (it + 1) / 4f) } +
                listOf(1, 2).flatMap { listOf(LyricWaveCell(it, 0f, .5f), LyricWaveCell(it, .5f, 1f)) }
            val wave = LyricWordWave(ranges, cells, bindings.overlap)
            wave.update { if (it == 0) .9f else 0f }
            fun lift(cell: LyricWaveCell): Float {
                val whole = if (cell.rangeIndex == 0) .9f else 0f
                val progress = wave.pieceProgress(cell.rangeIndex, true, cell.start, cell.end, whole)
                return -lyricWordPose(bindings.binds, progress, 400f, 1f, (whole - cell.start) * 400f,
                    (cell.end - cell.start) * 400f).yDp
            }
            assertTrue(lift(cells[2]) > lift(cells[3]))
            assertTrue(lift(cells[3]) > lift(cells[4]) && lift(cells[4]) > 0f)
            assertEquals(0f, lift(cells[6]), .0001f)
        }
    }

    @Test fun historicalPlayersCanStillOpen() {
        val root = listOf(File(".."), File(".")).first { File(it, "测试播放器/播放器/GPT 6.3 Astra Classic iPod.mscs").isFile }
        val originals = File(root, "测试播放器/播放器").listFiles().orEmpty().filter { it.extension == "mscs" }
        assertTrue(originals.isNotEmpty())
        val paths = originals + File(root, "examples/DIAL-01.mscs")
        paths.forEach { file ->
            try {
                val pack = file.inputStream().use(MscsArchive::read)
                validateMscs(pack)
                pack.manifest.getJSONObject("layouts").keys().forEach { form ->
                    if (form in MSCS_LAYOUT_FORMS) assertNotNull(mscsLayout(pack, form))
                }
            } catch (e: Exception) { throw AssertionError(file.name, e) }
        }
    }
}
