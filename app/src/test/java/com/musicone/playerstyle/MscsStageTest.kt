package com.musicone.playerstyle

import com.musicone.*
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsStageTest {
    @Test fun archiveValidatesAllLayouts() {
        val file = listOf(File("../测试播放器/播放器/GPT 6.3 Astra（疑似AM）.mscs"), File("测试播放器/播放器/GPT 6.3 Astra（疑似AM）.mscs")).first { it.isFile }
        val pack = file.inputStream().use(MscsArchive::read)
        validateMscs(pack)
    }

    @Test fun noInventedInstrumentalBreaks() {
        val a = TimedLyric(5100, "第一句", words = listOf(LyricWord(5100, 6400, "第一句")))
        val b = TimedLyric(13000, "第二句")
        val source = listOf(TimedLyric(0, "作曲：甲"), TimedLyric(5000, "甲："), a, TimedLyric(12900, "乙："), b, TimedLyric(24000, "合："), TimedLyric(24500, "尾声"))
        val style = StageStyle(roles = true, hideCredits = true, gapMs = 4800)
        val staged = stageLyrics(source, style)
        assertTrue(staged.at(0)!!.intro)
        assertSame(a, staged[1])
        assertEquals("甲", staged.at(6399)!!.voice.name)
        assertTrue(staged.at(6400)!!.gap)
        assertEquals("乙", staged.at(13000)!!.voice.name)
        assertFalse(staged.at(23000)!!.gap)
        assertTrue(staged.at(24500)!!.voice.chorus)
        assertEquals(2, staged.at(24500)!!.voice.count)
        assertEquals(source, stageLyrics(source, StageStyle()))
    }

    @Test fun seekingRecomputesFocusWithoutHistory() {
        val cue = StageCue(1000, 2000)
        val style = StageStyle(enter = 200, leave = 400)
        assertEquals(.5f, cue.focus(2200, style), .001f)
        assertEquals(.5f, cue.focus(900, style), .001f)
        assertEquals(1f, cue.focus(1500, style), .001f)
        assertEquals(0f, cue.focus(2400, style), .001f)
    }

    @Test fun rejectsLegacyAndExcessiveLayers() {
        fun check(version: Int, count: Int) {
            val layers = List(count) { """{"radius":4}""" }.joinToString()
            val root = JSONObject("""{"format":"musicone-player","schemaVersion":$version,"id":"stage","name":"stage","version":"1","layouts":{"phonePortrait":{"elements":[{"id":"v","type":"lyrics","x":0.5,"y":0.5,"widthDp":200,"heightDp":100,"textGlow":[$layers]}]}}}""")
            if (version == 2) root.put("capability", "croissant")
            validateMscs(MscsPackage(root, emptyMap()))
        }
        check(2, 3)
        assertThrows(IllegalArgumentException::class.java) { check(1, 1) }
        assertThrows(IllegalArgumentException::class.java) { check(2, 4) }
    }
}
