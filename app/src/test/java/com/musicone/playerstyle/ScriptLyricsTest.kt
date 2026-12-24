package com.musicone.playerstyle

import com.musicone.playerpage.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ScriptLyricsTest {
    private val now = PlayerPageTimeline("one", 900, 8000, 3, true)
    private val lines = listOf(
        PlayerLyricLine(1000, "第一句", "译文", listOf(PlayerLyricWord(1000, 1100, "第")), "di"),
        PlayerLyricLine(2000, "第二句"), PlayerLyricLine(2000, "同刻末句"))
    private val lyrics = PlayerLyrics("one", PlayerLyricsState.READY, lines, 100, -40)

    @Test fun actualPositionAndDragUseIndependentOneBasedIndices() {
        val frame = ScriptLyricFrame(now, lyrics, 1900L)
        assertEquals(listOf("READY", 100L, -40L, 1, 1900L, 3), frame.fields(true))
        assertEquals(63, 39 + frame.fields(false).size)
        assertEquals(frame.fields(true), frame.fields(false).drop(18))
        assertEquals(0, ScriptLyricFrame(now, lyrics, 0).seekIndex)
        assertEquals(8000L, ScriptLyricFrame(now, lyrics, 9999).seek)
        val released = ScriptLyricFrame(now, lyrics, null)
        assertNull(released.seekIndex)
        assertNull(released.seek)
        assertTrue(released.changedFrom(frame))
        assertFalse(ScriptLyricFrame(now.copy(positionMs = 1500), lyrics, null).changedFrom(released))
        assertTrue(ScriptLyricFrame(now.copy(positionMs = 2000), lyrics, null).changedFrom(released))
    }

    @Test fun noStaleLinesWhenSwitchingOrLoading() {
        val drag = ScriptDrag(Any(), "one", 3, 1400)
        assertEquals(1400L, drag.target(now))
        assertNull(drag.target(now.copy(generation = 4)))
        assertNull(drag.target(now.copy(trackId = "two")))
        for (data in listOf(null, lyrics.copy(trackId = "two"), lyrics.copy(state = PlayerLyricsState.LOADING))) {
            val frame = ScriptLyricFrame(now, data, 1000)
            assertTrue(frame.lines.isEmpty())
            assertEquals(0, frame.currentIndex)
            assertEquals(0, frame.seekIndex)
        }
    }

    @Test fun packetsPreserveWordsAndSpecialCharactersAndOnlySendChanges() = runBlocking {
        val transfer = ScriptLyricTransfer()
        val packets = mutableListOf<String>()
        val long = lines + PlayerLyricLine(5000, "a\tb\n%09\u0000" + "🌙".repeat(6000))
        transfer.sync(long) { packets += it }
        assertTrue(packets.size > 1)
        assertTrue(packets.all { it.startsWith("\u0000") && '\n' !in it && it.encodeToByteArray().size < 96 * 1024 })
        val body = packets.joinToString("") { it.drop(2) }
        assertTrue(body.contains("L\t1000\t第一句\t译文\tdi\tW\t1000\t1100\t第\t"))
        assertTrue(body.contains("a%09b%0A%2509%00" + "🌙".repeat(6000)))
        transfer.sync(long) { fail("拖动不应重发整首歌词") }
        transfer.sync(emptyList()) { assertEquals("\u0000.R\tF\t", it) }
    }

    @Test fun trackSwitchDuringTransferPublishesOnlyLatestFrame() = runBlocking {
        val transfer = ScriptLyricTransfer()
        var frame = ScriptLyricFrame(now, lyrics, null)
        var count = 0
        val result = transfer.prepare({ frame }, { true }) {
            count++
            frame = ScriptLyricFrame(now.copy(trackId = "two"), lyrics, null)
        }
        assertEquals(2, count)
        assertTrue(requireNotNull(result).lines.isEmpty())
        assertNull(transfer.prepare({ ScriptLyricFrame(now, lyrics, null) }, { false }) {})
    }

    @Test fun optionalNamedApiDoesNotChangeLegacyPrograms() {
        val source = "return function(e) end".encodeToByteArray()
        val runtime = JSONObject().put("entry", "scripts/main.luau").put("language", "luau").put("apiVersion", 1)
        val pack = MscsPackage(JSONObject().put("schemaVersion", 2).put("capability", "croissant")
            .put("runtime", runtime), mapOf("scripts/main.luau" to source))
        assertArrayEquals(source, mscsProgram(pack))
        runtime.put("lyrics", true)
        assertTrue(runCatching { mscsProgram(pack) }.isFailure)
        runtime.put("apiVersion", 2)
        val wrapped = requireNotNull(mscsProgram(pack))
        assertTrue(wrapped.decodeToString().contains("seekPositionMs"))
        assertTrue(scriptWithSettings(wrapped).size - source.size <= 4096)
        runtime.put("lyrics", false)
        assertFalse(mscsProgram(pack)!!.decodeToString().contains("seekPositionMs"))
    }
}
