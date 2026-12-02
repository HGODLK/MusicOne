package com.musicone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.exp
import kotlin.math.ln

private const val CurveMinHz = 20.0
private const val CurveMaxHz = 20000.0
private const val CurveRangeDb = 15.0
private val CurveFrequencies = DoubleArray(160) { i -> CurveMinHz * exp(ln(CurveMaxHz / CurveMinHz) * i / 159) }

/**
 * 实时频响曲线：常规只画均衡＋前置增益的总曲线；分频平衡开启且有偏移时，左右声道各画一条（含全局平衡）。
 * 均衡器关闭时整体弱化，参数仍可见。非拖动改值（预设、归零、导入、换设备）时曲线从当前形状过渡，
 * 单线与左右两线之间、弱化与否也都平滑过渡，图例展开收起，不发生跳变。
 */
@Composable
internal fun AudioEffectResponseCurve(config: AudioEffectConfig, modifier: Modifier = Modifier) {
    val split = config.bandBalanceActive
    val target = remember(config) {
        if (split) listOf(config.responseDb(CurveFrequencies, 0).toCurve(), config.responseDb(CurveFrequencies, 1).toCurve())
        else config.responseDb(CurveFrequencies, null).toCurve().let { listOf(it, it) }
    }
    val curve = remember { AudioEffectCurveMotion(target) }
    LaunchedEffect(target) { curve.moveTo(target, follow = AudioEffectDragging.active) }
    val rightAlpha by animateFloatAsState(if (split) 1f else 0f, musicMotion(240), label = "右声道曲线")
    val colors = MaterialTheme.colorScheme
    val leftColor = colors.primary
    val rightColor = colors.tertiary
    val dimmed = !config.enabled && !split
    val curveAlpha by animateFloatAsState(if (dimmed) .45f else 1f, musicMotion(240), label = "曲线弱化")
    val measurer = rememberTextMeasurer()
    // 画布文字也要沿用应用字体，否则会落回系统默认字体。
    val labelStyle = MaterialTheme.typography.labelSmall.merge(TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant))
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(180.dp).graphicsLayer { alpha = curveAlpha }) {
            val grid = colors.outline.copy(alpha = .25f)
            val labelHeight = 18.dp.toPx()
            val plotHeight = size.height - labelHeight
            fun xOf(hz: Double) = (ln(hz / CurveMinHz) / ln(CurveMaxHz / CurveMinHz)).toFloat() * size.width
            fun yOf(db: Double) = ((CurveRangeDb - db.coerceIn(-CurveRangeDb, CurveRangeDb)) / (2 * CurveRangeDb)).toFloat() * plotHeight
            // 横轴刻度按对数位置标注，首尾贴边；窄屏或大字号时中间刻度碰到相邻刻度就省略，首尾始终保留。
            val ticks = listOf(20.0 to "20", 100.0 to "100", 1000.0 to "1k", 10000.0 to "10k", 20000.0 to "20k").map { (hz, text) ->
                val layout = measurer.measure(text, labelStyle)
                layout to (xOf(hz) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
            }
            val tickGap = 6.dp.toPx()
            val lastStart = ticks.last().second
            var keptEnd = Float.NEGATIVE_INFINITY
            ticks.forEachIndexed { index, (layout, x) ->
                val edge = index == 0 || index == ticks.lastIndex
                if (!edge && (x < keptEnd + tickGap || x + layout.size.width > lastStart - tickGap)) return@forEachIndexed
                drawText(layout, topLeft = Offset(x, plotHeight + 4.dp.toPx()))
                keptEnd = x + layout.size.width
            }
            for ((db, text) in listOf(12.0 to "+12", 0.0 to "0", -12.0 to "-12")) {
                drawText(measurer.measure(text, labelStyle), topLeft = Offset(2.dp.toPx(), yOf(db) + 2.dp.toPx()))
            }
            for (db in doubleArrayOf(-12.0, -6.0, 6.0, 12.0)) drawLine(grid, Offset(0f, yOf(db)), Offset(size.width, yOf(db)), 1f)
            drawLine(colors.outline.copy(alpha = .55f), Offset(0f, yOf(0.0)), Offset(size.width, yOf(0.0)), 1.5f)
            for (hz in AudioEffectBandFrequencies) drawLine(grid, Offset(xOf(hz), 0f), Offset(xOf(hz), plotHeight), 1f)
            // 先画右声道（淡入淡出），左声道／总曲线压在上面。
            for (index in intArrayOf(1, 0)) {
                if (index == 1 && rightAlpha <= .01f) continue
                val path = Path()
                for (i in CurveFrequencies.indices) {
                    val point = Offset(xOf(CurveFrequencies[i]), yOf(curve.value(index, i).toDouble()))
                    if (i == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                }
                drawPath(path, if (index == 0) leftColor else rightColor.copy(alpha = rightColor.alpha * rightAlpha),
                    style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round))
            }
        }
        SettingsReveal(split) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CurveLegend("左声道", leftColor)
                CurveLegend("右声道", rightColor)
            }
        }
    }
}

private fun DoubleArray.toCurve(): FloatArray = FloatArray(size) { this[it].toFloat() }

@Composable
private fun CurveLegend(label: String, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
