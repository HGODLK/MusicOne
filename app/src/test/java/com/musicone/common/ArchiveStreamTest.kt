package com.musicone

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ArchiveStreamTest {
    private fun archive(vararg names: String) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    @Test fun previewStopsBeforeAssetsAndMergeReadsEachEntryOnce() = runBlocking {
        val names = listOf("manifest.json", "library.json", "listening/sessions.jsonl", "players/demo.mscs", "audio/1.audio")
        val bytes = archive(*names.toTypedArray())
        val seen = mutableListOf<String>()
        readArchiveEntries(bytes.inputStream()) { name, input ->
            seen += input.bufferedReader().readText()
            name != "library.json"
        }
        assertEquals(names.take(2), seen)
        seen.clear()
        readArchiveEntries(bytes.inputStream()) { _, input -> seen += input.readBytes().decodeToString(); true }
        assertEquals(names, seen)
    }

    @Test fun traversalNeverReachesDestination() = runBlocking {
        for (name in listOf("../audio", "lyrics/../x", "/audio", "players//x", "audio\\x")) {
            val failure = runCatching { readArchiveEntries(archive(name).inputStream()) { _, _ -> error("不应写入") } }
            assertTrue(failure.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
