package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MscsArchiveTest {
    @Test
    fun rawJsonImportReadsInlineTitleLayoutAndKeepsStreamOpen() {
        val raw = validManifest(inlineLayout()).toString().toByteArray(Charsets.UTF_8)
        val input = TrackingInputStream(raw)
        val pack = MscsArchive.read(input)

        assertFalse(input.closed)
        assertEquals("musicone-player", pack.manifest.getString("format"))
        assertEquals(1, pack.manifest.getInt("schemaVersion"))
        assertTrue(pack.assets.isEmpty())
        val elements = pack.manifest.getJSONObject("layouts")
            .getJSONObject("phonePortrait")
            .getJSONArray("elements")
        assertEquals("title", elements.getJSONObject(0).getString("type"))
    }

    @Test
    fun rawJsonAcceptsUtf8BomAndExportsToZipWithoutClosingOutput() {
        val manifest = validManifest(inlineLayout())
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            manifest.toString().toByteArray(Charsets.UTF_8)
        val pack = MscsArchive.read(ByteArrayInputStream(bytes))
        val output = TrackingOutputStream()
        MscsArchive.write(pack, output)

        assertFalse(output.closed)
        val entries = readZipEntries(output.toByteArray())
        assertEquals(listOf("manifest.json"), entries.keys.toList())
        assertEquals(
            pack.manifest.toString(),
            JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8)).toString(),
        )
        val roundTrip = MscsArchive.read(ByteArrayInputStream(output.toByteArray()))
        assertEquals(pack.manifest.toString(), roundTrip.manifest.toString())
        assertTrue(roundTrip.assets.isEmpty())
    }

    @Test
    fun zipImportAndLosslessExportPreserveManifestAndAllAssetBytes() {
        val layoutBytes = layoutFile().toString().toByteArray(Charsets.UTF_8)
        val binary = ByteArray(256) { it.toByte() } + byteArrayOf(0x7F, -1, 0)
        val manifest = validManifest("layouts/phone_portrait.json").apply {
            put(
                "custom",
                JSONObject().put(
                    "nested",
                    JSONArray().put(1).put(true).put(JSONObject.NULL).put("保留"),
                ),
            )
        }
        val assets = linkedMapOf(
            "layouts/phone_portrait.json" to layoutBytes,
            "assets/raw.bin" to binary,
            "previews/cover.bin" to byteArrayOf(9, 8, 7),
            "preview.png" to byteArrayOf(1, 2, 3),
            "bg/cover.bin" to byteArrayOf(4, 5),
        )
        val zip = buildZip(manifest.toString(), assets)
        val pack = MscsArchive.read(ByteArrayInputStream(zip))

        assertEquals(
            "layouts/phone_portrait.json",
            pack.manifest.getJSONObject("layouts").getString("phonePortrait"),
        )
        assertEquals(assets.keys.toList(), pack.assets.keys.toList())
        for ((path, expected) in assets) assertArrayEquals(expected, pack.assets.getValue(path))
        assertEquals(
            "保留",
            pack.manifest.getJSONObject("custom").getJSONArray("nested").getString(3),
        )

        val output = ByteArrayOutputStream()
        MscsArchive.write(pack, output)
        val exported = output.toByteArray()
        val entries = readZipEntries(exported)
        assertEquals(listOf("manifest.json") + assets.keys, entries.keys.toList())
        assertEquals(
            pack.manifest.toString(),
            JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8)).toString(),
        )
        for ((path, expected) in pack.assets) assertArrayEquals(expected, entries.getValue(path))

        val roundTrip = MscsArchive.read(ByteArrayInputStream(exported))
        assertEquals(pack.manifest.toString(), roundTrip.manifest.toString())
        assertEquals(pack.assets.keys.toList(), roundTrip.assets.keys.toList())
        for ((path, expected) in pack.assets) {
            assertArrayEquals(expected, roundTrip.assets.getValue(path))
        }
    }

    @Test
    fun zipDirectoryEntriesAreIgnoredButStillValidated() {
        val manifest = validManifest(inlineLayout()).toString().toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("layouts/"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("bg/"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest)
            zip.closeEntry()
        }
        val pack = MscsArchive.read(ByteArrayInputStream(output.toByteArray()))
        assertTrue(pack.assets.isEmpty())
        assertEquals("musicone-player", pack.manifest.getString("format"))

        val bad = ByteArrayOutputStream()
        ZipOutputStream(bad).use { zip ->
            zip.putNextEntry(ZipEntry("../bad/"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest)
            zip.closeEntry()
        }
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(bad.toByteArray()))
        }
    }

    @Test
    fun writeRejectsUnsafeAndOverlongAssetPaths() {
        val manifest = validManifest(inlineLayout())
        val invalidPaths = listOf(
            "../secret.bin",
            "assets/../secret.bin",
            "/assets/a.bin",
            "assets\\a.bin",
            "assets//a.bin",
            "manifest.json",
            "assets/a b.bin",
            "assets/中文.bin",
            "assets/${"a".repeat(MSCS_MAX_PATH_LENGTH)}.bin",
        )
        for (path in invalidPaths) {
            assertThrows(IllegalArgumentException::class.java) {
                MscsArchive.write(
                    MscsPackage(manifest, mapOf(path to byteArrayOf(1))),
                    ByteArrayOutputStream(),
                )
            }
        }
    }

    @Test
    fun readZipRejectsTraversalPathAndCaseOnlyDuplicateEntries() {
        val manifest = validManifest(inlineLayout()).toString().toByteArray(Charsets.UTF_8)
        val traversal = buildZip(
            manifest.toString(),
            linkedMapOf("../evil.bin" to byteArrayOf(1)),
        )
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(traversal))
        }

        val duplicate = buildRawZip(
            "manifest.json" to manifest,
            "assets/a.bin" to byteArrayOf(1),
            "assets/A.bin" to byteArrayOf(2),
        )
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(duplicate))
        }

        val sameName = buildRawZip(
            "manifest.json" to manifest,
            "assets/a.bin" to byteArrayOf(1),
            "assets/a.bin" to byteArrayOf(2),
        )
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(sameName))
        }
    }

    @Test
    fun writeEnforcesAssetCountSingleSizeAndTotalSizeLimits() {
        val manifest = validManifest(inlineLayout())
        val tooMany = LinkedHashMap<String, ByteArray>()
        repeat(MSCS_MAX_ASSET_COUNT + 1) { index ->
            tooMany["assets/item_$index.bin"] = byteArrayOf()
        }
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.write(MscsPackage(manifest, tooMany), ByteArrayOutputStream())
        }

        val shared = ByteArray(MSCS_MAX_ASSET_BYTES.toInt())
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.write(
                MscsPackage(
                    manifest,
                    mapOf("assets/huge.bin" to ByteArray(MSCS_MAX_ASSET_BYTES.toInt() + 1)),
                ),
                ByteArrayOutputStream(),
            )
        }

        val tooHeavy = LinkedHashMap<String, ByteArray>()
        val copies = (MSCS_MAX_TOTAL_BYTES / MSCS_MAX_ASSET_BYTES).toInt() + 1
        repeat(copies) { index -> tooHeavy["assets/heavy_$index.bin"] = shared }
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.write(MscsPackage(manifest, tooHeavy), ByteArrayOutputStream())
        }
    }

    @Test
    fun readRejectsCorruptTruncatedAndManifestlessZip() {
        val manifest = validManifest(inlineLayout()).toString().toByteArray(Charsets.UTF_8)
        val asset = byteArrayOf(11, 22, 33, 44)
        val healthy = buildRawZip(
            "manifest.json" to manifest,
            "assets/a.bin" to asset,
        )
        assertArrayEquals(
            asset,
            MscsArchive.read(ByteArrayInputStream(healthy)).assets.getValue("assets/a.bin"),
        )

        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(healthy.copyOf(healthy.size - 1)))
        }

        val dataOffset = healthy.indexOfSlice(asset)
        assertTrue(dataOffset >= 0)
        val corrupted = healthy.copyOf()
        corrupted[dataOffset] = (corrupted[dataOffset].toInt() xor 0x01).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(corrupted))
        }

        val missingManifest = buildRawZip("assets/a.bin" to asset)
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(missingManifest))
        }

        val brokenManifest = buildRawZip(
            "manifest.json" to "{not-json".toByteArray(Charsets.UTF_8),
        )
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(brokenManifest))
        }
    }

    @Test
    fun readInvokesSchemaValidationAfterParsing() {
        val future = validManifest(inlineLayout()).put("schemaVersion", MSCS_SCHEMA_VERSION + 1)
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(future.toString().toByteArray(Charsets.UTF_8)))
        }
    }

    @Test
    fun rawJsonRejectsMalformedTrailingAndOversizedInput() {
        val valid = validManifest(inlineLayout()).toString()
        val invalid = listOf(
            byteArrayOf(),
            "{not-json".toByteArray(Charsets.UTF_8),
            "$valid trailing".toByteArray(Charsets.UTF_8),
            "[1,2,3]".toByteArray(Charsets.UTF_8),
            """{"format":"musicone-player","format":"other","id":"a","name":"b","layouts":{}}"""
                .toByteArray(Charsets.UTF_8),
            """{"format":"musicone-player","schemaVersion":1,"id":"a","name":"b","layouts":{"phonePortrait":{"elements":[],}}}"""
                .toByteArray(Charsets.UTF_8),
            byteArrayOf('{'.code.toByte(), 0xFF.toByte(), '}'.code.toByte()),
        )
        for (bytes in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                MscsArchive.read(ByteArrayInputStream(bytes))
            }
        }
        val oversized = ByteArray(MSCS_MAX_MANIFEST_BYTES.toInt() + 1) { ' '.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            MscsArchive.read(ByteArrayInputStream(oversized))
        }
    }

    private fun validManifest(phonePortrait: Any): JSONObject = JSONObject()
        .put("format", "musicone-player")
        .put("schemaVersion", 1)
        .put("id", "test_style-01")
        .put("name", "测试样式")
        .put("author", "测试作者")
        .put("version", "1.0.0")
        .put("description", "归档单元测试样本")
        .put("preview", "preview.png")
        .put("layouts", JSONObject().put("phonePortrait", phonePortrait))

    private fun inlineLayout(): JSONObject = JSONObject()
        .put("background", JSONObject().put("type", "solid").put("color", "#101010"))
        .put("elements", JSONArray().put(titleElement()))

    private fun layoutFile(): JSONObject = JSONObject()
        .put("background", JSONObject().put("type", "solid").put("color", "#101010"))
        .put("elements", JSONArray().put(titleElement()))

    private fun titleElement(): JSONObject = JSONObject()
        .put("id", "song_title")
        .put("type", "title")
        .put("anchor", "center")

    private fun buildZip(manifest: String, assets: Map<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((path, data) in assets) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun readZipEntries(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) result[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        return result
    }

    /** 手工拼装最小 STORED ZIP，用于构造重复条目与精确篡改 CRC 的损坏样本。 */
    private fun buildRawZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        for ((name, data) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(data) }.value
            val localOffset = output.size()
            output.writeLe32(0x04034b50L)
            output.writeLe16(20)
            output.writeLe16(0x0800)
            output.writeLe16(0)
            output.writeLe16(0)
            output.writeLe16(0)
            output.writeLe32(crc)
            output.writeLe32(data.size.toLong())
            output.writeLe32(data.size.toLong())
            output.writeLe16(nameBytes.size)
            output.writeLe16(0)
            output.write(nameBytes)
            output.write(data)

            central.writeLe32(0x02014b50L)
            central.writeLe16(20)
            central.writeLe16(20)
            central.writeLe16(0x0800)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe32(crc)
            central.writeLe32(data.size.toLong())
            central.writeLe32(data.size.toLong())
            central.writeLe16(nameBytes.size)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe32(0)
            central.writeLe32(localOffset.toLong())
            central.write(nameBytes)
        }
        val centralOffset = output.size()
        val centralBytes = central.toByteArray()
        output.write(centralBytes)
        output.writeLe32(0x06054b50L)
        output.writeLe16(0)
        output.writeLe16(0)
        output.writeLe16(entries.size)
        output.writeLe16(entries.size)
        output.writeLe32(centralBytes.size.toLong())
        output.writeLe32(centralOffset.toLong())
        output.writeLe16(0)
        return output.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLe16(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLe32(value: Long) {
        repeat(4) { index -> write(((value ushr (index * 8)) and 0xFFL).toInt()) }
    }

    private fun ByteArray.indexOfSlice(target: ByteArray): Int {
        if (target.isEmpty() || target.size > size) return -1
        outer@ for (index in 0..size - target.size) {
            for (offset in target.indices) {
                if (this[index + offset] != target[offset]) continue@outer
            }
            return index
        }
        return -1
    }

    private class TrackingInputStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class TrackingOutputStream : ByteArrayOutputStream() {
        var closed = false
        override fun close() {
            closed = true
        }
    }
}