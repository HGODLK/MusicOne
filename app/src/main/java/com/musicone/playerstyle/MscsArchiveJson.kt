package com.musicone.playerstyle

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

private const val MAX_JSON_DEPTH = 64

/** 以严格 UTF-8 解码数据；遇到截断或非法字节时直接判定样式包损坏。 */
internal fun decodeMscsUtf8(bytes: ByteArray, offset: Int, length: Int, label: String): String {
    require(offset >= 0 && length >= 0 && offset <= bytes.size - length) { "$label 数据范围无效" }
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    } catch (error: CharacterCodingException) {
        throw IllegalArgumentException("$label 不是有效的 UTF-8 文本", error)
    }
}

/** 解析 manifest JSON；先做严格语法检查，避免 org.json 的宽松模式放过损坏内容。 */
internal fun parseMscsJsonObject(bytes: ByteArray): JSONObject {
    val start = if (
        bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte()
    ) {
        3
    } else {
        0
    }
    val text = decodeMscsUtf8(bytes, start, bytes.size - start, MSCS_MANIFEST_NAME)
    validateStrictJsonObject(text)
    return try {
        JSONObject(text)
    } catch (error: Exception) {
        throw IllegalArgumentException("manifest.json 不是有效的 JSON 对象", error)
    }
}

/** 严格校验顶层 JSON 对象：拒绝注释、单引号、尾随内容、重复字段与非法数字。 */
internal fun validateStrictJsonObject(text: String): Unit = StrictJsonValidator(text).validate()

private class StrictJsonValidator(private val text: String) {
    private var index = 0

    fun validate() {
        skipWhitespace()
        if (peek() != '{') fail("顶层必须是 JSON 对象")
        parseObject(0)
        skipWhitespace()
        if (index != text.length) fail("结尾包含多余内容")
    }

    private fun parseValue(depth: Int) {
        if (depth > MAX_JSON_DEPTH) fail("嵌套层级超过 $MAX_JSON_DEPTH 上限")
        skipWhitespace()
        when (peek()) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> parseString()
            't' -> expectLiteral("true")
            'f' -> expectLiteral("false")
            'n' -> expectLiteral("null")
            '-' -> parseNumber()
            in '0'..'9' -> parseNumber()
            else -> fail("出现意外的 JSON 值")
        }
    }

    private fun parseObject(depth: Int) {
        index++
        skipWhitespace()
        if (peek() == '}') {
            index++
            return
        }
        val keys = HashSet<String>()
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("对象字段名必须使用双引号")
            val key = parseString()
            if (!keys.add(key)) fail("对象包含重复字段：$key")
            skipWhitespace()
            if (peek() != ':') fail("对象字段名后缺少冒号")
            index++
            parseValue(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    index++
                    skipWhitespace()
                    if (peek() == '}') fail("对象末尾不能有多余逗号")
                }
                '}' -> {
                    index++
                    return
                }
                else -> fail("对象字段之间缺少逗号或结束符")
            }
        }
    }

    private fun parseArray(depth: Int) {
        index++
        skipWhitespace()
        if (peek() == ']') {
            index++
            return
        }
        while (true) {
            parseValue(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    index++
                    skipWhitespace()
                    if (peek() == ']') fail("数组末尾不能有多余逗号")
                }
                ']' -> {
                    index++
                    return
                }
                else -> fail("数组元素之间缺少逗号或结束符")
            }
        }
    }

    private fun parseString(): String {
        if (peek() != '"') fail("字符串必须以双引号开始")
        index++
        val out = StringBuilder()
        while (index < text.length) {
            val ch = text[index++]
            when (ch) {
                '"' -> return out.toString()
                '\\' -> {
                    if (index >= text.length) fail("字符串转义不完整")
                    when (val escape = text[index++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > text.length) fail("Unicode 转义不完整")
                            var value = 0
                            repeat(4) {
                                val digit = hexValue(text[index++])
                                if (digit < 0) fail("Unicode 转义包含非法十六进制字符")
                                value = (value shl 4) or digit
                            }
                            out.append(value.toChar())
                        }
                        else -> fail("非法字符串转义：\\$escape")
                    }
                }
                else -> {
                    if (ch < ' ') fail("字符串包含未转义控制字符")
                    out.append(ch)
                }
            }
        }
        fail("字符串未闭合")
    }

    private fun parseNumber() {
        if (peek() == '-') index++
        if (peek() == '0') {
            index++
            if (peek() in '0'..'9') fail("数字不能包含前导零")
        } else {
            if (peek() !in '1'..'9') fail("数字格式无效")
            while (peek() in '0'..'9') index++
        }
        if (peek() == '.') {
            index++
            if (peek() !in '0'..'9') fail("小数点后缺少数字")
            while (peek() in '0'..'9') index++
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            if (peek() !in '0'..'9') fail("指数部分缺少数字")
            while (peek() in '0'..'9') index++
        }
    }

    private fun expectLiteral(literal: String) {
        if (!text.startsWith(literal, index)) fail("无效的字面量")
        index += literal.length
    }

    private fun skipWhitespace() {
        while (index < text.length) {
            when (text[index]) {
                ' ', '\t', '\n', '\r' -> index++
                else -> return
            }
        }
    }

    private fun peek(): Char = if (index < text.length) text[index] else '\u0000'

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private fun fail(message: String): Nothing =
        throw IllegalArgumentException("manifest.json 格式错误：$message（位置 $index）")
}