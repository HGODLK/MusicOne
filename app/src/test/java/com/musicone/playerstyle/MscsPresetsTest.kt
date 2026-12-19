package com.musicone.playerstyle

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsPresetsTest {
    private fun preset(version: String = "1.0") = MscsPackage(JSONObject("""{
        "format":"musicone-preset","schemaVersion":2,"id":"demo.knob","name":"旋钮","version":"$version",
        "tokens":{"ink":"#FF101010"},
        "components":{
          "dot":{"element":{"type":"shape","shape":"circle","widthDp":8,"heightDp":8,"style":{"color":"@token.ink"}}},
          "knob":{"element":{"type":"image","asset":"assets/knob.png","widthDp":64,"heightDp":64}},
          "pair":{"element":{"type":"component","use":"dot"}}
        }}"""), mapOf("assets/knob.png" to byteArrayOf(1, 2, 3)))

    private fun player() = MscsPackage(JSONObject("""{"format":"musicone-player","schemaVersion":1,"id":"demo.player","name":"示例",
        "components":{"own":{"element":{"type":"text","text":"x"}}},"layouts":{}}"""), mapOf("assets/bg.jpg" to byteArrayOf(9)))

    @Test fun embedCopiesWithPrefixAndUpdatesInPlace() {
        validateMscsPreset(preset())
        val embedded = embedMscsPreset(player(), preset(), "knob")
        val manifest = embedded.manifest
        val components = manifest.getJSONObject("components")
        assertTrue(components.has("own"))
        assertEquals(setOf("own", "knob.dot", "knob.knob", "knob.pair"), components.keys().asSequence().toSet())
        assertEquals("@token.knob.ink", components.getJSONObject("knob.dot").getJSONObject("element").getJSONObject("style").getString("color"))
        assertEquals("assets/presets/knob/knob.png", components.getJSONObject("knob.knob").getJSONObject("element").getString("asset"))
        assertEquals("knob.dot", components.getJSONObject("knob.pair").getJSONObject("element").getString("use"))
        assertEquals("#FF101010", manifest.getJSONObject("tokens").getString("knob.ink"))
        assertEquals("croissant", manifest.getString("capability"))
        assertEquals(2, manifest.getInt("schemaVersion"))
        assertEquals("demo.knob", manifest.getJSONObject("presets").getJSONObject("knob").getString("id"))
        assertArrayEquals(byteArrayOf(1, 2, 3), embedded.assets["assets/presets/knob/knob.png"])
        assertNotNull(embedded.assets["assets/bg.jpg"])

        // 同名再引用：旧组件和旧素材被替换，不留残余。
        val smaller = MscsPackage(JSONObject(preset("2.0").manifest.toString()).apply {
            getJSONObject("components").remove("knob"); getJSONObject("components").remove("pair") }, emptyMap())
        val again = embedMscsPreset(embedded, smaller, "knob")
        assertEquals(setOf("own", "knob.dot"), again.manifest.getJSONObject("components").keys().asSequence().toSet())
        assertNull(again.assets["assets/presets/knob/knob.png"])
        assertEquals("2.0", again.manifest.getJSONObject("presets").getJSONObject("knob").getString("version"))
    }

    @Test fun invalidPresetsAreRejected() {
        fun bad(edit: JSONObject.() -> Unit) = assertThrows(IllegalArgumentException::class.java) {
            validateMscsPreset(MscsPackage(JSONObject(preset().manifest.toString()).apply(edit), emptyMap()))
        }
        bad { put("layouts", JSONObject()) }
        bad { put("id", "../x") }
        bad { remove("components"); remove("tokens") }
        bad { getJSONObject("components").put("bad name", JSONObject().put("element", JSONObject())) }
        bad { getJSONObject("components").put("noElement", JSONObject()) }
        assertThrows(IllegalArgumentException::class.java) { embedMscsPreset(player(), preset(), "bad.key") }
        assertThrows(IllegalArgumentException::class.java) {
            validateMscsPreset(MscsPackage(preset().manifest, mapOf("layouts/x.json" to byteArrayOf())))
        }
    }

    @Test fun archiveRoundTripKeepsPresetFormat() {
        val bytes = java.io.ByteArrayOutputStream().also { MscsArchive.write(preset(), it) }.toByteArray()
        val read = MscsArchive.readAny(bytes.inputStream())
        assertTrue(isMscsPreset(read.manifest))
        assertEquals(3, read.assets.getValue("assets/knob.png").size)
    }

    @Test fun storeSavesListsAndDeletes() {
        val dir = kotlin.io.path.createTempDirectory("presets").toFile()
        try {
            val store = MscsPresetStore(dir)
            assertEquals("demo.knob", store.save(preset()))
            assertEquals(listOf("旋钮"), store.list().map { it.getString("name") })
            assertNotNull(store.load("demo.knob"))
            assertTrue(store.delete("demo.knob"))
            assertTrue(store.list().isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
