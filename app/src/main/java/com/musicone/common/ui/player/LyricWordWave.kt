package com.musicone

import kotlin.math.max
import kotlin.math.min

/** 两个词之间停顿超过这么久就不再交叠，免得还没唱到的字先动。 */
internal const val LYRIC_WAVE_PAUSE_MS = 150L

/** 词里能单独动的一小段，起止按整个词的进度算。 */
internal class LyricWaveCell(val rangeIndex: Int, val start: Float, val end: Float)

/**
 * 把连着唱的词排成一条连续的字位，唱到第几个字位由各词进度累加得到。
 * 每段的活动范围向前后各拓宽 [overlap] 个字位，相邻几个字因此同时处在起伏中；首尾不超出这一串词。
 */
internal class LyricWordWave(private val ranges: List<LyricHighlightRange>, cells: List<LyricWaveCell>,
    private val overlap: Float) {
    /** 各词内部字位的分界，首尾为 0 和 1；没有时间的文字为空。 */
    private val bounds = arrayOfNulls<FloatArray>(ranges.size)
    private val runs = IntArray(ranges.size) { -1 }
    private val offsets = FloatArray(ranges.size)
    private val lengths: FloatArray
    private val positions: FloatArray

    init {
        val byRange = cells.groupBy { it.rangeIndex }
        val totals = ArrayList<Float>()
        var previous: LyricWord? = null
        ranges.forEachIndexed { index, range ->
            val word = range.word ?: return@forEachIndexed
            val inner = byRange[index].orEmpty().map { it.start }.filter { it > 0f && it < 1f }.distinct().sorted()
            val edges = (listOf(0f) + inner + 1f).toFloatArray()
            bounds[index] = edges
            val before = previous
            if (before == null || word.startMs < before.startMs || word.startMs - before.endMs > LYRIC_WAVE_PAUSE_MS) totals += 0f
            runs[index] = totals.lastIndex
            offsets[index] = totals.last()
            totals[totals.lastIndex] = totals.last() + edges.size - 1
            previous = word
        }
        lengths = totals.toFloatArray()
        positions = FloatArray(lengths.size)
    }

    /** 词内进度换算成第几个字位。 */
    private fun along(edges: FloatArray, fraction: Float): Float {
        for (index in 1 until edges.size) if (fraction <= edges[index])
            return index - 1 + ((fraction - edges[index - 1]) / (edges[index] - edges[index - 1])).coerceIn(0f, 1f)
        return (edges.size - 1).toFloat()
    }

    /** 每次绘制先更新一次，再逐段取值。 */
    fun update(progress: (Int) -> Float) {
        positions.fill(0f)
        ranges.indices.forEach { index -> bounds[index]?.let { positions[runs[index]] += along(it, progress(index)) } }
    }

    /** 词内 [start]～[end] 这一段此刻走到哪，0 为还没动，1 为已经到位。 */
    fun own(rangeIndex: Int, start: Float, end: Float): Float {
        val edges = bounds[rangeIndex] ?: return 1f
        val run = runs[rangeIndex]
        val from = max(0f, offsets[rangeIndex] + along(edges, start) - overlap)
        val to = min(lengths[run], offsets[rangeIndex] + along(edges, end) + overlap)
        return ((positions[run] - from) / (to - from).coerceAtLeast(.0001f)).coerceIn(0f, 1f)
    }
}

/** 正文与注音共用字位。相对毫秒只决定时间绑定，不能改变进度绑定的交叠范围。 */
internal fun LyricWordWave?.pieceProgress(index: Int, split: Boolean, start: Float, end: Float, whole: Float): Float {
    if (!split) return this?.own(index, 0f, 1f) ?: whole
    return this?.own(index, start, end) ?: ((whole - start) / (end - start).coerceAtLeast(.0001f)).coerceIn(0f, 1f)
}

/** 没写交叠时返回空，沿用原来逐段首尾相接的算法。 */
internal fun lyricWordWave(ranges: List<LyricHighlightRange>, bindings: LyricWordBindings,
    parts: List<Pair<LyricWordRenderPart, List<LyricWordPiece>>>): LyricWordWave? {
    if (bindings.overlap <= 0f || bindings.binds.isEmpty()) return null
    val split = parts.filter { it.second.isNotEmpty() }.mapTo(HashSet()) { it.first.rangeIndex }
    return LyricWordWave(ranges, parts.flatMap { (part, pieces) ->
        when {
            pieces.isNotEmpty() -> pieces.map { LyricWaveCell(part.rangeIndex, it.start, it.end) }
            part.rangeIndex in split -> listOf(LyricWaveCell(part.rangeIndex, part.lightStart, part.lightEnd))
            else -> emptyList()
        }
    }, bindings.overlap)
}
