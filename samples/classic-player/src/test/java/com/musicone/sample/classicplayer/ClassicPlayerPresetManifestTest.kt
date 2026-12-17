package com.musicone.sample.classicplayer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipInputStream

class ClassicPlayerPresetManifestTest {
    private val allowedTypes = setOf(
        "artwork", "title", "artist", "controls", "progress", "time",
        "lyrics", "favorite", "queue", "menu", "settings", "playPause",
    )

    private fun presetText(): String {
        val bytes = javaClass.classLoader!!.getResourceAsStream(CLASSIC_PLAYER_ASSET)!!.use { it.readBytes() }
        assertTrue("内嵌播放器应为 ZIP 格式的 .mscs", bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "manifest.json") {
                    return zip.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
        error(".mscs 缺少 manifest.json")
    }

    @Test
    fun presetIsMscsZipWithRequiredFormatFields() {
        val json = JSONObject(presetText())
        assertEquals("musicone-player", json.getString("format"))
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals("classic-player-preset", json.getString("id"))
        assertTrue(json.getString("name").isNotBlank())
        val layouts = json.getJSONObject("layouts")
        val portrait = layouts.getJSONObject("phonePortrait")
        assertTrue(portrait.getJSONArray("elements").length() > 0)
    }

    @Test
    fun phonePortraitElementsUseRatioCoordinatesAndSupportedTypes() {
        val json = JSONObject(presetText())
        val elements = json.getJSONObject("layouts").getJSONObject("phonePortrait")
            .getJSONArray("elements")
        val ids = HashSet<String>()
        val types = HashSet<String>()
        for (index in 0 until elements.length()) {
            val element = elements.getJSONObject(index)
            val id = element.getString("id")
            val type = element.getString("type")
            assertTrue("元素 id 重复：$id", ids.add(id))
            assertTrue("不支持的元素类型：$type", type in allowedTypes)
            types += type
            for (key in listOf("x", "y", "width", "height")) {
                val raw = element.opt(key)
                assertTrue("元素 $id 缺少数值字段 $key", raw is Number)
                val value = (raw as Number).toDouble()
                assertTrue("元素 $id 的 $key 必须是有限数值", value.isFinite())
                assertTrue("元素 $id 的 $key 必须在 0..1 之间", value in 0.0..1.0)
            }
            val width = element.getDouble("width")
            val height = element.getDouble("height")
            val x = element.getDouble("x")
            val y = element.getDouble("y")
            assertTrue("元素 $id 宽度必须大于 0", width > 0.0)
            assertTrue("元素 $id 高度必须大于 0", height > 0.0)
            assertTrue("元素 $id 横向越界", x - width / 2f >= -1e-6 && x + width / 2f <= 1.000001f)
            assertTrue("元素 $id 纵向越界", y - height / 2f >= -1e-6 && y + height / 2f <= 1.000001f)
        }
        assertTrue(
            "经典布局样例应覆盖主要部件",
            types.containsAll(
                setOf(
                    "artwork", "title", "artist", "controls", "progress", "time",
                    "lyrics", "favorite", "queue", "menu", "settings", "playPause",
                ),
            ),
        )
    }
}
