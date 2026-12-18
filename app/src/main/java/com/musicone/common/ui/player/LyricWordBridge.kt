package com.musicone

/** 只改交叠变换的时间窗。前后词各承担一半短停顿，避免整片文字同时减速再起步。 */
internal class LyricWordBridge private constructor(private val windows: Array<Window?>) {
    private class Window(val start: Long, val end: Long, position: Long) {
        fun target(position: Long) = ((position - start).toFloat() / (end - start)).coerceIn(0f, 1f)
        val sample = LyricWordSample(target(position))
    }

    fun progress(index: Int, original: Float) = windows[index]?.sample?.position ?: original

    fun moving(position: Long) = windows.any { it != null && it.sample.moving(it.target(position)) }

    fun advance(position: Long, seconds: Float, snap: Boolean): Boolean {
        var changed = false
        for (window in windows) {
            if (window != null && window.sample.follow(window.target(position), seconds, snap)) changed = true
        }
        return changed
    }

    companion object {
        fun create(ranges: List<LyricHighlightRange>, limitMs: Long, position: Long): LyricWordBridge? {
            if (limitMs <= 0L) return null
            val limit = minOf(limitMs, LYRIC_WAVE_PAUSE_MS)
            val windows = arrayOfNulls<Window>(ranges.size)
            var previous: LyricWord? = null
            var previousIndex = -1
            var joined = false
            ranges.forEachIndexed { index, range ->
                val word = range.word ?: return@forEachIndexed
                val before = previous
                if (before != null && before.endMs > before.startMs && word.endMs > word.startMs) {
                    val gap = word.startMs - before.endMs
                    if (gap in 1L..limit) {
                        val joint = before.endMs + gap / 2
                        val start = windows[previousIndex]?.start ?: before.startMs
                        windows[previousIndex] = Window(start, joint, position)
                        windows[index] = Window(joint, word.endMs, position)
                        joined = true
                    }
                }
                previous = word
                previousIndex = index
            }
            return if (joined) LyricWordBridge(windows) else null
        }
    }
}
