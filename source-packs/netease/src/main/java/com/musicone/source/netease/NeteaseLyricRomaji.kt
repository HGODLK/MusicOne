package com.musicone.source.netease

private enum class RomajiKind { LATIN, KANA, FREE }
private class RomajiBlock(val first: Int, var last: Int, var kind: RomajiKind, var core: String, var raw: String)

private val ROMAJI_TOKEN = Regex("[A-Za-z]+")
private const val SMALL_KANA = "ゃゅょぁぃぅぇぉゎャュョァィゥェォヮ"
private val KANA_READINGS: Map<Char, Set<String>> = buildMap {
    val kana = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをんがぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽゔゐゑ"
    val roman = ("a i u e o ka ki ku ke ko sa shi su se so ta chi tsu te to na ni nu ne no ha hi fu he ho ma mi mu me mo " +
        "ya yu yo ra ri ru re ro wa wo n ga gi gu ge go za ji zu ze zo da ji zu de do ba bi bu be bo pa pi pu pe po vu i e").split(' ')
    kana.forEachIndexed { index, char -> put(char, setOf(roman[index])) }
    // 助词读音和训令式写法都是音源里实际出现的合法写法。
    mapOf('は' to "wa", 'へ' to "e", 'を' to "o", 'ふ' to "hu", 'し' to "si", 'ち' to "ti", 'つ' to "tu",
        'じ' to "zi", 'ぢ' to "di", 'づ' to "du", 'ん' to "m", 'ゐ' to "wi", 'ゑ' to "we")
        .forEach { (char, alternative) -> put(char, getValue(char) + alternative) }
}
private val SMALL_READINGS = mapOf('ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo", 'ぁ' to "a", 'ぃ' to "i",
    'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o", 'ゎ' to "wa")

private fun Char.isKanaLetter() = this in 'ぁ'..'ゖ' || this in 'ァ'..'ヶ' || this == 'ー'
private fun Char.isHan() = this in '㐀'..'鿿' || this == '々'
private fun Char.toHiragana() = if (this in 'ァ'..'ヶ') this - 0x60 else this

/** 按字符比例判断是否日文歌：标题里夹一点假名的中文歌不生成注音。 */
internal fun lyricRomajiLanguageAllowed(lines: List<String>): Boolean {
    var kana = 0
    var han = 0
    lines.forEach { line -> line.forEach { if (it.isKanaLetter()) kana++ else if (it.isHan()) han++ } }
    return kana > 0 && kana >= (kana + han) * .15f
}

/**
 * 给日语、韩语歌词补注音。网易云的罗马音是整句的，没有单字时间：
 * 日语以假名为锚点分到每个字，韩语直接由韩文生成；其他语言不标。
 */
internal fun List<NeteaseLyricLine>.withNeteaseRomaji(romaji: List<NeteaseLyricLine>): List<NeteaseLyricLine> {
    val texts = map { it.text }
    if (lyricHangulLanguageAllowed(texts)) return map { line ->
        val words = line.rubyWords()
        line.copy(transliteration = lyricHangulTransliteration(words)?.split('\t')?.let { line.encodeRuby(words, it) })
    }
    if (romaji.isEmpty() || !lyricRomajiLanguageAllowed(texts)) return this
    return map { line ->
        // 只有汉字的句子没有假名可以核对，必须是同一时刻的罗马音。
        val tolerance = if (line.text.count(Char::isKanaLetter) >= 2) 1_500L else 100L
        val source = romaji.minByOrNull { kotlin.math.abs(it.timeMs - line.timeMs) }
            ?.takeIf { kotlin.math.abs(it.timeMs - line.timeMs) <= tolerance } ?: return@map line
        val words = line.rubyWords()
        val segments = lyricLineRomaji(words, ROMAJI_TOKEN.findAll(source.text).map { it.value.lowercase() }.toList())
        line.copy(transliteration = segments?.let { line.encodeRuby(words, it) })
    }
}

/** 没有逐字的句子按单字拆开对音，连续的字母、数字和空白各算一段。 */
private fun NeteaseLyricLine.rubyWords(): List<String> = if (words.isNotEmpty()) words.map { it.text }
    else PLAIN_WORD.findAll(text).map { it.value }.toList()

private val PLAIN_WORD = Regex("[A-Za-z]+|[0-9]+|\\s+|[\\s\\S]")

/** 逐字歌词用制表符格式；普通歌词改写成按原文位置标注的 {原文|读音}。 */
private fun NeteaseLyricLine.encodeRuby(parts: List<String>, segments: List<String>): String? {
    if (segments.all(String::isEmpty)) return null
    if (words.isNotEmpty()) return segments.joinToString("\t")
    if (text.any { it == '{' || it == '}' || it == '|' }) return null
    return buildString {
        var index = 0
        while (index < parts.size) {
            var end = index + 1
            while (segments.getOrNull(end) == "+") end++
            val body = parts.subList(index, end).joinToString("")
            if (segments[index].isEmpty()) append(body) else append('{').append(body).append('|').append(segments[index]).append('}')
            index = end
        }
    }
}

/**
 * 把整句罗马音分给每个词：空段无注音，"+" 与前一词合标。
 * 假名读音必须对得上，且只有一种分法才采用；宁可这句不显示注音，也不显示错位的读音。
 */
internal fun lyricLineRomaji(words: List<String>, tokens: List<String>): List<String>? {
    // 词曲署名行不是演唱内容。
    if (words.isEmpty() || tokens.isEmpty() || words.any { ':' in it || '：' in it }) return null
    if (words.none { word -> word.any { it.isKanaLetter() || it.isHan() } }) return null
    val blocks = romajiBlocks(words)
    val counts = HashMap<Long, Int>()
    fun candidates(block: RomajiBlock, from: Int): IntRange = when (block.kind) {
        RomajiKind.KANA -> consumeKana(block.core, tokens, from)?.let { it..it } ?: IntRange.EMPTY
        RomajiKind.FREE -> from + 1..tokens.size
        RomajiKind.LATIN -> {
            // 英文通常原样写在罗马音里，对得上就直接定位。
            val latin = ROMAJI_TOKEN.findAll(block.raw).map { it.value.lowercase() }.toList()
            val end = from + latin.size
            if (latin.isNotEmpty() && end <= tokens.size && tokens.subList(from, end) == latin) end..end else from..tokens.size
        }
    }
    // 分法数量最多数到 2，只用来判断是否唯一。
    fun count(block: Int, from: Int): Int {
        if (block == blocks.size) return if (from == tokens.size) 1 else 0
        val key = block.toLong() * 100_000L + from
        counts[key]?.let { return it }
        var total = 0
        for (end in candidates(blocks[block], from)) {
            total += count(block + 1, end)
            if (total > 1) break
        }
        return total.coerceAtMost(2).also { counts[key] = it }
    }
    if (count(0, 0) != 1) return null
    val segments = MutableList(words.size) { "" }
    var from = 0
    blocks.forEachIndexed { index, block ->
        val end = candidates(block, from).first { count(index + 1, it) == 1 }
        if (block.kind != RomajiKind.LATIN) {
            segments[block.first] = tokens.subList(from, end).joinToString(" ")
            for (word in block.first + 1..block.last) segments[word] = "+"
        }
        from = end
    }
    return segments
}

/** 小假名和长音并入前词，促音并入后词；相邻汉字无法再细分，合标为一组。 */
private fun romajiBlocks(words: List<String>): List<RomajiBlock> {
    val blocks = ArrayList<RomajiBlock>(words.size)
    words.forEachIndexed { index, word ->
        val core = word.filter { it.isLetterOrDigit() || it == 'ー' }
        if (core.isEmpty()) return@forEachIndexed
        val kind = when {
            core.all(Char::isKanaLetter) -> RomajiKind.KANA
            core.any { it.isKanaLetter() || it.isHan() } || core.all(Char::isDigit) -> RomajiKind.FREE
            else -> RomajiKind.LATIN
        }
        val previous = blocks.lastOrNull()
        val joins = when {
            previous == null -> false
            previous.kind == RomajiKind.LATIN || kind == RomajiKind.LATIN -> previous.kind == kind
            previous.kind == RomajiKind.FREE && kind == RomajiKind.FREE -> true
            core[0] in SMALL_KANA || core[0] == 'ー' -> true
            else -> previous.kind == RomajiKind.KANA && previous.core.last().toHiragana() == 'っ'
        }
        if (previous != null && joins) {
            previous.last = index
            previous.core += core
            previous.raw += " $word"
            if (kind == RomajiKind.FREE) previous.kind = RomajiKind.FREE
        } else blocks += RomajiBlock(index, index, kind, core, word)
    }
    return blocks
}

/** 按假名读音消费音节，返回结束位置；读音对不上时返回 null。 */
private fun consumeKana(core: String, tokens: List<String>, from: Int): Int? {
    var cursor = from
    var index = 0
    while (index < core.length) {
        val char = core[index].toHiragana()
        val next = core.getOrNull(index + 1)?.toHiragana()
        when {
            char == 'っ' -> {
                // 促音可能是独立的 t，也可能已并入下一音的 tte。
                val token = tokens.getOrNull(cursor)
                if (token != null && token.length == 1 && token[0] !in "aiueon") cursor++
                index++
            }
            char == 'ー' -> {
                if (tokens.getOrNull(cursor)?.let { it.length == 1 && it[0] in "aiueo" } == true) cursor++
                index++
            }
            else -> {
                val combined = next?.let { SMALL_READINGS[it] }
                val token = tokens.getOrNull(cursor) ?: return null
                val readings = if (combined != null && char in KANA_READINGS) combinedReadings(KANA_READINGS.getValue(char), combined)
                    else KANA_READINGS[char] ?: SMALL_READINGS[char]?.let(::setOf) ?: return null
                val width = if (combined != null && char in KANA_READINGS) 2 else 1
                // 长音常与前一音写在一起，如 フレーズ 的 ree。
                val prolonged = core.getOrNull(index + width) == 'ー' &&
                    readings.any { kanaReadingMatches(token, it + it.last()) }
                if (!prolonged && !readings.any { kanaReadingMatches(token, it) }) return null
                cursor++
                index += if (prolonged) width + 1 else width
                // 拖长的小元音也可能单独成音，如 ねぇ 的 ne e。
                if (width == 2 && !prolonged && combined?.length == 1 && token.endsWith(combined) &&
                    token in KANA_READINGS.getValue(char) && tokens.getOrNull(cursor) == combined) cursor++
            }
        }
    }
    // 单独的促音没有自己的读音，避免产生空注音。
    return cursor.takeIf { it > from }
}

private fun combinedReadings(heads: Set<String>, small: String): Set<String> = heads.flatMap { head ->
    val stem = head.dropLast(1)
    listOf(head + small, stem + small, stem + small.last(), head.take(1) + small)
}.toSet()

/** 促音并入时首辅音重复（tte）或写成 tch。 */
private fun kanaReadingMatches(token: String, reading: String): Boolean =
    token == reading || token.length == reading.length + 1 && token.substring(1) == reading &&
        (token[0] == reading[0] || token[0] == 't' && reading.startsWith("ch"))
