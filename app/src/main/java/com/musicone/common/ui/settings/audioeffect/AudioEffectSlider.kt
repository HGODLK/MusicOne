package com.musicone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 音效页滑块的数值规则：步进取整、靠近中点（或给定的磁吸点）时吸到该点。
 * 0..1 的位置与数值互换，支持对数刻度（频率、Q）。
 */
internal class AudioEffectSliderScale(
    val min: Double,
    val max: Double,
    private val step: Double = 0.0,
    private val snapTo: Double? = null,
    private val snapWithin: Double = 0.0,
    private val logarithmic: Boolean = false,
) {
    fun fraction(value: Double): Float {
        val v = value.coerceIn(min, max)
        val f = if (logarithmic) kotlin.math.ln(v / min) / kotlin.math.ln(max / min) else (v - min) / (max - min)
        return f.toFloat().coerceIn(0f, 1f)
    }

    fun value(fraction: Float): Double {
        val f = fraction.coerceIn(0f, 1f).toDouble()
        var v = if (logarithmic) min * Math.pow(max / min, f) else min + (max - min) * f
        if (step > 0) v = (v / step).roundToInt() * step
        snapTo?.let { center -> if (abs(v - center) <= snapWithin) v = center }
        return v.coerceIn(min, max)
    }

    /** 拖动中的显示位置：连续跟随手指，不按步进跳档；只在磁吸区内定在磁吸点，与松手后的数值一致。 */
    fun dragFraction(fraction: Float): Float {
        val f = fraction.coerceIn(0f, 1f)
        val center = snapTo ?: return f
        return if (value(f) == center) fraction(center) else f
    }

    companion object {
        /** ±12dB，0.5dB 步进，±0.5dB 内吸到 0。 */
        val GAIN = AudioEffectSliderScale(-AudioEffectGainRangeDb, AudioEffectGainRangeDb, 0.5, 0.0, 0.5)
        val PREAMP = AudioEffectSliderScale(-AudioEffectPreampRangeDb, AudioEffectPreampRangeDb, 0.5, 0.0, 0.5)
        /** 全局平衡 -1..1，1% 步进，±3% 内吸到居中。 */
        val BALANCE = AudioEffectSliderScale(-1.0, 1.0, 0.01, 0.0, 0.03)
        val PEQ_GAIN = AudioEffectSliderScale(-ParametricBand.MAX_GAIN, ParametricBand.MAX_GAIN, 0.1, 0.0, 0.3)
        val PEQ_FREQUENCY = AudioEffectSliderScale(20.0, 20000.0, logarithmic = true)
        val PEQ_Q = AudioEffectSliderScale(ParametricBand.MIN_Q, ParametricBand.MAX_Q, logarithmic = true)
    }
}

/** 竖向双极滑块（图形均衡）：从中线向上/下填充，拖动改值，双击归零；非拖动改值时滑块过渡到新位置。 */
@Composable
internal fun AudioEffectVerticalSlider(
    value: Double,
    scale: AudioEffectSliderScale,
    onChange: (Double) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 180.dp,
) {
    val latestChange by rememberUpdatedState(onChange)
    val latestReset by rememberUpdatedState(onReset)
    val colors = MaterialTheme.colorScheme
    val motion = rememberAudioEffectSliderMotion(scale.fraction(value))
    Canvas(modifier.height(height).alpha(if (enabled) 1f else .38f)
        .pointerInput(scale) { detectTapGestures(onDoubleTap = { latestReset() }) }
        .pointerInput(scale, motion) {
            val inset = 12.dp.toPx()
            fun follow(y: Float) {
                val f = 1f - (y - inset) / (size.height - 2 * inset)
                scale.value(f).let { v -> motion.drag(scale.dragFraction(f), v, scale.fraction(v), latestChange) }
            }
            detectVerticalDragGestures(onDragStart = { follow(it.y) }, onDragEnd = motion::endDrag, onDragCancel = motion::endDrag) { change, _ ->
                change.consume()
                follow(change.position.y)
            }
        }) {
        val inset = 12.dp.toPx()
        val trackHeight = size.height - 2 * inset
        val x = size.width / 2
        val stroke = 4.dp.toPx()
        val zeroY = inset + trackHeight * (1 - scale.fraction(0.0))
        val valueY = inset + trackHeight * (1 - motion.displayed)
        drawLine(colors.outline.copy(alpha = .35f), Offset(x, inset), Offset(x, size.height - inset), stroke, StrokeCap.Round)
        drawLine(colors.outline.copy(alpha = .6f), Offset(x - 8.dp.toPx(), zeroY), Offset(x + 8.dp.toPx(), zeroY), 1.dp.toPx())
        drawLine(colors.primary, Offset(x, zeroY), Offset(x, valueY), stroke, StrokeCap.Round)
        drawCircle(colors.onSurface, 9.dp.toPx(), Offset(x, valueY))
        drawCircle(colors.surface, 5.dp.toPx(), Offset(x, valueY))
    }
}

/** 横向滑块：bipolar 时从磁吸点（中线）向两侧填充；拖动改值，双击归零；非拖动改值时滑块过渡到新位置。 */
@Composable
internal fun AudioEffectHorizontalSlider(
    value: Double,
    scale: AudioEffectSliderScale,
    onChange: (Double) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    bipolar: Boolean = true,
) {
    val latestChange by rememberUpdatedState(onChange)
    val latestReset by rememberUpdatedState(onReset)
    val colors = MaterialTheme.colorScheme
    val motion = rememberAudioEffectSliderMotion(scale.fraction(value))
    Canvas(modifier.fillMaxWidth().height(36.dp).alpha(if (enabled) 1f else .38f)
        .pointerInput(scale) { detectTapGestures(onDoubleTap = { latestReset() }) }
        .pointerInput(scale, motion) {
            val inset = 12.dp.toPx()
            fun follow(x: Float) {
                val f = (x - inset) / (size.width - 2 * inset)
                scale.value(f).let { v -> motion.drag(scale.dragFraction(f), v, scale.fraction(v), latestChange) }
            }
            detectHorizontalDragGestures(onDragStart = { follow(it.x) }, onDragEnd = motion::endDrag, onDragCancel = motion::endDrag) { change, _ ->
                change.consume()
                follow(change.position.x)
            }
        }) {
        val inset = 12.dp.toPx()
        val width = size.width - 2 * inset
        val y = size.height / 2
        val trackHeight = 4.dp.toPx()
        drawRoundRect(colors.outline.copy(alpha = .35f), Offset(inset, y - trackHeight / 2), Size(width, trackHeight),
            CornerRadius(trackHeight / 2))
        val valueX = inset + width * motion.displayed
        val originX = if (bipolar) inset + width * scale.fraction(0.0) else inset
        if (bipolar) drawLine(colors.outline.copy(alpha = .6f), Offset(originX, y - 8.dp.toPx()), Offset(originX, y + 8.dp.toPx()), 1.dp.toPx())
        drawLine(colors.primary, Offset(originX, y), Offset(valueX, y), trackHeight, StrokeCap.Round)
        drawCircle(colors.onSurface, 9.dp.toPx(), Offset(valueX, y))
        drawCircle(colors.surface, 5.dp.toPx(), Offset(valueX, y))
    }
}

/** 增益文字：+3.5 / -2 / 0。 */
internal fun formatAudioEffectDb(value: Double, digits: Int = 1): String {
    val rounded = String.format(java.util.Locale.US, "%.${digits}f", value).trimEnd('0').trimEnd('.')
    return when {
        rounded == "0" || rounded == "-0" -> "0"
        value > 0 -> "+$rounded"
        else -> rounded
    }
}

/** 平衡文字：居中 / 左 10% / 右 35%。 */
internal fun formatAudioEffectBalance(balance: Double): String {
    val percent = (abs(balance) * 100).roundToInt()
    return when {
        percent == 0 -> "居中"
        balance < 0 -> "左 $percent%"
        else -> "右 $percent%"
    }
}

/** 频率文字：31Hz / 1.2kHz。 */
internal fun formatAudioEffectFrequency(hz: Double): String =
    if (hz >= 1000) "${String.format(java.util.Locale.US, "%.1f", hz / 1000).trimEnd('0').trimEnd('.')}kHz"
    else "${hz.roundToInt()}Hz"
