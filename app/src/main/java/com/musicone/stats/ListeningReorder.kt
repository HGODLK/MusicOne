package com.musicone.stats

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musicone.musicMotion
import kotlin.math.roundToInt

/** 重名的项加上序号，保证每行的身份唯一。 */
internal fun statUniqueKeys(keys: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return keys.map { key ->
        val count = seen.merge(key, 1, Int::plus) ?: 1
        if (count == 1) key else "$key\u0001$count"
    }
}

/** 一次名次变化；animated 为假表示首次出现，直接到位。 */
@Stable
internal class StatReorderPass(val animated: Boolean) {
    var progress by mutableFloatStateOf(if (animated) 0f else 1f)
    var heightShift = 0f
    var measured = false
}

/** 一行的位移与透明度。换下一次变化时，以画面上的当前位置为新起点。 */
internal class StatRowSlot {
    private var pass: StatReorderPass? = null
    private var target = 0f
    private var shift = 0f
    private var alphaFrom = 1f
    private var present = true
    val movingUp get() = shift > 0f

    /** next 为空表示这一行正在离开，停在当前位置淡出。 */
    fun place(current: StatReorderPass, next: Float?) {
        if (pass !== current) {
            val fresh = pass == null
            val y = if (fresh) next ?: 0f else target + offset()
            alphaFrom = if (fresh) { if (current.animated) 0f else 1f } else alpha()
            pass = current
            present = next != null
            target = next ?: y
            shift = y - target
        } else if (next != null) target = next
    }

    fun restingY() = target.roundToInt()

    fun offset(): Float = shift * (1f - (pass?.progress ?: 1f))

    fun alpha(): Float {
        val progress = pass?.progress ?: 1f
        return if (present) alphaFrom + (1f - alphaFrom) * ((progress - .3f) / .7f).coerceIn(0f, 1f)
        else alphaFrom * (1f - progress / .7f).coerceIn(0f, 1f)
    }
}

private data class StatRow<T>(val key: String, val index: Int, val item: T)

private class StatReorderState<T> {
    val slots = HashMap<String, StatRowSlot>()
    var pass: StatReorderPass? = null
    var rows: List<StatRow<T>> = emptyList()
    var leaving by mutableStateOf<List<StatRow<T>>>(emptyList())
    var height = 0f
}

/**
 * 名次会变的纵向列表：同一项滑到新位置，新来的淡入，离开的原地淡出，总高度一起过渡。
 * 行内自己的高度变化（如展开详情）照常跟随排版，不额外加位移。
 */
@Composable
internal fun <T> StatReorderColumn(items: List<T>, key: (T) -> String, modifier: Modifier = Modifier, spacing: Dp = 0.dp,
    row: @Composable (Int, T) -> Unit) {
    val keys = statUniqueKeys(items.map(key))
    val rows = items.mapIndexed { index, item -> StatRow(keys[index], index, item) }
    val state = remember { StatReorderState<T>() }
    val pass = remember(keys) {
        val previous = state.pass
        if (previous != null) {
            val stay = keys.toSet()
            state.leaving = Snapshot.withoutReadObservation {
                (state.rows + state.leaving).filter { it.key !in stay && (state.slots[it.key]?.alpha() ?: 0f) > .01f }
            }
        }
        StatReorderPass(previous != null).also { state.pass = it }
    }
    SideEffect { state.rows = rows }
    LaunchedEffect(pass) {
        if (pass.animated) animate(0f, 1f, animationSpec = musicMotion(STAT_MOTION_MS)) { value, _ -> pass.progress = value }
        state.leaving = emptyList()
        state.slots.keys.retainAll(keys.toSet())
    }
    val shown = rows + state.leaving
    val paper = MaterialTheme.colorScheme.background
    Layout(modifier = modifier.clipVertically(), content = {
        // 底色用于交错经过时盖住下面那一行，避免文字叠在一起。
        shown.forEach { entry -> key(entry.key) { Box(Modifier.background(paper)) { row(entry.index, entry.item) } } }
    }) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val natural = placeables.take(rows.size).sumOf { it.height } + gap * (rows.size - 1).coerceAtLeast(0)
        if (!pass.measured) {
            pass.measured = true
            pass.heightShift = if (pass.animated) state.height - natural else 0f
        }
        val height = if (pass.heightShift == 0f) natural.toFloat() else natural + pass.heightShift * (1f - pass.progress)
        state.height = height
        layout(placeables.maxOfOrNull { it.width } ?: constraints.minWidth, height.roundToInt().coerceAtLeast(0)) {
            var y = 0
            placeables.forEachIndexed { index, placeable ->
                val present = index < rows.size
                val slot = state.slots.getOrPut(shown[index].key) { StatRowSlot() }
                Snapshot.withoutReadObservation { slot.place(pass, if (present) y.toFloat() else null) }
                placeable.placeWithLayer(0, if (present) y else slot.restingY(), if (slot.movingUp) 1f else 0f) {
                    translationY = slot.offset()
                    alpha = slot.alpha()
                }
                if (present) y += placeable.height + gap
            }
        }
    }
}
