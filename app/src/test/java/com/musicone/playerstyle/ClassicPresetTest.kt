package com.musicone.playerstyle

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ClassicPresetTest {
    private val forms = listOf(
        "phonePortrait",
        "phoneLandscape",
        "phoneLandscapeReverse",
        "tabletPortrait",
        "tabletLandscape",
    )

    private val validTypes = setOf(
        "artwork", "title", "artist", "controls", "progress", "time",
        "lyrics", "favorite", "queue", "menu", "settings", "playPause",
    )

    private val validAnchors = setOf(
        "center", "topLeft", "topCenter", "topRight", "centerLeft",
        "centerRight", "bottomLeft", "bottomCenter", "bottomRight",
    )

    @Test
    fun classicPresetCoversAllFormsAndSchema() {
        val preset = classicPreset()
        val manifest = preset.manifest
        assertTrue(preset.assets.isEmpty())
        assertEquals("musicone-player", manifest.getString("format"))
        assertEquals(1, manifest.getInt("schemaVersion"))
        assertTrue(manifest.getString("id").isNotBlank())
        assertTrue(manifest.getString("name").isNotBlank())
        assertTrue(manifest.getString("author").isNotBlank())
        assertTrue(manifest.getString("version").isNotBlank())
        assertTrue(manifest.getString("description").isNotBlank())

        val settings = parseMscsSettings(manifest)
        assertEquals(setOf("showCover", "showLyrics", "backgroundColor", "lyricsHeight"), settings.map { it.key }.toSet())
        assertEquals(
            setOf(MscsSettingType.SWITCH, MscsSettingType.SLIDER, MscsSettingType.CHOICE),
            settings.map { it.type }.toSet(),
        )
        val settingKeys = settings.map { it.key }.toSet()

        val layouts = manifest.getJSONObject("layouts")
        assertEquals(forms.toSet(), layouts.keys().asSequence().toSet())
        for (form in forms) {
            val layout = layouts.getJSONObject(form)
            val background = layout.getJSONObject("background")
            assertTrue(background.getString("type") in setOf("solid", "gradient", "image", "flow"))
            val elements = layout.getJSONArray("elements")
            assertTrue("$form 应包含元素", elements.length() > 0)
            val ids = mutableSetOf<String>()
            val types = mutableSetOf<String>()
            for (index in 0 until elements.length()) {
                val element = elements.getJSONObject(index)
                val id = element.getString("id")
                assertTrue("$form 的元素缺少 id", id.isNotBlank())
                assertTrue("$form 元素 id 重复：$id", ids.add(id))
                assertTrue(element.getString("type") in validTypes)
                assertTrue(element.getString("anchor") in validAnchors)
                assertTrue(element.has("x") && element.has("y"))
                assertTrue(element.has("dx") && element.has("dy"))
                assertTrue(element.has("width") || element.has("widthDp"))
                assertTrue(element.has("height") || element.has("heightDp"))
                element.optString("visibleWhen").takeIf { it.isNotEmpty() }?.let { key ->
                    assertTrue("$form 的可见条件 $key 未在 settings 中声明", key in settingKeys)
                }
                types += element.getString("type")
            }
            assertEquals("$form 应覆盖全部基础元素类型", validTypes, types)
        }
    }

    @Test
    fun classicPresetRoundTripsThroughArchive() {
        val preset = classicPreset()
        val output = ByteArrayOutputStream()
        MscsArchive.write(preset, output)
        val restored = MscsArchive.read(ByteArrayInputStream(output.toByteArray()))
        validateMscs(preset)
        assertEquals(preset.manifest.toString(), restored.manifest.toString())
        assertTrue(preset.assets.isEmpty())
        assertTrue(restored.assets.isEmpty())
        assertTrue(restored.manifest.getJSONObject("layouts").has("phoneLandscapeReverse"))
    }
}
