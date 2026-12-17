package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MscsPreferencesTest {
    private fun manifest(): JSONObject = JSONObject()
        .put("settings", JSONArray()
            .put(JSONObject()
                .put("key", "showLyrics")
                .put("label", "显示歌词")
                .put("type", "switch")
                .put("default", true))
            .put(JSONObject()
                .put("key", "lyricsSize")
                .put("label", "歌词字号")
                .put("type", "slider")
                .put("default", 18)
                .put("min", 12)
                .put("max", 28))
            .put(JSONObject()
                .put("key", "coverShape")
                .put("label", "封面形状")
                .put("type", "choice")
                .put("default", "圆角")
                .put("options", JSONArray().put("方形").put("圆角").put("圆形")))
            .put(JSONObject()
                .put("key", "broken")
                .put("type", "unknown")))

    @Test
    fun parseSettingsReadsAllTypesAndSkipsUnknown() {
        val definitions = parseMscsSettings(manifest())
        assertEquals(listOf("showLyrics", "lyricsSize", "coverShape"), definitions.map { it.key })
        assertEquals(MscsSettingType.SWITCH, definitions[0].type)
        assertEquals(true, definitions[0].defaultValue)
        assertEquals(12f, definitions[1].min)
        assertEquals(28f, definitions[1].max)
        assertEquals(18f, definitions[1].defaultValue)
        assertEquals(listOf("方形", "圆角", "圆形"), definitions[2].options)
        assertEquals("圆角", definitions[2].defaultValue)
    }

    @Test
    fun valuesAreIsolatedByStyleKeyAndNormalized() {
        val backing = mutableMapOf<String, String>()
        val store = MscsValueStore(
            readRaw = { key -> backing[key] },
            writeRaw = { key, raw -> backing[key] = raw },
        )
        val definitions = parseMscsSettings(manifest())

        // 未修改时不落盘默认值，只返回内存默认结果。
        assertEquals(
            mapOf("showLyrics" to true, "lyricsSize" to 18f, "coverShape" to "圆角"),
            store.read("custom:a", definitions),
        )
        assertEquals(0, backing.size)

        store.update("custom:a", definitions, "showLyrics", false)
        store.update("custom:a", definitions, "lyricsSize", 99f)
        store.update("custom:a", definitions, "coverShape", "不存在")
        store.update("custom:b", definitions, "showLyrics", true)
        store.update("custom:b", definitions, "lyricsSize", 20f)

        val first = store.read("custom:a", definitions)
        assertEquals(false, first["showLyrics"])
        assertEquals(28f, first["lyricsSize"])
        assertEquals("圆角", first["coverShape"])
        val second = store.read("custom:b", definitions)
        assertEquals(true, second["showLyrics"])
        assertEquals(20f, second["lyricsSize"])
        assertEquals(2, backing.size)
    }

    @Test
    fun corruptStoredJsonFallsBackToDefaults() {
        val backing = mutableMapOf(mscsStorageKey("classic") to "{oops")
        val store = MscsValueStore(
            readRaw = { key -> backing[key] },
            writeRaw = { key, raw -> backing[key] = raw },
        )
        val values = store.read("classic", parseMscsSettings(manifest()))
        assertEquals(true, values["showLyrics"])
        assertEquals(18f, values["lyricsSize"])
        assertEquals("圆角", values["coverShape"])
    }

    @Test
    fun sliderValueTextDropsTrailingZeros() {
        assertEquals("18", formatMscsSliderValue(18f))
        assertEquals("0.5", formatMscsSliderValue(0.5f))
        assertEquals("-1.25", formatMscsSliderValue(-1.25f))
        assertEquals("0", formatMscsSliderValue(-0.001f))
    }
}