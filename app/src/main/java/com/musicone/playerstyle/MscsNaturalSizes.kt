package com.musicone.playerstyle

import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 画布给 stack 排版提供元素按内容撑开的大小。文字只询问固有尺寸，可以反复问；
 * 其余元素一轮布局只能测一次，第一次测完就留着，画布摆放时直接用它。
 */
internal class MscsNaturalSizes(private val specs: List<MscsElementSpec>, private val measurable: (Int) -> Measurable) {
    private val measured = HashMap<Int, Placeable>()

    fun measured(position: Int): Placeable? = measured[position]

    /** [end] 是拖动中正在算的那一端，静止时就是元素自己。 */
    fun of(position: Int, end: MscsElementSpec, width: Float, height: Float): MscsSize {
        val base = specs[position]
        val item = measurable(position)
        if (base.wrapsText()) {
            // 拖动中文字始终按起始一端的字号排版，另一端的大小按字号倍数折算。
            val ratio = mscsFontRatio(end, base)
            val wide = minOf(item.maxIntrinsicWidth(Constraints.Infinity) * ratio, width)
            val line = if (base.singleLine()) Constraints.Infinity else ceil((if (end.sizedWidth) width else wide) / ratio).toInt()
            return MscsSize(wide, minOf(item.maxIntrinsicHeight(line) * ratio, height))
        }
        val wide = width.roundToInt().coerceAtLeast(0)
        val tall = height.roundToInt().coerceAtLeast(0)
        val placeable = measured.getOrPut(position) {
            item.measure(Constraints(if (base.sizedWidth) wide else 0, wide, if (base.sizedHeight) tall else 0, tall))
        }
        val w = placeable.width.toFloat()
        val h = placeable.height.toFloat()
        // 图片只定了一边时，另一边按原比例跟着变。
        return if (base.type != "image" || w <= 0f || h <= 0f || end.sizedWidth == end.sizedHeight) MscsSize(w, h)
            else if (end.sizedWidth) MscsSize(width, width * h / w) else MscsSize(height * w / h, height)
    }
}

/** 写了尺寸上下限的元素按内容测量时的约束。 */
internal fun mscsLimitedConstraints(limits: MscsLimits, density: Float, width: Int?, height: Int?, maxWidth: Int, maxHeight: Int,
    loose: Boolean): Constraints {
    val mostWidth = width ?: limits.width(maxWidth.toFloat(), density).roundToInt()
    val mostHeight = height ?: limits.height(maxHeight.toFloat(), density).roundToInt()
    return Constraints(if (loose) 0 else width ?: limits.width(0f, density).roundToInt().coerceAtMost(mostWidth), mostWidth,
        if (loose) 0 else height ?: limits.height(0f, density).roundToInt().coerceAtMost(mostHeight), mostHeight)
}
