package com.musicone

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult

/** 注音跟着的一个词：占多少份量，以及这组字在词里的起止位置（按字拆开变换时才用到）。 */
internal class LyricRubyFollow(val rangeIndex: Int, val weight: Float, val start: Float, val end: Float, val durationMs: Float)

/** 一组注音的跟随方式：绕哪里变换，跟着哪几个词。 */
internal class LyricRubyBinding(val pivot: Offset, val follows: List<LyricRubyFollow>)

/** 与正文用同一套绑定换算；跨几个词的注音按份量取各词的平均，没有时间的词按静止算。 */
internal fun lyricRubyPose(anchor: LyricRubyBinding, bindings: LyricWordBindings, strength: Float,
    wave: LyricWordWave? = null, elapsed: ((Int) -> Float)? = null, progress: (Int) -> Float): LyricWordPose {
    var x = 0f; var y = 0f; var scaleX = 0f; var scaleY = 0f; var rotation = 0f; var alpha = 0f; var total = 0f
    anchor.follows.forEach { follow ->
        val weight = follow.weight
        total += weight
        if (follow.rangeIndex < 0) { scaleX += weight; scaleY += weight; alpha += weight; return@forEach }
        val whole = progress(follow.rangeIndex)
        val own = wave.pieceProgress(follow.rangeIndex, bindings.splitChars, follow.start, follow.end, whole)
        val offset = if (bindings.splitChars) follow.start * follow.durationMs else 0f
        val span = if (bindings.splitChars) (follow.end - follow.start) * follow.durationMs else follow.durationMs
        val pose = lyricWordPose(bindings.binds, own.coerceIn(0f, 1f), follow.durationMs, strength,
            (elapsed?.invoke(follow.rangeIndex) ?: whole * follow.durationMs) - offset, span)
        x += pose.xDp * weight; y += pose.yDp * weight
        scaleX += pose.scaleX * weight; scaleY += pose.scaleY * weight
        rotation += pose.rotation * weight; alpha += pose.alpha * weight
    }
    if (total <= 0f) return LyricWordPose(0f, 0f, 1f, 1f, 0f, 1f, 0f)
    return LyricWordPose(x / total, y / total, scaleX / total, scaleY / total, rotation / total, alpha / total, 0f)
}

/** 整词变换时绕整个词的同一点转，注音才会和下面的字贴在一起；跨词或按字拆开时绕这组字自己。 */
internal fun lyricRubyBinding(layout: TextLayoutResult, line: Int, group: LyricRubyGroup, bounds: Rect, rtl: Boolean,
    ranges: List<LyricHighlightRange>, bindings: LyricWordBindings): LyricRubyBinding {
    val length = layout.layoutInput.text.length
    var box = bounds
    val follows = group.words.map { word ->
        val range = ranges.getOrNull(word.rangeIndex) ?: return@map LyricRubyFollow(-1, word.weight, 0f, 1f, 0f)
        val whole = lyricLineRangeBounds(layout, line, maxOf(range.start, layout.getLineStart(line)),
            minOf(range.end, length, layout.getLineEnd(line)))
        if (!whole.isEmpty && group.words.size == 1 && !bindings.splitChars) box = whole
        val width = whole.width.coerceAtLeast(1f)
        val from = ((if (rtl) whole.right - bounds.right else bounds.left - whole.left) / width).coerceIn(0f, 1f)
        val to = ((if (rtl) whole.right - bounds.left else bounds.right - whole.left) / width).coerceIn(from, 1f)
        LyricRubyFollow(word.rangeIndex, word.weight, from, if (to > from) to else 1f,
            range.word?.let { (it.endMs - it.startMs).coerceAtLeast(0L).toFloat() } ?: 0f)
    }
    return LyricRubyBinding(Offset(box.left + box.width * (bindings.pivotX ?: .5f),
        box.top + box.height * (bindings.pivotY ?: .5f)), follows)
}

internal inline fun DrawScope.lyricRubyPosed(pose: LyricWordPose?, pivot: Offset, crossinline draw: DrawScope.() -> Unit) {
    val unit = density
    if (pose == null) draw() else withTransform({
        translate(pose.xDp * unit, pose.yDp * unit)
        rotate(pose.rotation, pivot)
        scale(pose.scaleX, pose.scaleY, pivot)
    }) { draw() }
}
