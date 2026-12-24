package com.musicone.playerstyle

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsScriptTest {
    private fun example() = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "测试播放器/播放器/GPT 6.3 Astra Classic iPod.mscs") }.first { it.isFile }.inputStream().use(MscsArchive::read)

    @Test fun api2StorageMatchesPreExtensionViewportAndExistingLogic() {
        val entry = "scripts/main.luau"
        val runtime = JSONObject().put("language", "luau").put("entry", entry).put("apiVersion", 2)
        val pack = MscsPackage(
            JSONObject().put("capability", "croissant").put("schemaVersion", 2).put("runtime", runtime),
            mapOf(entry to "return function(event) end".encodeToByteArray())
        )
        fun store() = ScriptProgram(requireNotNull(mscsProgram(pack)), "compat", namedInput = true).store

        // 固定扩展前的两种视口存储键，以及首次支持逻辑模式时的存储键。
        assertEquals("player_script_4820edca4f83e16238c747820eba30e3dd868b3a03026055a9ab6723478bc247", store())
        runtime.put("mode", "viewport")
        assertEquals("player_script_4820edca4f83e16238c747820eba30e3dd868b3a03026055a9ab6723478bc247", store())
        runtime.put("lyrics", true)
        assertEquals("player_script_b120cc4c617b9aa4e0994611b40c3c50669237c617b5200712ad413fc6730024", store())
        runtime.put("lyrics", false).put("mode", "logic")
        assertEquals("player_script_188799210ed6b3acccbac80596b3e5c1a40bcbe5aaebe6b0a698614223eb1241", store())
    }

    @Test fun explicitOptInAndLegacyFields() {
        val pack = example()
        assertNotNull(mscsProgram(pack))
        val layout = mscsLayout(pack, "phonePortrait")!!
        assertFalse(layout.toString().contains("dimMs"))
        assertEquals("@screen", layout.getJSONArray("elements").getJSONObject(0).getString("relativeTo"))
        pack.manifest.remove("capability")
        pack.manifest.put("script", "ignored")
        assertNull(mscsProgram(pack))
        validateMscs(pack)
        pack.manifest.put("capability", "default")
        assertThrows(IllegalArgumentException::class.java) { validateMscs(pack) }
    }

    @Test fun rejectsInvalidSourceOrPath() {
        val pack = example()
        val spec = pack.manifest.getJSONObject("runtime")
        val path = spec.getString("entry")
        for (bytes in listOf(byteArrayOf(0), byteArrayOf(-1), ByteArray(SCRIPT_LIMIT + 1) { 65 })) {
            assertThrows(IllegalArgumentException::class.java) { mscsProgram(MscsPackage(pack.manifest, mapOf(path to bytes))) }
        }
        for (entry in listOf("scripts/../main.luau", "https://a/main.luau", "scripts/missing.luau")) {
            spec.put("entry", entry)
            assertThrows(IllegalArgumentException::class.java) { mscsProgram(pack) }
        }
    }

    @Test fun standaloneCanvasAndDefaultTier() {
        val pack = example()
        val layout = pack.manifest.getJSONObject("layouts").getJSONObject("phonePortrait")
        layout.put("elements", org.json.JSONArray().put(JSONObject("""{"type":"viewport","id":"screen"}""")))
        validateMscs(pack)
        pack.manifest.remove("runtime")
        assertThrows(IllegalArgumentException::class.java) { validateMscs(pack) }
    }
}
