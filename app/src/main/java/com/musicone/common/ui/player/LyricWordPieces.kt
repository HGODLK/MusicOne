package com.musicone

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import java.text.BreakIterator

/** 词段里单独变换的一小块；start、end 是它在整词提亮进度里所占的区间。 */
internal class LyricWordPiece(val bounds: Rect, val start: Float, val end: Float, val first: Boolean, val last: Boolean)

/** 字形相连的文字拆开会断笔，整段一起动。UnicodeScript 需要 API 24，放进单独对象里按需加载。 */
@RequiresApi(Build.VERSION_CODES.N)
private object LyricJoinedScripts {
    val scripts = setOf(
        Character.UnicodeScript.ARABIC, Character.UnicodeScript.SYRIAC, Character.UnicodeScript.MONGOLIAN,
        Character.UnicodeScript.NKO, Character.UnicodeScript.MANDAIC, Character.UnicodeScript.PHAGS_PA,
        Character.UnicodeScript.DEVANAGARI, Character.UnicodeScript.BENGALI, Character.UnicodeScript.GURMUKHI,
        Character.UnicodeScript.GUJARATI, Character.UnicodeScript.ORIYA, Character.UnicodeScript.TAMIL,
        Character.UnicodeScript.TELUGU, Character.UnicodeScript.KANNADA, Character.UnicodeScript.MALAYALAM,
        Character.UnicodeScript.SINHALA, Character.UnicodeScript.TIBETAN, Character.UnicodeScript.MYANMAR,
        Character.UnicodeScript.KHMER,
    )

    fun contains(code: Int) = runCatching { Character.UnicodeScript.of(code) }.getOrNull() in scripts
}

/** Android 6 没有 UnicodeScript，按上面这些文字所在的 Unicode 区段判断。 */
private val LYRIC_JOINED_RANGES = arrayOf(
    0x0600..0x06FF, 0x0700..0x074F, 0x0750..0x077F, 0x07C0..0x07FF, 0x0840..0x085F, 0x0860..0x086F,
    0x08A0..0x08FF, 0x0900..0x097F, 0x0980..0x09FF, 0x0A00..0x0A7F, 0x0A80..0x0AFF, 0x0B00..0x0B7F,
    0x0B80..0x0BFF, 0x0C00..0x0C7F, 0x0C80..0x0CFF, 0x0D00..0x0D7F, 0x0D80..0x0DFF, 0x0F00..0x0FFF,
    0x1000..0x109F, 0x1780..0x17FF, 0x1800..0x18AF, 0x19E0..0x19FF, 0xA840..0xA87F, 0xA8E0..0xA8FF,
    0xA9E0..0xA9FF, 0xAA60..0xAA7F, 0xFB50..0xFDFF, 0xFE70..0xFEFF, 0x11660..0x1167F,
)

private fun isLyricJoinedScript(code: Int): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) LyricJoinedScripts.contains(code)
    else LYRIC_JOINED_RANGES.any { code in it }

/** 按看到的字符切分，带声调的字母和组合表情不拆碎；空白并入前一个字符。连写文字返回空。 */
internal fun lyricCharacterClusters(text: String, start: Int, end: Int): List<IntRange> {
    if (end - start < 2) return emptyList()
    var offset = start
    while (offset < end) {
        val code = text.codePointAt(offset)
        if (isLyricJoinedScript(code)) return emptyList()
        offset += Character.charCount(code)
    }
    val part = text.substring(start, end)
    val breaks = BreakIterator.getCharacterInstance().apply { setText(part) }
    val result = ArrayList<IntRange>()
    var from = breaks.first()
    var to = breaks.next()
    while (to != BreakIterator.DONE) {
        val code = part.codePointAt(from)
        // 部分系统的切分不认识零宽连接符与变体选择符，这里补上。
        val joined = from > 0 && (part.substring(from, to).isBlank() || part[from - 1] == '‍' || part[from] == '‍' ||
            code in 0xFE00..0xFE0F || code in 0x1F3FB..0x1F3FF)
        if (joined && result.isNotEmpty()) result[result.lastIndex] = result.last().first until start + to
        else result += start + from until start + to
        from = to
        to = breaks.next()
    }
    return if (result.size < 2) emptyList() else result
}

/** 把字符框首尾相接铺满整个词段，并按宽度比例分摊提亮进度；量不出可靠位置时返回空。 */
internal fun lyricWordPieces(part: LyricWordRenderPart, boxes: List<Rect>): List<LyricWordPiece> {
    val width = part.lightRight - part.lightLeft
    if (boxes.size < 2 || width <= 0f) return emptyList()
    val sorted = boxes.sortedBy { it.left }
    if (sorted.any { it.isEmpty } || sorted.zipWithNext().any { (a, b) -> b.left <= a.left }) return emptyList()
    return sorted.indices.map { index ->
        val left = if (index == 0) part.bounds.left else sorted[index].left
        val right = if (index == sorted.lastIndex) part.bounds.right else sorted[index + 1].left
        fun fraction(x: Float): Float {
            val along = ((x - part.lightLeft) / width).coerceIn(0f, 1f)
            return part.lightStart + (part.lightEnd - part.lightStart) * (if (part.rtl) 1f - along else along)
        }
        LyricWordPiece(Rect(left, part.bounds.top, right, part.bounds.bottom),
            fraction(if (part.rtl) right else left), fraction(if (part.rtl) left else right),
            first = index == 0, last = index == sorted.lastIndex)
    }
}

internal fun lyricWordPieces(layout: TextLayoutResult, part: LyricWordRenderPart): List<LyricWordPiece> {
    val clusters = lyricCharacterClusters(layout.layoutInput.text.text, part.textRange.min, part.textRange.max)
    if (clusters.isEmpty()) return emptyList()
    val line = layout.getLineForOffset(part.textRange.min)
    return lyricWordPieces(part, clusters.map { lyricLineRangeBounds(layout, line, it.first, it.last + 1) })
}
