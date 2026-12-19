package com.musicone.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.animation.core.animateFloatAsState
import com.musicone.musicMotion
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 单一序列的柱状图：一种颜色，不需要图例；点一下某根柱子在上方显示它的数值。
 * 从底部的点伸展为整根圆角柱。
 */
@Composable
internal fun ListeningBarChart(values: List<Long>, labels: List<String>, describe: (Int) -> String,
    modifier: Modifier = Modifier, height: Dp = 120.dp, axisLabels: Map<Int, String> = emptyMap()) {
    var selected by remember(values) { mutableIntStateOf(-1) }
    val mark = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.primary.copy(alpha = .35f)
    var shown by remember(labels) { mutableStateOf(false) }
    LaunchedEffect(labels) { shown = true }
    val progress by animateFloatAsState(if (shown) 1f else 0f,musicMotion(400))
    val peak = values.indices.maxByOrNull { values[it] }
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (selected in values.indices) describe(selected) else peak?.let(describe).orEmpty(), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Canvas(Modifier.fillMaxWidth().height(height).pointerInput(values) {
            detectTapGestures { offset ->
                if (values.isEmpty()) return@detectTapGestures
                val index = (offset.x / size.width * values.size).toInt().coerceIn(0, values.lastIndex)
                selected = if (selected == index) -1 else index
            }
        }) {
            if (values.isEmpty()) return@Canvas
            val slot = size.width / values.size
            val width = minOf(slot*.62f,16.dp.toPx())
            values.forEachIndexed { index,value ->
                val h = (value.toFloat()/max*(size.height-width)*progress).coerceAtLeast(0f)
                val color = if (index==(if (selected<0) peak else selected)) mark else muted
                val x = (index+.5f)*slot
                drawRoundRect(if (value==0L && selected!=index) mark.copy(alpha=.1f) else color,
                    Offset(x-width/2,size.height-h-width),Size(width,h+width),CornerRadius(width/2))
            }
        }
        if (axisLabels.isNotEmpty()) Box(Modifier.fillMaxWidth()) {
            axisLabels.forEach { (index, text) ->
                Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().wrapContentWidth(
                        androidx.compose.ui.BiasAlignment.Horizontal(if (values.size <= 1) 0f else index * 2f / values.lastIndex - 1f)))
            }
        }
    }
}

/** 星期 × 时段热力图：同一色相由浅到深表示时长，点格子显示具体数值。 */
@Composable
internal fun ListeningHeatmap(heat: List<List<Long>>, modifier: Modifier = Modifier) {
    val days = listOf("一", "二", "三", "四", "五", "六", "日")
    val slots = listOf("0", "3", "6", "9", "12", "15", "18", "21")
    var selected by remember(heat) { mutableStateOf<Pair<Int, Int>?>(null) }
    val base = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.outline.copy(alpha = .18f)
    val max = heat.flatten().maxOrNull()?.coerceAtLeast(1L) ?: 1L
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(selected?.let { (d, s) -> "星期${days[d]} ${slots[s]}:00–${slots[s].toInt() + 3}:00 · ${formatListeningDuration(heat[d][s])}" } ?: "点选时段查看时长",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                days.forEach { Box(Modifier.height(18.dp), contentAlignment = androidx.compose.ui.Alignment.CenterStart) {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } }
            }
            Column(Modifier.weight(1f)) {
                Canvas(Modifier.fillMaxWidth().height((7 * 22).dp).pointerInput(heat) {
                    detectTapGestures { offset ->
                        val d = (offset.y / size.height * 7).toInt().coerceIn(0, 6)
                        val s = (offset.x / size.width * 8).toInt().coerceIn(0, 7)
                        selected = if (selected == d to s) null else d to s
                    }
                }) {
                    val cw = size.width / 8; val ch = size.height / 7; val r = minOf(cw,ch)*.34f
                    heat.forEachIndexed { d, row -> row.forEachIndexed { s, value ->
                        val color = if (value <= 0) empty else base.copy(alpha = .2f + .8f * (value.toFloat() / max))
                        drawCircle(color,r,Offset((s+.5f)*cw,(d+.5f)*ch))
                    } }
                    selected?.let { (d, s) ->
                        drawCircle(base,r*1.3f,Offset((s+.5f)*cw,(d+.5f)*ch),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    slots.forEach { Text(it, Modifier.weight(1f), textAlign=androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

/** 占比条：每行一个名称、一根按比例的横条和百分比，文字用正文色，条用主题色。 */
@Composable
internal fun ListeningShareRows(items: List<Pair<String, Long>>, total: Long, modifier: Modifier = Modifier) {
    val mark = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outline.copy(alpha = .18f)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEach { (name, value) ->
            val share = if (total > 0) value.toFloat() / total else 0f
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${(share * 100).toInt()}% · ${formatListeningDuration(value)}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                    drawRoundRect(track, size = size, cornerRadius = CornerRadius(size.height / 2))
                    if (share > 0) drawRoundRect(mark, size = Size((size.width * share).coerceAtLeast(size.height), size.height),
                        cornerRadius = CornerRadius(size.height / 2))
                }
            }
        }
    }
}
