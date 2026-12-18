package com.musicone

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/** 作者写的取值曲线：输入点依次变大，点与点之间直线过渡，两头之外取端点值。 */
@Immutable
internal data class LyricBindCurve(val input: List<Float>, val output: List<Float>) {
    init { require(input.size == output.size && input.size >= 2) }

    val peak: Float get() = output.max()

    fun at(value: Float): Float {
        if (value <= input.first()) return output.first()
        for (index in 1 until input.size) {
            if (value > input[index]) continue
            val start = input[index - 1]
            val fraction = (value - start) / (input[index] - start)
            return output[index - 1] + (output[index] - output[index - 1]) * fraction
        }
        return output.last()
    }
}

/** 自动换句时每一行可调的滚动参数。 */
internal enum class LyricLineProperty(val field: String, val allowed: ClosedFloatingPointRange<Float>) {
    DELAY("delay", 0f..2_000f), STIFFNESS("stiffness", 10f..3_000f), DAMPING("damping", .1f..2f);
    companion object { fun of(name: String?) = entries.firstOrNull { it.field == name } }
}

/** 按行数据：offset 为这一行离新的当前句几行（上面为负），distance 为它的绝对值。 */
internal enum class LyricLineSignal(val field: String) {
    OFFSET("@line.offset"), DISTANCE("@line.distance");
    companion object { fun of(name: String?) = entries.firstOrNull { it.field == name } }
}

@Immutable
internal data class LyricLineBind(val property: LyricLineProperty, val source: LyricLineSignal, val curve: LyricBindCurve)

/** 作者声明的逐行滚动方式；没写到的参数沿用宿主原来的取值。 */
@Immutable
internal data class LyricLineMotionStyle(val binds: List<LyricLineBind>) {
    private fun value(property: LyricLineProperty, relative: Int): Float? =
        binds.firstOrNull { it.property == property }?.let { bind ->
            val offset = relative.toFloat()
            bind.curve.at(if (bind.source == LyricLineSignal.DISTANCE) abs(offset) else offset)
                .coerceIn(property.allowed.start, property.allowed.endInclusive)
        }

    fun delayNanos(relative: Int): Long = if (ExperiencePreferences.options.reduceMotion) 0L
        else ((value(LyricLineProperty.DELAY, relative) ?: 0f) * 1_000_000f).toLong()

    fun stiffness(relative: Int): Float = value(LyricLineProperty.STIFFNESS, relative) ?: lyricPlaybackRowStiffness(relative)

    fun spec(relative: Int): FiniteAnimationSpec<Float> {
        val damping = value(LyricLineProperty.DAMPING, relative) ?: 1f
        return if (damping == 1f || ExperiencePreferences.options.reduceMotion)
            musicSpring(stiffness(relative), visibilityThreshold = .1f)
        else spring(damping, stiffness(relative), .1f)
    }
}

/** 词段图层的绑定集合；pivot 为空时绕词段中心变换，splitChars 为真时按字符拆开各自变换。 */
@Immutable
internal data class LyricWordBindings(
    val binds: List<LyricWordBind> = emptyList(),
    val pivotX: Float? = null,
    val pivotY: Float? = null,
    val splitChars: Boolean = false,
    /** 每段活动范围向前后各拓宽几个字位（不拆字时为几个词）；0 为首尾相接。 */
    val overlap: Float = 0f,
    /** 交叠变换可接续的短停顿上限，零表示使用原始时间。 */
    val bridgeMs: Long = 0L,
) {
    /** 辉光可能达到的最大半径（dp）；没有绑定辉光时为 0。 */
    val glowPeakDp: Float get() = binds.filter { it.property == LyricWordProperty.GLOW }
        .takeIf { it.isNotEmpty() }?.fold(1f) { total, bind -> total * bind.curve.peak.coerceAtLeast(0f) }
        ?.coerceAtMost(LYRIC_GLOW_MAX_DP) ?: 0f

    companion object { val None = LyricWordBindings() }
}

internal const val LYRIC_GLOW_MAX_DP = 32f

/** 一行逐字绘制要用到的全部作者设置；默认值与经典歌词完全一致。 */
@Immutable
internal data class LyricWordEffects(
    val bindings: LyricWordBindings = LyricWordBindings.None,
    /** 提亮边缘的柔化宽度（dp）；为空沿用经典柔边，0 为硬切。 */
    val softEdgeDp: Float? = null,
    /** 辉光颜色；为空跟随当前高亮色。 */
    val glowColor: Color? = null,
) {
    companion object { val None = LyricWordEffects() }
}
