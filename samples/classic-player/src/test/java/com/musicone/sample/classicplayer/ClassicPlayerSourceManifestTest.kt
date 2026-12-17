package com.musicone.sample.classicplayer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicPlayerSourceManifestTest {
    private fun sourceManifest(): JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("musicone-source.json")!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() },
    )

    @Test
    fun distributedManifestDeclaresMinimumHostAndEmptyCapabilities() {
        val json = sourceManifest()
        assertEquals(CLASSIC_SOURCE_ID, json.getString("id"))
        assertEquals(CLASSIC_SOURCE_NAME, json.getString("name"))
        assertEquals("MAIN", json.getString("kind"))
        assertEquals(CLASSIC_VERSION_CODE, json.getLong("versionCode"))
        assertEquals(CLASSIC_VERSION_NAME, json.getString("versionName"))
        assertEquals(ClassicPlayerSourceEntry::class.java.name, json.getString("entryClass"))
        assertEquals(1, json.getInt("apiVersion"))
        assertEquals(8L, json.getLong("minHostVersionCode"))
        assertEquals("0.4.2-杨枝甘露", json.getString("minHostVersionName"))
        assertEquals(23, json.getInt("minAndroid"))
        assertEquals("2.3.21", json.getString("kotlinVersion"))
        assertEquals("1.11.4", json.getString("composeVersion"))
        assertEquals(0, json.getJSONArray("capabilities").length())
        assertFalse(json.getBoolean("useCustomPages"))
        assertFalse(json.getBoolean("requiresLogin"))
    }

    @Test
    fun distributedManifestDeclaresEmbeddedMscsPlayer() {
        val players = sourceManifest().getJSONArray("players")
        assertEquals(1, players.length())
        val player = players.getJSONObject(0)
        assertEquals(CLASSIC_PLAYER_ID, player.getString("id"))
        assertEquals(CLASSIC_PLAYER_NAME, player.getString("name"))
        assertEquals(CLASSIC_PLAYER_ASSET, player.getString("asset"))
        assertTrue(player.getBoolean("default"))
        assertTrue("players 指向的 .mscs 必须随包生成", player.getString("asset").endsWith(".mscs"))
    }

    @Test
    fun realEntryMatchesTheDistributedManifest() {
        val json = sourceManifest()
        val entry = ClassicPlayerSourceEntry()
        val actual = entry.descriptor
        val capabilities = json.getJSONArray("capabilities")
        val declaredCapabilities = (0 until capabilities.length())
            .map { capabilities.getString(it) }.toSet()
        assertEquals(json.getString("id"), actual.id)
        assertEquals(json.getString("name"), actual.name)
        assertEquals(json.getString("kind"), actual.kind.name)
        assertEquals(json.getLong("versionCode"), actual.versionCode)
        assertEquals(json.getString("versionName"), actual.versionName)
        assertEquals(declaredCapabilities, actual.capabilities.map { it.name }.toSet())
        assertEquals(actual.capabilities, entry.implementedCapabilities)
        assertEquals(json.getBoolean("useCustomPages"), actual.useCustomPages)
        assertEquals(json.getBoolean("requiresLogin"), actual.requiresLogin)
        val permissions = json.getJSONObject("permissions")
        assertEquals(permissions.getBoolean("editTrackMetadata"), actual.permissions.editTrackMetadata)
        assertEquals(permissions.getBoolean("replaceManualLyrics"), actual.permissions.replaceManualLyrics)
        assertEquals(permissions.getBoolean("adjustLineOffset"), actual.permissions.adjustLineOffset)
        val presentation = json.getJSONObject("presentation")
        assertEquals(presentation.getLong("pageColorArgb"), actual.presentation.pageColorArgb)
    }

    @Test
    fun entryCanBeConstructedWithoutEnvironment() {
        val entry = ClassicPlayerSourceEntry()
        assertTrue(entry.descriptor.capabilities.isEmpty())
        assertEquals(CLASSIC_SOURCE_ID, entry.descriptor.id)
    }
}
