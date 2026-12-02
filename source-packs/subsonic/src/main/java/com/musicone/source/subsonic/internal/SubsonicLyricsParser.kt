package com.musicone.source.subsonic.internal

import org.json.JSONObject

internal data class ParsedLyricWord(val startMs: Long, val durationMs: Long, val text: String)
internal data class ParsedLyricLine(val startMs: Long, val text: String, val words: List<ParsedLyricWord> = emptyList(),
    val translation: String? = null)

/** 歌词解析器版本；改变解析结果时递增，宿主据此丢弃旧缓存。 */
internal const val SUBSONIC_LYRIC_PARSER_VERSION = 2

private val LRC_TIME = Regex("""^\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)]""")
// 行内逐字时间：增强型 <mm:ss.xx>，以及 Lyrico 等工具默认写出的方括号 [mm:ss.xx]。
private val INLINE_TIME = Regex("""[<\[](\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)[>\]]""")
private val LRC_OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
// 增强型 LRC 的演唱者前缀（v1: / v2:），只是标记，不是歌词。
private val VOCAL_PREFIX = Regex("""^v\d{1,2}:""")

private const val KIND_MAIN = "main"
private const val KIND_TRANSLATION = "translation"
private const val KIND_PRONUNCIATION = "pronunciation"
private const val AGENT_ROLE_BACKGROUND = "bg"

/**
 * OpenSubsonic getLyricsBySongId 的结构化歌词。
 * songLyrics v2（请求带 enhanced=true）会给出 kind 和逐字 cueLine：main 为正文，
 * translation／pronunciation 按相同时间配到正文行；旧服务器没有 kind 时，另一种语言的同步歌词当翻译。
 * 没有时间轴的结果不伪造同步，但文本本身若是 LRC 会按 LRC 解析。
 */
internal fun parseStructuredLyrics(response: JSONObject): List<ParsedLyricLine>? {
    val entries = response.optJSONObject("lyricsList")?.objects("structuredLyrics").orEmpty()
    val synced = entries.filter { it.optBoolean("synced") }
    val main = synced.firstOrNull { it.lyricKind() == KIND_MAIN }
    if (main != null) {
        val lines = closeLastWords(mergeSameTimeTranslations(structuredLines(main)))
        if (lines.isEmpty()) return null
        val mainLanguage = main.optString("lang")
        val typed = synced.any { it.has("kind") }
        val translation = (if (typed) synced.firstOrNull { it.lyricKind() == KIND_TRANSLATION }
            else synced.drop(1).firstOrNull { it.optString("lang").isNotBlank() && it.optString("lang") != mainLanguage })
            ?.let(::timedTexts).orEmpty()
        val pronunciation = synced.firstOrNull { it.lyricKind() == KIND_PRONUNCIATION }?.let(::timedTexts).orEmpty()
        return lines.map { line ->
            // 顺序与本地 LRC 一致：读音在上、翻译在下。
            val extra = listOfNotNull(line.translation, pronunciation[line.startMs], translation[line.startMs])
                .filter { it.isNotBlank() && it != line.text }.distinct()
            line.copy(translation = extra.takeIf { it.isNotEmpty() }?.joinToString("\n"))
        }
    }
    // 部分服务器把带时间标签的 LRC 原文放在未同步结果里。
    val text = entries.firstOrNull()?.objects("line")?.joinToString("\n") { it.optString("value") }.orEmpty()
    return parseLrc(text)
}

private fun JSONObject.lyricKind(): String = optString("kind").trim().lowercase().ifBlank { KIND_MAIN }

private fun timedTexts(entry: JSONObject): Map<Long, String> =
    structuredLines(entry).groupBy { it.startMs }.mapValues { (_, lines) -> lines.joinToString("\n") { it.text } }

private class RawLine(val startMs: Long, val value: String, val cueLine: JSONObject?)

private fun structuredLines(entry: JSONObject): List<ParsedLyricLine> {
    // OpenSubsonic 约定 offset 为正表示歌词提前出现。
    val offset = entry.optLong("offset", 0L)
    val roles = entry.objects("agents").associate { it.optString("id") to it.optString("role") }
    // cueLine.index 指向 line 数组下标；同一行多位演唱者时服务器已把主唱排在前面，和声层暂不显示。
    val cues = entry.objects("cueLine").filter { roles[it.optString("agentId")] != AGENT_ROLE_BACKGROUND }
        .groupBy { it.optInt("index", -1) }.mapValues { it.value.first() }
    val raw = entry.objects("line").mapIndexedNotNull { index, line ->
        if (!line.has("start")) null else RawLine(line.optLong("start"), line.optString("value"), cues[index])
    }.sortedBy { it.startMs }
    val result = mutableListOf<ParsedLyricLine>()
    var index = 0
    while (index < raw.size) {
        val line = raw[index]
        val next = raw.getOrNull(index + 1)
        val parsed = if (line.cueLine != null) cueWords(line.cueLine)?.let { words ->
            ParsedLyricLine(line.startMs, words.joinToString("") { it.text }, words)
        } else null
        // Lyrico 在行首时间和首字时间不同时写成 [行首][首字]字[..]…，服务器会拆成文字相同的两行；合回一行。
        val split = parsed == null && next != null && next.cueLine == null && next.value == line.value &&
            next.startMs > line.startMs && firstInlineTime(line.value)?.let { it > next.startMs } == true
        val value = parsed ?: if (split) inlineLine(next!!.startMs, line.value).copy(startMs = line.startMs)
            else inlineLine(line.startMs, line.value)
        if (value.text.isNotBlank()) result += value.copy(startMs = (value.startMs - offset).coerceAtLeast(0),
            words = value.words.map { it.copy(startMs = (it.startMs - offset).coerceAtLeast(0)) })
        index += if (split) 2 else 1
    }
    return result
}

/** songLyrics v2 的逐字片段；按字节偏移把字间空格并回前一个字，偏移不可用时直接拼接片段文字。 */
private fun cueWords(cueLine: JSONObject): List<ParsedLyricWord>? {
    val cues = cueLine.objects("cue").filter { it.has("start") }.sortedBy { it.optLong("start") }
    if (cues.isEmpty()) return null
    val lineEnd = if (cueLine.has("end")) cueLine.optLong("end") else null
    val texts = cueTexts(cueLine.optString("value"), cues)
    val words = cues.mapIndexed { index, cue ->
        val start = cue.optLong("start")
        val end = if (cue.has("end")) cue.optLong("end")
            else cues.getOrNull(index + 1)?.optLong("start") ?: lineEnd
        ParsedLyricWord(start, if (end != null && end > start) end - start else -1, texts[index])
    }
    return trimEdges(words).takeIf { it.isNotEmpty() }
}

private fun cueTexts(value: String, cues: List<JSONObject>): List<String> {
    val fallback = cues.map { it.optString("value") }
    val bytes = value.toByteArray(Charsets.UTF_8)
    val starts = cues.map { it.optInt("byteStart", -1) }
    val valid = starts.first() >= 0 && starts.zipWithNext().all { (a, b) -> b > a } && starts.last() < bytes.size &&
        cues.indices.all { index ->
            val end = cues[index].optInt("byteEnd", -1)
            end >= starts[index] && end < bytes.size &&
                String(bytes, starts[index], end - starts[index] + 1, Charsets.UTF_8) == fallback[index]
        }
    if (!valid) return fallback
    return cues.indices.map { index ->
        val from = if (index == 0) 0 else starts[index]
        val until = starts.getOrNull(index + 1) ?: bytes.size
        val piece = String(bytes, from, until - from, Charsets.UTF_8)
        // 首字前没有时间的文字（如 v1: 前缀或空白）不当作歌词。
        if (index == 0) {
            val lead = String(bytes, 0, starts[0], Charsets.UTF_8)
            if (lead.isBlank() || VOCAL_PREFIX.matches(lead.trim())) piece.substring(lead.length) else piece
        } else piece
    }
}

/** 解析 LRC；支持多时间标签、[offset:]、增强格式与方括号逐字时间。没有任何时间标签时返回 null。 */
internal fun parseLrc(text: String): List<ParsedLyricLine>? {
    if (text.isBlank()) return null
    var offset = 0L
    val parsed = mutableListOf<ParsedLyricLine>()
    text.lineSequence().forEach { raw ->
        val line = raw.trim()
        LRC_OFFSET.find(line)?.let { offset = it.groupValues[1].toLongOrNull() ?: 0L; return@forEach }
        var rest = line
        val times = mutableListOf<Long>()
        while (true) {
            val match = LRC_TIME.find(rest) ?: break
            times += lrcTime(match.groupValues[1], match.groupValues[2]) ?: break
            rest = rest.substring(match.value.length)
        }
        if (times.isEmpty()) return@forEach
        // 行内还有方括号时间时，开头的多个时间不是复唱：第一个是行首，最后一个是首字起点。
        if (times.size > 1 && hasSquareInlineTime(rest)) {
            parsed += inlineLine(times.last(), rest).copy(startMs = times.first())
            return@forEach
        }
        val single = inlineLine(times.first(), rest)
        if (single.text.isBlank()) return@forEach
        times.forEach { time -> parsed += ParsedLyricLine(time, single.text, single.words.takeIf { times.size == 1 }.orEmpty()) }
    }
    if (parsed.isEmpty()) return null
    val shifted = parsed.filter { it.text.isNotBlank() }.map { line ->
        line.copy(startMs = (line.startMs - offset).coerceAtLeast(0),
            words = line.words.map { it.copy(startMs = (it.startMs - offset).coerceAtLeast(0)) })
    }.withIndex().sortedWith(compareBy({ it.value.startMs }, { it.index })).map { it.value }
    return closeLastWords(mergeSameTimeTranslations(shifted)).takeIf { it.isNotEmpty() }
}

/**
 * 同一时间的后续行并作上一行的副行（读音、翻译），按出现顺序换行拼接；
 * 这是中文 LRC 和 Lyrico 双语／三语的写法，副行自带的逐字时间不再单独显示。
 */
private fun mergeSameTimeTranslations(lines: List<ParsedLyricLine>): List<ParsedLyricLine> {
    val result = mutableListOf<ParsedLyricLine>()
    for (line in lines) {
        val previous = result.lastOrNull()
        if (previous != null && previous.startMs == line.startMs) {
            if (line.text != previous.text) {
                result[result.lastIndex] = previous.copy(translation = listOfNotNull(previous.translation, line.text).joinToString("\n"))
            }
        } else result += line
    }
    return result
}

/**
 * 去掉行首时间后的正文：拆出行内逐字时间。文字后面的时间标记同时是前一个字的结束，
 * 不跟文字的时间标记只表示停顿；开头不带时间的文字从行首时间开始（方括号逐字的写法）。
 */
private fun inlineLine(lineStart: Long, body: String): ParsedLyricLine {
    val content = body.trim().replaceFirst(VOCAL_PREFIX, "")
    val matches = INLINE_TIME.findAll(content).toList()
    if (matches.isEmpty()) return ParsedLyricLine(lineStart, content.trim())
    val starts = mutableListOf<Long>()
    val ends = mutableListOf<Long>()
    val texts = mutableListOf<StringBuilder>()
    fun add(start: Long, text: String) { starts += start; ends += -1; texts += StringBuilder(text) }
    val lead = content.substring(0, matches.first().range.first)
    if (lead.isNotBlank()) add(lineStart, lead)
    matches.forEachIndexed { index, match ->
        val piece = content.substring(match.range.last + 1, matches.getOrNull(index + 1)?.range?.first ?: content.length)
        val time = lrcTime(match.groupValues[1], match.groupValues[2])
        val last = starts.lastIndex
        if (time == null || last >= 0 && time < starts[last]) {
            // 时间倒退或无法解析时只保留文字，并入前一个字。
            if (last >= 0) texts[last].append(piece) else if (piece.isNotEmpty()) add(lineStart, piece)
            return@forEachIndexed
        }
        if (last >= 0 && ends[last] < 0) ends[last] = time
        if (piece.isNotEmpty()) add(time, piece)
    }
    val words = trimEdges(starts.indices.map { index ->
        ParsedLyricWord(starts[index], if (ends[index] > starts[index]) ends[index] - starts[index] else -1, texts[index].toString())
    })
    return ParsedLyricLine(lineStart, words.joinToString("") { it.text }, words)
}

// 整行文本会去掉首尾空白，逐字文本同步去掉，保证两者拼接一致。
private fun trimEdges(words: List<ParsedLyricWord>): List<ParsedLyricWord> {
    if (words.isEmpty()) return words
    val result = words.toMutableList()
    result[0] = result[0].copy(text = result[0].text.trimStart())
    result[result.lastIndex] = result.last().copy(text = result.last().text.trimEnd())
    return result.filter { it.text.isNotEmpty() }
}

private fun hasSquareInlineTime(body: String): Boolean = INLINE_TIME.findAll(body).any { it.value.startsWith('[') }

private fun firstInlineTime(value: String): Long? = INLINE_TIME.findAll(value).firstOrNull { it.range.first > 0 }
    ?.let { lrcTime(it.groupValues[1], it.groupValues[2]) }

/** 没有结束标签的最后一个字，延续到下一行开始，最长 3 秒。 */
private fun closeLastWords(lines: List<ParsedLyricLine>): List<ParsedLyricLine> = lines.mapIndexed { index, line ->
    if (line.words.none { it.durationMs < 0 }) return@mapIndexed line
    val nextLine = lines.drop(index + 1).firstOrNull { it.startMs > line.startMs }?.startMs
    line.copy(words = line.words.mapIndexed { wordIndex, word ->
        if (word.durationMs >= 0) word
        else {
            val end = line.words.getOrNull(wordIndex + 1)?.startMs ?: nextLine ?: (word.startMs + 3_000)
            word.copy(durationMs = (end - word.startMs).coerceIn(0, 3_000))
        }
    })
}

private fun lrcTime(minutes: String, seconds: String): Long? {
    val minuteValue = minutes.toLongOrNull() ?: return null
    val parts = seconds.split('.', ':')
    val secondValue = parts[0].toLongOrNull() ?: return null
    val fraction = parts.getOrNull(1).orEmpty()
    val fractionMs = when (fraction.length) {
        0 -> 0L
        1 -> fraction.toLong() * 100
        2 -> fraction.toLong() * 10
        else -> fraction.take(3).toLong()
    }
    return minuteValue * 60_000 + secondValue * 1_000 + fractionMs
}
