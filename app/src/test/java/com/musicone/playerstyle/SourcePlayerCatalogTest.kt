package com.musicone.playerstyle

import com.musicone.source.runtime.SourcePlayerDeclaration
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

class SourcePlayerCatalogTest {
    private val builtIns = listOf(
        PlayerStyle("default", "跟随主音源", "default"),
        PlayerStyle("host:classic", "经典", "classic", author = "MusicOne"),
    )

    private fun pack(id: String, settings: Boolean = false): ByteArray {
        val manifest = if (settings) {
            JSONObject(classicPreset().manifest.toString()).put("id", id)
        } else {
            JSONObject()
                .put("format", "musicone-player").put("schemaVersion", 1).put("id", id).put("name", "测试播放器")
                .put("layouts", JSONObject().put("phonePortrait", JSONObject()
                    .put("elements", org.json.JSONArray().put(JSONObject()
                        .put("id", "title").put("type", "title")
                        .put("x", 0.5).put("y", 0.5).put("width", 0.5).put("heightDp", 40)))))
        }
        val output = ByteArrayOutputStream()
        MscsArchive.write(MscsPackage(manifest, emptyMap()), output)
        return output.toByteArray()
    }

    private fun opener(files: Map<String, ByteArray>): (String) -> ByteArrayInputStream = { path ->
        val bytes = files[path] ?: throw FileNotFoundException(path)
        ByteArrayInputStream(bytes)
    }

    @Test fun validPlayersBecomeBundledSourceStylesInDeclarationOrder() = runBlocking {
        val files = mapOf(
            "players/one.mscs" to pack("one", settings = true),
            "players/two.mscs" to pack("two"),
        )
        val styles = sourcePlayerStyles(
            sourceId = "org.example.src",
            sourceName = "测试音源",
            versionName = "1.2",
            declarations = listOf(
                SourcePlayerDeclaration("one", "一号", "players/one.mscs"),
                SourcePlayerDeclaration("two", "二号", "players/two.mscs", isDefault = true),
            ),
            open = opener(files),
        )
        assertEquals(listOf("source:org.example.src:one", "source:org.example.src:two"), styles.map { it.key })
        assertEquals(listOf("一号", "二号"), styles.map { it.name })
        assertEquals(listOf("bundled", "bundled"), styles.map { it.kind })
        assertEquals(listOf("测试音源", "测试音源"), styles.map { it.sourceName })
        assertEquals(listOf("org.example.src", "org.example.src"), styles.map { it.sourceId })
        assertTrue("phonePortrait" in styles[0].forms && "phoneLandscape" in styles[0].forms)
        assertTrue("tabletPortrait" in styles[0].forms && "tabletLandscape" in styles[0].forms)
        assertTrue(styles[0].hasSettings)
        assertFalse(styles[1].hasSettings)
        assertFalse(styles[0].preferred)
        assertTrue(styles[1].preferred)
        assertNotNull(styles[0].load)
        assertEquals("one", styles[0].load!!().manifest.getString("id"))
    }

    @Test fun singleBadPlayerOnlySkipsItselfAndReportsReason() {
        val good = pack("good")
        val files = mapOf(
            "players/good.mscs" to good,
            "players/bad.mscs" to "not-a-player".toByteArray(),
            "players/good2.mscs" to good,
        )
        val errors = mutableListOf<String>()
        val styles = sourcePlayerStyles(
            sourceId = "org.example.src",
            sourceName = "测试音源",
            versionName = "1.0",
            declarations = listOf(
                SourcePlayerDeclaration("good", "可用一", "players/good.mscs"),
                SourcePlayerDeclaration("missing", "缺文件", "players/missing.mscs"),
                SourcePlayerDeclaration("bad", "坏内容", "players/bad.mscs"),
                SourcePlayerDeclaration("good2", "可用二", "players/good2.mscs"),
            ),
            open = opener(files),
            onError = { errors += it },
        )
        assertEquals(listOf("source:org.example.src:good", "source:org.example.src:good2"), styles.map { it.key })
        assertEquals(2, errors.size)
        assertTrue(errors.any { "缺文件" in it && "missing.mscs" in it })
        assertTrue(errors.any { "坏内容" in it })
    }

    @Test fun declarationErrorsAreForwardedWithoutDroppingValidEntries() {
        val files = mapOf("players/one.mscs" to pack("one"))
        val errors = mutableListOf<String>()
        val styles = sourcePlayerStyles(
            sourceId = "src",
            sourceName = "音源",
            versionName = "1",
            declarations = listOf(SourcePlayerDeclaration("one", "一", "players/one.mscs")),
            declarationErrors = listOf("第 2 个播放页 的 id 不合法"),
            open = opener(files),
            onError = { errors += it },
        )
        assertEquals(1, styles.size)
        assertTrue(errors.contains("第 2 个播放页 的 id 不合法"))
    }

    @Test fun removedOrUpdatedPlayerFallsBackToClassicAndKeepsSettings() {
        val styleKey = sourcePlayerKey("qq", "one")
        val backing = mutableMapOf<String, String>()
        val store = MscsValueStore({ backing[it] }, { key, raw -> backing[key] = raw })
        val definitions = parseMscsSettings(JSONObject(classicPreset().manifest.toString()))
        store.update(styleKey, definitions, "showLyrics", false)

        val files = mapOf("players/one.mscs" to pack("one", settings = true))
        val installed = sourcePlayerStyles("qq", "QQ音乐", "1.0",
            listOf(SourcePlayerDeclaration("one", "一", "players/one.mscs", true)),
            open = opener(files))
        val all = builtIns + installed
        assertSame(installed.single(), resolvePlayer(all, styleKey, "qq", "phone").style)
        assertEquals(PlayerFallback.NONE, resolvePlayer(all, styleKey, "qq", "phone").reason)

        // 更新后播放页被移除：请求的键失效，回落经典且不修改用户选择。
        val updated = builtIns + sourcePlayerStyles("qq", "QQ音乐", "1.1",
            listOf(SourcePlayerDeclaration("other", "另一个", "players/other.mscs")),
            open = opener(mapOf("players/other.mscs" to pack("other"))))
        val fallback = resolvePlayer(updated, styleKey, "qq", "phone")
        assertNull(fallback.style)
        assertEquals(PlayerFallback.UNAVAILABLE, fallback.reason)
        assertEquals("host:classic", playerManagerChoice(updated, "qq", "phone", styleKey).key)

        // 卸载音源同样没有该条目，直接走经典。
        assertNull(resolvePlayer(builtIns, styleKey, "qq", "phone").style)

        // 重新安装/更新后同一源与条目 id 恢复原设置值。
        val reinstalled = sourcePlayerStyles("qq", "QQ音乐", "1.2",
            listOf(SourcePlayerDeclaration("one", "一", "players/one.mscs")),
            open = opener(files))
        val restored = reinstalled.single()
        assertEquals(styleKey, restored.key)
        assertEquals(false, store.read(restored.key, definitions)["showLyrics"])
        assertNull(backing.entries.firstOrNull { it.key != mscsStorageKey(styleKey) })
    }

    @Test fun defaultOnlyDrivesFollowMainSourceAndNeverAutoSelectsExplicitChoice() {
        val files = mapOf("players/one.mscs" to pack("one"), "players/two.mscs" to pack("two"))
        val styles = sourcePlayerStyles("qq", "QQ音乐", "1.0", listOf(
            SourcePlayerDeclaration("one", "一", "players/one.mscs"),
            SourcePlayerDeclaration("two", "二", "players/two.mscs", isDefault = true),
        ), open = opener(files))
        val all = builtIns + styles
        assertSame(styles[1], resolvePlayer(all, "default", "qq", "phone").style)
        assertNull(resolvePlayer(all, "default", "kugou", "phone").style)
        assertSame(styles[0], resolvePlayer(all, styles[0].key, "qq", "phone").style)

        val noDefault = sourcePlayerStyles("qq", "QQ音乐", "1.0",
            listOf(SourcePlayerDeclaration("one", "一", "players/one.mscs")), open = opener(files))
        assertNull(resolvePlayer(builtIns + noDefault, "default", "qq", "phone").style)
        assertNotNull(resolvePlayer(builtIns + noDefault, "source:qq:one", "qq", "phone").style)
    }
}
