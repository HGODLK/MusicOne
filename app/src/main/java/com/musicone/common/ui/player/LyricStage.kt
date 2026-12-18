package com.musicone

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

internal data class InkGlow(val radius: Float, val color: Color, val strength: Float, val from: String)
internal data class StageStyle(
    val roles: Boolean = false, val hideCredits: Boolean = false, val showNames: Boolean = false,
    val gapMs: Long = 0, val enter: Int = 240, val leave: Int = 360,
    val lift: Float = 0f, val focusScale: Float = 1f, val inactive: Float = 1f,
    val translationDelay: Int = 0, val translationDim: Float = 1f,
    val backingScale: Float = 1f, val dots: Int = 3, val dotSize: Float = 8f,
    val colors: List<Color> = emptyList(), val translationGlow: List<InkGlow> = emptyList(),
    val chorusAlign: LyricRowAlign = LyricRowAlign.CENTER,
)
internal data class StageInk(val style: StageStyle, val glow: List<InkGlow>, val signal: (String) -> Float)
internal val LocalStageInk = compositionLocalOf<StageInk?> { null }

internal data class Voice(val name: String = "", val index: Int = 0, val count: Int = 0, val chorus: Boolean = false)
internal data class StageCue(val start: Long, val end: Long, val voice: Voice = Voice(),
    val gap: Boolean = false, val intro: Boolean = false, val backing: Boolean = false) {
    fun progress(now: Long) = ((now - start).toFloat() / (end - start).coerceAtLeast(1)).coerceIn(0f, 1f)
    fun enter(now: Long, style: StageStyle) = smooth((now - start + style.enter).toFloat() / style.enter)
    fun leave(now: Long, style: StageStyle) = smooth((now - end).toFloat() / style.leave)
    fun focus(now: Long, style: StageStyle) = enter(now, style) * (1f - leave(now, style))
    fun align(base: LyricRowAlign, style: StageStyle): LyricRowAlign = when {
        !style.roles || gap || voice.index == 0 -> base
        voice.chorus -> style.chorusAlign
        voice.index % 2 == 0 -> LyricRowAlign.RIGHT
        else -> LyricRowAlign.LEFT
    }
    private fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
}

internal class StagedLyrics(private val lines: List<TimedLyric>, val cues: List<StageCue>) : AbstractList<TimedLyric>() {
    override val size get() = lines.size
    override fun get(index: Int) = lines[index]
    fun at(ms: Long): StageCue? {
        val i = cues.binarySearchBy(ms) { it.start }
        return cues.getOrNull(if (i < 0) -i - 2 else i)
    }
}

private val credits = Regex("""^(?:作?词|作?曲|编曲|制作人?|监制|混音|母带|和声(?:编写)?|吉他|录音|出品|发行|.*(?:录音师|录音棚|版权管理方|出品方|出品监制)|[a-z &]+ by|vocal edit[e]?)\s*[:：]""", RegexOption.IGNORE_CASE)
private val speaker = Regex("""^([\p{L}\p{N} .·&/'、＋+_-]{1,64})[:：]$""")
private val chorusNames = setOf("合", "合唱", "齐唱", "both", "all", "chorus", "together")
private val backingText = Regex("""^(?:\(.+\)|（.+）)$""")

/** 只生成展示用的时间线，声部标记不消耗正文行，源歌词及逐字时间不变。 */
internal fun stageLyrics(input: List<TimedLyric>, style: StageStyle): StagedLyrics {
    val lines = ArrayList<TimedLyric>()
    val cues = ArrayList<StageCue>()
    val names = linkedMapOf<String, Int>()
    var voice = Voice()
    var started = false
    var lastEnd = 0L
    val labels = input.map { line ->
        val text = line.text.trim()
        if (credits.containsMatchIn(text)) null else speaker.matchEntire(text)?.groupValues?.get(1)?.trim()
    }
    val marked = labels.filterNotNull().distinct().size >= 2
    for ((i, line) in input.withIndex()) {
        val text = line.text.trim()
        val label = labels[i]
        val credit = !started && (credits.containsMatchIn(text) ||
            i == 0 && " - " in text && input.getOrNull(1)?.text?.let(credits::containsMatchIn) == true)
        if (credit && style.hideCredits) continue
        if (marked && label != null && style.roles) {
            val count = label.count { it in "/、＋+" } + 1
            val group = label.lowercase() in chorusNames
            val id = if (group) -1 else names.getOrPut(label) { names.size + 1 }
            voice = Voice(label, id, if (group) 0 else count, group || count > 1)
            continue
        }
        val start = line.timeMs
        val gapStart = if (!started) 0L else lastEnd
        if (!credit && style.gapMs > 0 && start - gapStart >= style.gapMs &&
            (started || lines.isEmpty()) && gapStart > (lines.lastOrNull()?.timeMs ?: -1L)) {
            lines += TimedLyric(gapStart, "●".repeat(style.dots))
            cues += StageCue(gapStart, start, gap = true, intro = !started)
        }
        if (!credit) started = true
        // 无逐字结束时间时，无法区分拖长音和间奏。
        lastEnd = line.words.maxOfOrNull { it.endMs }?.coerceAtLeast(start) ?: Long.MAX_VALUE
        lines += line
        cues += StageCue(start, 0, voice, backing = backingText.matches(text))
    }
    for (i in cues.indices) {
        val cue = cues[i]
        val end = cues.getOrNull(i + 1)?.start ?: lines[i].words.maxOfOrNull { it.endMs } ?: cue.start + 5000
        cues[i] = cue.copy(end = end.coerceAtLeast(cue.start + 1),
            voice = if (cue.voice.index == -1) cue.voice.copy(count = names.size) else cue.voice)
    }
    return StagedLyrics(lines, cues)
}
