package com.musicone.source.runtime

import com.musicone.source.sdk.SourceKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SourceManifestTest {
    private val manifest = """{
        "id":"org.example.source","name":"测试音源","kind":"SUPPLEMENTAL",
        "versionCode":10,"versionName":"1.10.0","capabilities":[],
        "entryClass":"org.example.Source","apiVersion":1,"minAndroid":23,
        "kotlinVersion":"2.3.21","composeVersion":"1.11.4"
    }"""

    private fun withPlayers(players: JSONArray): SourceManifest =
        SourceManifest.parse(JSONObject(manifest).put("players", players).toString())

    private fun player(id: String = "one", name: String = "一号", asset: String = "players/one.mscs",
        default: Any? = null): JSONObject = JSONObject().put("id", id).put("name", name).put("asset", asset)
        .apply { if (default != null) put("default", default) }

    @Test fun playersAreParsedInOrderWithSingleDefault() {
        val parsed = withPlayers(JSONArray()
            .put(player("one", "一号", "players/one.mscs"))
            .put(player("two", "二号", "players/two.mscs", true)))
        assertEquals(listOf("one", "two"), parsed.players.map { it.id })
        assertEquals(listOf("一号", "二号"), parsed.players.map { it.name })
        assertEquals(listOf(false, true), parsed.players.map { it.isDefault })
        assertEquals("players/one.mscs", parsed.players.first().asset)
        assertTrue(parsed.playerErrors.isEmpty())
        val legacy = SourceManifest.parse(manifest)
        assertTrue(legacy.players.isEmpty())
        assertTrue(legacy.playerErrors.isEmpty())
    }

    @Test fun malformedDeclarationOnlySkipsThatPlayer() {
        val parsed = withPlayers(JSONArray()
            .put("not-an-object")
            .put(player(id = "bad id"))
            .put(player(id = "dup"))
            .put(player(id = "dup"))
            .put(player(id = "empty-name", name = "  "))
            .put(player(id = "long-name", name = "长".repeat(65)))
            .put(player(id = "no-suffix", asset = "players/one.json"))
            .put(player(id = "traversal", asset = "../one.mscs"))
            .put(player(id = "absolute", asset = "/players/one.mscs"))
            .put(player(id = "backslash", asset = "players\\one.mscs"))
            .put(player(id = "scheme", asset = "https://x/one.mscs"))
            .put(player(id = "bad-default", default = "yes"))
            .put(player(id = "default-a", default = true))
            .put(player(id = "default-b", default = true))
            .put(player(id = "good", name = "可用", asset = "players/good.mscs")))
        assertEquals(listOf("dup", "default-a", "good"), parsed.players.map { it.id })
        assertEquals(listOf(true, false), parsed.players.takeLast(2).map { it.isDefault })
        assertEquals(12, parsed.playerErrors.size)
        assertTrue(parsed.playerErrors.any { "第 1 个播放页" in it })
        assertTrue(parsed.playerErrors.any { "id 重复" in it })
        assertTrue(parsed.playerErrors.any { "重复声明 default" in it })
    }

    @Test fun playersFieldShapeAndCountAreBounded() {
        assertEquals(listOf("players 必须是数组"),
            SourceManifest.parse(JSONObject(manifest).put("players", "x").toString()).playerErrors)
        val tooMany = JSONArray()
        repeat(SOURCE_PLAYER_MAX_COUNT + 2) { tooMany.put(player(id = "p$it", asset = "players/p$it.mscs")) }
        val parsed = withPlayers(tooMany)
        assertEquals(SOURCE_PLAYER_MAX_COUNT, parsed.players.size)
        assertTrue(parsed.playerErrors.any { "数量超过" in it })
        // 旧宿主忽略未知 players 字段，其余字段解析不受影响。
        val legacy = withPlayers(JSONArray().put(player()))
        assertEquals("org.example.source", legacy.descriptor.id)
        assertEquals(10L, legacy.descriptor.versionCode)
    }
    @Test fun omittedOptionalFieldsDoNotGrantPermissionsOrCapabilities() {
        val value = SourceManifest.parse(manifest)
        value.checkCompatibility(37)
        assertEquals(SourceKind.SUPPLEMENTAL, value.descriptor.kind)
        assertFalse(value.descriptor.useCustomPages)
        assertFalse(value.descriptor.requiresLogin)
        assertFalse(value.descriptor.permissions.replaceManualLyrics)
        assertFalse(value.descriptor.permissions.adjustLineOffset)
        assertEquals(0L, value.descriptor.presentation.lineLeadMs)
        assertEquals(0L, value.descriptor.presentation.wordLeadMs)
        assertEquals("猜你喜欢", value.descriptor.presentation.radioLabel)
    }
    @Test fun hostRejectsDifferentComposeRuntime() {
        assertThrows(IllegalArgumentException::class.java) {
            SourceManifest.parse(manifest.replace("1.11.4", "1.9.0")).checkCompatibility(37)
        }
    }
    @Test fun hostRejectsUnsupportedAndroidAndSdkVersions() {
        assertThrows(IllegalArgumentException::class.java) { SourceManifest.parse(manifest).checkCompatibility(22) }
        assertThrows(IllegalArgumentException::class.java) {
            SourceManifest.parse(manifest.replace("\"apiVersion\":1", "\"apiVersion\":2")).checkCompatibility(37)
        }
    }
}
