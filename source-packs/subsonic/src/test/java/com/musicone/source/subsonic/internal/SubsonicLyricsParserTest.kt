package com.musicone.source.subsonic.internal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubsonicLyricsParserTest {
    @Test fun parsesPlainLrcWithOffsetAndRepeatedTimestamps() {
        val lines = parseLrc("""
            [ti:Song]
            [offset:+500]
            [00:12.50][01:02.00]Chorus
            [00:05.3]Intro
            plain text without time
        """.trimIndent())!!
        assertEquals(listOf(4_800L, 12_000L, 61_500L), lines.map { it.startMs })
        assertEquals(listOf("Intro", "Chorus", "Chorus"), lines.map { it.text })
    }

    @Test fun mergesSameTimestampLinesAsTranslation() {
        val lines = parseLrc("[00:01.00]こんにちは\n[00:01.00]你好\n[00:03.00]Next")!!
        assertEquals(2, lines.size)
        assertEquals("こんにちは", lines[0].text)
        assertEquals("你好", lines[0].translation)
        assertNull(lines[1].translation)
    }

    @Test fun parsesEnhancedWordTimings() {
        val line = parseLrc("[00:10.00]<00:10.00>Hel<00:10.40>lo <00:10.80>world<00:11.50>\n[00:13.00]End")!!.first()
        assertEquals("Hello world", line.text)
        assertEquals(listOf("Hel", "lo ", "world"), line.words.map { it.text })
        assertEquals(listOf(10_000L, 10_400L, 10_800L), line.words.map { it.startMs })
        assertEquals(listOf(400L, 400L, 700L), line.words.map { it.durationMs })
        assertEquals(line.text, line.words.joinToString("") { it.text })
    }

    @Test fun closesOpenLastWordAtNextLine() {
        val line = parseLrc("[00:01.00]<00:01.00>A<00:01.50>B\n[00:02.20]C")!!.first()
        assertEquals(listOf(500L, 700L), line.words.map { it.durationMs })
    }

    @Test fun returnsNullWithoutTimestamps() {
        assertNull(parseLrc("just words\nno timing"))
        assertNull(parseLrc(""))
    }

    @Test fun readsStructuredLyricsWithOffsetAndSecondLanguage() {
        val response = JSONObject("""{"lyricsList":{"structuredLyrics":[
            {"lang":"jpn","synced":true,"offset":100,"line":[{"start":1100,"value":"一行目"},{"start":3100,"value":"二行目"},{"start":4000,"value":"  "}]},
            {"lang":"chi","synced":true,"offset":100,"line":[{"start":1100,"value":"第一行"}]}
        ]}}""")
        val lines = parseStructuredLyrics(response)!!
        assertEquals(listOf(1_000L, 3_000L), lines.map { it.startMs })
        assertEquals("第一行", lines[0].translation)
        assertNull(lines[1].translation)
    }

    @Test fun unsyncedStructuredLyricsOnlyUsedWhenTheyContainLrc() {
        val plain = JSONObject("""{"lyricsList":{"structuredLyrics":[{"synced":false,"line":[{"value":"no time"}]}]}}""")
        assertNull(parseStructuredLyrics(plain))
        val lrc = JSONObject("""{"lyricsList":{"structuredLyrics":[{"synced":false,"line":[{"value":"[00:02.00]Timed"}]}]}}""")
        assertEquals(2_000L, parseStructuredLyrics(lrc)!!.single().startMs)
        assertNull(parseStructuredLyrics(JSONObject("""{"lyricsList":{}}""")))
    }

    @Test fun parsesSquareBracketWordTimingsWrittenByLyrico() {
        val line = parseLrc("[00:01.000]你[00:01.500]好[00:02.000]")!!.single()
        assertEquals("你好", line.text)
        assertEquals(listOf(1_000L, 1_500L), line.words.map { it.startMs })
        assertEquals(listOf(500L, 500L), line.words.map { it.durationMs })
    }

    @Test fun leadingLineAndFirstWordTimesStayOneLine() {
        val lines = parseLrc("[00:01.000][00:01.200]你[00:01.500]好[00:02.000]\n[00:03.000]下一句")!!
        assertEquals(listOf(1_000L, 3_000L), lines.map { it.startMs })
        assertEquals(listOf(1_200L, 1_500L), lines[0].words.map { it.startMs })
        assertEquals(listOf(300L, 500L), lines[0].words.map { it.durationMs })
    }

    @Test fun sameTimeRomanizationAndTranslationBecomeSecondaryLines() {
        val line = parseLrc("[00:01.000]你[00:01.500]好[00:02.000]\n[00:01.000]ni [00:01.500]hao[00:02.000]\n[00:01.000]hello")!!.single()
        assertEquals("你好", line.text)
        assertEquals("ni hao\nhello", line.translation)
        assertEquals(2, line.words.size)
    }

    @Test fun vocalPrefixIsNotLyricText() {
        val line = parseLrc("[00:01.000]v1:<00:01.000>你<00:01.500>好<00:02.000>")!!.single()
        assertEquals("你好", line.text)
        assertEquals(listOf("你", "好"), line.words.map { it.text })
        assertEquals("你好", parseStructuredLyrics(JSONObject("""{"lyricsList":{"structuredLyrics":[
            {"synced":true,"line":[{"start":1000,"value":"v2:你好"}]}]}}"""))!!.single().text)
    }

    @Test fun readsSongLyricsV2CuesKindsAndSkipsBackgroundVocals() {
        val response = JSONObject("""{"lyricsList":{"structuredLyrics":[
            {"kind":"main","lang":"eng","synced":true,
             "agents":[{"id":"main","role":"main"},{"id":"main-bg","role":"bg"}],
             "line":[{"start":1000,"value":"Hello world (ooh)"},{"start":3000,"value":"Plain"}],
             "cueLine":[
               {"index":0,"start":1000,"end":2600,"value":"(ooh)","agentId":"main-bg","cue":[{"start":2000,"value":"(ooh)","byteStart":0,"byteEnd":4}]},
               {"index":0,"start":1000,"end":2600,"value":"Hello world","agentId":"main","cue":[
                 {"start":1000,"value":"Hello ","byteStart":0,"byteEnd":5},
                 {"start":1500,"end":2000,"value":"world","byteStart":6,"byteEnd":10}]}]},
            {"kind":"translation","lang":"chi","synced":true,"line":[{"start":1000,"value":"你好世界"}]},
            {"kind":"pronunciation","lang":"eng","synced":true,"line":[{"start":1000,"value":"heh-loh"}]}
        ]}}""")
        val lines = parseStructuredLyrics(response)!!
        assertEquals(listOf("Hello world", "Plain"), lines.map { it.text })
        assertEquals(listOf("Hello ", "world"), lines[0].words.map { it.text })
        assertEquals(listOf(1_000L, 1_500L), lines[0].words.map { it.startMs })
        assertEquals(listOf(500L, 500L), lines[0].words.map { it.durationMs })
        assertEquals("heh-loh\n你好世界", lines[0].translation)
        assertTrue(lines[1].words.isEmpty())
    }

    @Test fun serverSplitSquareBracketLineIsMergedBack() {
        // Navidrome 不认方括号逐字，把 [行首][首字]字[..] 拆成两行同样文字、正文里留着时间标签。
        val response = JSONObject("""{"lyricsList":{"structuredLyrics":[{"synced":true,"line":[
            {"start":1000,"value":"你[00:01.500]好[00:02.000]"},{"start":1200,"value":"你[00:01.500]好[00:02.000]"},
            {"start":3000,"value":"再[00:03.400]见[00:03.800]"}]}]}}""")
        val lines = parseStructuredLyrics(response)!!
        assertEquals(listOf(1_000L, 3_000L), lines.map { it.startMs })
        assertEquals(listOf("你好", "再见"), lines.map { it.text })
        assertEquals(listOf(1_200L, 1_500L), lines[0].words.map { it.startMs })
        assertEquals(listOf(3_000L, 3_400L), lines[1].words.map { it.startMs })
    }

    @Test fun invalidCueOffsetsFallBackToCueValues() {
        val response = JSONObject("""{"lyricsList":{"structuredLyrics":[{"kind":"main","synced":true,
            "line":[{"start":0,"value":"ab"}],
            "cueLine":[{"index":0,"value":"ab","cue":[{"start":0,"value":"a","byteStart":5,"byteEnd":9},{"start":300,"value":"b"}]}]}]}}""")
        val line = parseStructuredLyrics(response)!!.single()
        assertEquals("ab", line.text)
        assertEquals(listOf(300L, 3_000L), line.words.map { it.durationMs })
    }
}
