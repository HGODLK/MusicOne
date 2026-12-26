package com.musicone.stats

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.animation.core.animateFloatAsState
import com.musicone.musicMotion
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 一次要画的柱子；换范围时旧的一组带着自己的数据退场。 */
private data class BarSet(val values: List<Long>, val labels: List<String>, val axis: Map<Int, String>, val height: Dp)

/**
 * 单一序列的柱状图：一种颜色，不需要图例；点一下某根柱子在上方显示它的数值。
 * 首次出现时从底部的点伸展为整根圆角柱；横轴不变时柱子直接变到新高度，横轴变了则旧柱缩回圆点、新柱再长出来。
 */
@Composable
internal fun ListeningBarChart(values: List<Long>, labels: List<String>, describe: (Int) -> String,
    modifier: Modifier = Modifier, height: Dp = 120.dp, axisLabels: Map<Int, String> = emptyMap()) {
    var selected by remember(values) { mutableIntStateOf(-1) }
    // 存下来，返回上一页或回到前台时不再从零长一遍。
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val intro = animateFloatAsState(if (shown) 1f else 0f, musicMotion(400), label = "柱状图入场")
    val peak = values.indices.maxByOrNull { values[it] }
    val caption = if (selected in values.indices) describe(selected) else peak?.let(describe).orEmpty()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // 点选柱子时文字立即更新，只有换数据才播过渡。
        StatValue(caption to (labels to values), key = { it.second }) { (text, _) ->
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedContent(BarSet(values, labels, axisLabels, height), Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter,
            contentKey = { it.labels }, transitionSpec = {
                if (initialState.labels == targetState.labels) EnterTransition.None togetherWith ExitTransition.None using null
                else fadeIn(musicMotion(160, 90)) togetherWith fadeOut(musicMotion(120, 80)) using
                    SizeTransform(clip = false) { _, _ -> musicMotion(STAT_MOTION_MS) }
            }, label = "柱状图换组") { set ->
            val grow = transition.animateFloat({ if (targetState == EnterExitState.Visible) musicMotion(STAT_MOTION_MS, 90) else musicMotion(160) },
                label = "柱子伸缩") { if (it == EnterExitState.Visible) 1f else 0f }
            Bars(set, selected, transition.targetState == EnterExitState.Visible, { intro.value * grow.value }) {
                selected = if (selected == it) -1 else it
            }
        }
    }
}

@Composable
private fun Bars(set: BarSet, selected: Int, current: Boolean, growth: () -> Float, onSelect: (Int) -> Unit) {
    val values = set.values
    val mark = MaterialTheme.colorScheme.primary
    val select by rememberUpdatedState(onSelect)
    // 退场的一组保留离开前的选中状态。
    val picked = remember { intArrayOf(-1) }
    if (current) picked[0] = selected
    val focus = picked[0].takeIf { it in values.indices } ?: values.indices.maxByOrNull { values[it] }
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val heights = rememberStatMorph(remember(values) { values.map { it.toFloat() / max } }, values)
    val tones = rememberStatMorph(remember(values, focus) {
        values.mapIndexed { index, value ->
            when {
                value == 0L && index != picked[0] -> .1f
                index == focus -> 1f
                else -> .35f
            }
        }
    }, values)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(set.height).pointerInput(values) {
            detectTapGestures { offset ->
                if (values.isNotEmpty()) select((offset.x / size.width * values.size).toInt().coerceIn(0, values.lastIndex))
            }
        }) {
            if (values.isEmpty()) return@Canvas
            val slot = size.width / values.size
            val width = minOf(slot * .62f, 16.dp.toPx())
            val scale = growth()
            values.indices.forEach { index ->
                val h = (heights[index] * (size.height - width) * scale).coerceAtLeast(0f)
                drawRoundRect(mark.copy(alpha = tones[index]), Offset((index + .5f) * slot - width / 2, size.height - h - width),
                    Size(width, h + width), CornerRadius(width / 2))
            }
        }
        if (set.axis.isNotEmpty()) Box(Modifier.fillMaxWidth()) {
            set.axis.forEach { (index, text) ->
                Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().wrapContentWidth(
                        BiasAlignment.Horizontal(if (values.size <= 1) 0f else index * 2f / values.lastIndex - 1f)))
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
    val levels = rememberStatMorph(remember(heat) {
        val cells = heat.flatten()
        val max = cells.maxOrNull()?.coerceAtLeast(1L) ?: 1L
        cells.map { if (it <= 0) 0f else .2f + .8f * (it.toFloat() / max) }
    }, heat)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(selected?.let { (d, s) -> "星期${days[d]} ${slots[s]}:00–${slots[s].toInt() + 3}:00 · ${formatListeningDuration(heat[d][s])}" } ?: "点选时段查看时长",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                days.forEach { Box(Modifier.height(18.dp), contentAlignment = Alignment.CenterStart) {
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
                    for (d in 0 until 7) for (s in 0 until 8) {
                        // 有记录的格子从 .2 起步，低于它的一段用来和空格子的底色交接。
                        val level = levels[d * 8 + s]
                        val center = Offset((s+.5f)*cw,(d+.5f)*ch)
                        if (level < .2f) drawCircle(empty.copy(alpha = empty.alpha * (1f - level / .2f)),r,center)
                        if (level > 0f) drawCircle(base.copy(alpha = level.coerceAtMost(1f)),r,center)
                    }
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
    StatReorderColumn(items, { it.first }, modifier, spacing = 10.dp) { _, (name, value) ->
        val share = if (total > 0) value.toFloat() / total else 0f
        val length = animateFloatAsState(share, musicMotion(STAT_MOTION_MS), label = "占比条")
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                StatValue("${(share * 100).toInt()}% · ${formatListeningDuration(value)}", alignment = Alignment.TopEnd) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                drawRoundRect(track, size = size, cornerRadius = CornerRadius(size.height / 2))
                val current = length.value
                if (current > 0) drawRoundRect(mark, size = Size((size.width * current).coerceAtLeast(size.height), size.height),
                    cornerRadius = CornerRadius(size.height / 2))
            }
        }
    }
}
