package com.musicone

import org.json.JSONArray
import org.json.JSONObject

/** 随应用带的播放器接入规范，按标题取一节，长的分页。 */
internal class AiPlayerGuide(text: String) {
    private class Heading(val level: Int, val title: String, val line: Int)
    private val lines = text.replace("\r\n", "\n").split('\n').filterNot { it.startsWith("<a id=") }
    private val headings = buildList {
        var code = false
        lines.forEachIndexed { index, line ->
            if (line.startsWith("```")) code = !code
            else if (!code) Regex("^(#{2,4}) (.+)$").find(line)?.let { add(Heading(it.groupValues[1].length, it.groupValues[2].trim(), index)) }
        }
    }

    fun read(section: String?, cursor: String?): JSONObject {
        if (section.isNullOrBlank()) return JSONObject().put("sections", JSONArray(headings.map { "  ".repeat(it.level - 2) + it.title }))
        val wanted = section.trim()
        val heading = headings.firstOrNull { it.title == wanted } ?: headings.firstOrNull { wanted in it.title }
            ?: throw AiToolInputFailure("unknown_section", "规范里没有这一节，可用：${headings.joinToString("、") { it.title }}")
        val end = headings.firstOrNull { it.line > heading.line && it.level <= heading.level }?.line ?: lines.size
        val text = lines.subList(heading.line, end).joinToString("\n").trim()
        val start = cursor?.toIntOrNull() ?: 0
        if (start !in 0..text.length) throw AiToolInputFailure("invalid_cursor", "游标无效，去掉cursor重新读取")
        // 在行尾断开，表格和示例不会从半行开始。
        val limit = start + PAGE
        val stop = if (limit >= text.length) text.length else text.lastIndexOf('\n', limit).takeIf { it > start } ?: limit
        return JSONObject().put("section", heading.title).put("text", text.substring(start, stop))
            .apply { if (stop < text.length) put("nextCursor", stop.toString()) }
    }

    private companion object { const val PAGE = 6_000 }
}
