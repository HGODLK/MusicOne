package com.musicone.playerstyle

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsScriptTest {
    private fun example() = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "测试播放器/播放器/GPT 6.3 Astra Classic iPod.mscs") }.first { it.isFile }.inputStream().use(MscsArchive::read)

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
