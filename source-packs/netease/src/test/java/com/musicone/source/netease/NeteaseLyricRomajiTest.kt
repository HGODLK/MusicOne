package com.musicone.source.netease

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseLyricRomajiTest {
    private fun response(vararg values: Pair<String, String>) = JSONObject().also { root ->
        values.forEach { (key, text) -> root.put(key, JSONObject().put("lyric", text)) }
    }
    private fun chars(text: String) = text.map(Char::toString)

    @Test fun verbatimLineUsesTabFormatAndPrefersMatchingRomaji() {
        val line = parseNeteaseLyrics(response(
            "yrc" to "[1000,900](1000,200,0)困(1200,200,0)っ(1400,200,0)ち(1600,300,0)ま",
            "yromalrc" to "[00:01.000]ko ma tchi ma ",
            "romalrc" to "[00:01.500]chi ga u")).single()
        assertEquals("ko ma\ttchi\t+\tma", line.transliteration)
        assertEquals(5, line.parserVersion)
    }

    @Test fun plainLineUsesPositionMarksAndStaysUnconfirmed() {
        val lines = parseNeteaseLyrics(response(
            "lrc" to "[00:01.00]作词 : 某人\n[00:02.00]心の中\n[00:04.00]Hey 君は",
            "romalrc" to "[00:02.00]ko ko ro no na ka\n[00:04.00]Hey ki mi wa"))
        assertNull(lines[0].transliteration)
        assertEquals("{心|ko ko ro}{の|no}{中|na ka}", lines[1].transliteration)
        assertEquals("Hey {君|ki mi}{は|wa}", lines[2].transliteration)
        assertEquals(0, lines[1].parserVersion)
    }

    @Test fun wrongOrAmbiguousReadingsAreHidden() {
        assertNull(lyricLineRomaji(chars("心の中"), "ko ko ro ga na ka".split(' ')))
        // 中间的 の 可以落在两处，无法确定哪个音属于汉字。
        assertNull(lyricLineRomaji(chars("野の野"), "no no no no".split(' ')))
        assertEquals(listOf("so ra", "+", "wo"), lyricLineRomaji(chars("青空を"), "so ra wo".split(' ')))
    }

    @Test fun prolongedSoundsAreRecognized() {
        assertEquals(listOf("fu", "ree", "+", "zu"), lyricLineRomaji(chars("フレーズ"), "fu ree zu".split(' ')))
        assertEquals(listOf("ne e", "+"), lyricLineRomaji(chars("ねぇ"), "ne e".split(' ')))
    }

    @Test fun hanOnlyLineNeedsTheSameTimestamp() {
        val lines = listOf(NeteaseLyricLine(1_000, "あの日の歌"), NeteaseLyricLine(9_000, "群青"))
        val marked = lines.withNeteaseRomaji(listOf(NeteaseLyricLine(1_400, "a no hi no u ta"), NeteaseLyricLine(9_800, "yo ru")))
        assertEquals("{あ|a}{の|no}{日|hi}{の|no}{歌|u ta}", marked[0].transliteration)
        assertNull(marked[1].transliteration)
    }

    @Test fun koreanIsReadFromHangulAndChineseIsLeftAlone() {
        assertEquals("{거|geo}{기|gi} Earth",
            listOf(NeteaseLyricLine(0, "거기 Earth")).withNeteaseRomaji(emptyList()).single().transliteration)
        assertNull(listOf(NeteaseLyricLine(0, "海阔天空")).withNeteaseRomaji(
            listOf(NeteaseLyricLine(0, "hoi fut tin hung"))).single().transliteration)
    }
}
