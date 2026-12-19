package com.musicone.playerstyle

import java.io.ByteArrayOutputStream
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsVideoTest {
    private fun pack(ext: String): MscsPackage {
        val path = "assets/loop.$ext"
        val data = File("src/androidTest/assets/mscs-video/loop.$ext").readBytes()
        return MscsPackage(JSONObject("""{
            "format":"musicone-player","schemaVersion":2,"capability":"croissant","id":"movie","name":"短片",
            "layouts":{"phonePortrait":{"background":{"type":"video","asset":"$path"},
            "elements":[{"id":"disc","type":"video","x":0.5,"y":0.5,"widthDp":120,"heightDp":80,
            "asset":"$path","fit":"contain"}]}}}"""), mapOf(path to data))
    }

    @Test fun bothContainersSurviveImportAndRenderParsing() {
        for (ext in listOf("mp4", "webm")) {
            val out = ByteArrayOutputStream()
            MscsArchive.write(pack(ext), out)
            val imported = MscsArchive.read(out.toByteArray().inputStream())
            val layout = parseMscsLayout(mscsLayout(imported, "phonePortrait")!!, emptyMap(), emptySet())
            val bg = layout.background!!
            assertEquals(MscsBackgroundType.VIDEO, bg.type)
            assertEquals("assets/loop.$ext", bg.asset)
            assertNotEquals(mscsBackgroundIdentity(bg, 0), mscsBackgroundIdentity(bg, 90))
            val node = layout.elements.single()
            assertEquals("video", node.type)
            assertEquals(bg.asset, node.extras!!.asset)
            assertEquals(MscsFit.CONTAIN, node.extras.fit)
            assertEquals(1, mscsWarmImages(layout.elements, layout.backgrounds, 400f, 600f, 1f).size)
        }
    }

    @Test fun largeMovieUsesVideoLimitAndRoundTripsIntact() {
        val original = pack("mp4")
        val data = original.assets.values.single()
        val padded = data.copyOf(data.size + 4 * 1024 * 1024)
        java.nio.ByteBuffer.wrap(padded, data.size, padded.size - data.size)
            .putInt(padded.size - data.size).put("free".toByteArray())
        val out = ByteArrayOutputStream()
        MscsArchive.write(MscsPackage(original.manifest, mapOf("assets/loop.mp4" to padded)), out)
        assertArrayEquals(padded, MscsArchive.read(out.toByteArray().inputStream()).assets.values.single())
    }

    @Test fun refusesOldCapabilityMissingAssetsAndInvalidContainers() {
        val pack = pack("mp4")
        val bytes = pack.assets.values.single()
        val scope = MscsExtendedScope(emptyMap(), emptySet(), pack.assets, version = 2, croissant = true)
        for (path in listOf("assets/missing.mp4", "https://example.org/loop.mp4", "@cover", "assets/loop.gif"))
            assertThrows(IllegalArgumentException::class.java) { scope.video(path, "asset") }
        for (invalid in listOf(bytes.copyOf(16), ByteArray(20), pack("webm").assets.values.single()))
            assertThrows(IllegalArgumentException::class.java) {
                validateMscs(MscsPackage(pack.manifest, mapOf("assets/loop.mp4" to invalid)))
            }
        pack.manifest.remove("capability")
        pack.manifest.put("schemaVersion", 1)
        assertThrows(IllegalArgumentException::class.java) { validateMscs(pack) }
        assertEquals(MSCS_MAX_VIDEO_BYTES, mscsAssetByteLimit("assets/LOOP.MP4"))
        assertEquals(MSCS_MAX_ASSET_BYTES, mscsAssetByteLimit("assets/bg.png"))
    }

    @Test fun fitModesRespectWideAndTallFrames() {
        assertEquals(2f to 1f, videoScale(MscsFit.COVER, 2f, 1f))
        assertEquals(1f to 2f, videoScale(MscsFit.COVER, 1f, 2f))
        assertEquals(1f to .5f, videoScale(MscsFit.CONTAIN, 2f, 1f))
        assertEquals(.5f to 1f, videoScale(MscsFit.CONTAIN, 1f, 2f))
        assertEquals(1f to 1f, videoScale(MscsFit.FILL, 2f, 1f))
    }
}
