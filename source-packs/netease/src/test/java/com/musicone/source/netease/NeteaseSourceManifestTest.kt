package com.musicone.source.netease

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseSourceManifestTest {
    @Test fun realEntryMatchesTheDistributedManifest() {
        val json = javaClass.classLoader!!.getResourceAsStream("musicone-source.json")!!
            .bufferedReader().use { JSONObject(it.readText()) }
        val entry = NeteaseSourceEntry()
        val actual = entry.descriptor
        assertEquals(json.getString("entryClass"), entry.javaClass.name)
        assertEquals(json.getString("id"), actual.id)
        assertEquals(json.getString("name"), actual.name)
        assertEquals(json.getString("kind"), actual.kind.name)
        assertEquals(json.getLong("versionCode"), actual.versionCode)
        assertEquals(json.getString("versionName"), actual.versionName)
        assertEquals(json.getBoolean("useCustomPages"), actual.useCustomPages)
        assertEquals(json.getBoolean("requiresLogin"), actual.requiresLogin)
        val capabilities = json.getJSONArray("capabilities")
        assertEquals((0 until capabilities.length()).map { capabilities.getString(it) }.toSet(),
            actual.capabilities.map { it.name }.toSet())
        val permissions = json.getJSONObject("permissions")
        assertEquals(permissions.getBoolean("editTrackMetadata"), actual.permissions.editTrackMetadata)
        assertEquals(permissions.getBoolean("replaceManualLyrics"), actual.permissions.replaceManualLyrics)
        assertEquals(permissions.getBoolean("adjustLineOffset"), actual.permissions.adjustLineOffset)
        val presentation = json.getJSONObject("presentation")
        assertEquals(presentation.getLong("pageColorArgb"), actual.presentation.pageColorArgb)
        assertEquals(presentation.getLong("radioColorArgb"), actual.presentation.radioColorArgb)
        assertEquals(presentation.getString("radioLabel"), actual.presentation.radioLabel)
        assertEquals(presentation.getLong("lineLeadMs"), actual.presentation.lineLeadMs)
        assertEquals(presentation.getLong("wordLeadMs"), actual.presentation.wordLeadMs)
        val light = presentation.getJSONArray("radioPaletteLight")
        val dark = presentation.getJSONArray("radioPaletteDark")
        assertEquals((0 until light.length()).map { light.getLong(it) }, actual.presentation.radioPaletteLight)
        assertEquals((0 until dark.length()).map { dark.getLong(it) }, actual.presentation.radioPaletteDark)
        assertEquals(5, actual.presentation.radioPaletteLight.size)
        assertEquals(5, actual.presentation.radioPaletteDark.size)
        assertFalse("新网易云不再自绘页面，播放页使用宿主公共实现", actual.useCustomPages)
    }

    @Test fun lyricLeadOffsetsKeepTheAgreedShift() {
        val presentation = NeteaseSourceEntry().descriptor.presentation
        // 相对上一包统一延后 600ms，保持整行与逐字之间的时间差。
        assertEquals(745L - 600L, presentation.lineLeadMs)
        assertEquals(-100L - 600L, presentation.wordLeadMs)
        assertEquals(745L - 600L, NETEASE_LINE_LEAD_MS)
        assertEquals(-100L - 600L, NETEASE_WORD_LEAD_MS)
    }
}