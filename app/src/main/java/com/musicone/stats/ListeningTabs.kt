package com.musicone.stats

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.musicone.musicMotion
import kotlin.math.abs

/** 底块在第 position 个标签处的范围；小数位置在相邻两个标签之间插值。 */
internal fun statTabBounds(bounds: List<Rect>, position: Float): Rect {
    if (bounds.isEmpty()) return Rect.Zero
    val at = position.coerceIn(0f, bounds.lastIndex.toFloat())
    val index = at.toInt()
    return androidx.compose.ui.geometry.lerp(bounds[index], bounds[minOf(index + 1, bounds.lastIndex)], at - index)
}

/** 一排标签共用一个底块，切换时底块滑过去，文字颜色随底块覆盖程度变化。fill 时各标签平分整行。 */
@Composable
internal fun <T> StatTabs(items: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier,
    fill: Boolean = false, select: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bounds = remember(items) { mutableStateListOf<Rect>().apply { repeat(items.size) { add(Rect.Zero) } } }
    val position = animateFloatAsState(items.indexOf(selected).coerceAtLeast(0).toFloat(), musicMotion(280), label = "统计标签")
    val text = LocalTextStyle.current.merge(TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium))
    Row(modifier.selectableGroup().drawBehind {
        val block = statTabBounds(bounds, position.value)
        val inset = 4.dp.toPx()
        val height = block.height - inset * 2
        if (height > 0) drawRoundRect(scheme.onSurface, Offset(block.left, block.top + inset),
            Size(block.width, height), CornerRadius(height / 2))
    }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { index, item ->
            Box((if (fill) Modifier.weight(1f) else Modifier)
                .onPlaced { bounds[index] = Rect(it.positionInParent(), it.size.toSize()) }
                .heightIn(min = 44.dp).clip(CircleShape)
                .selectable(item == selected, role = Role.Tab, onClick = { select(item) })
                .padding(horizontal = 10.dp, vertical = 11.dp), contentAlignment = Alignment.Center) {
                BasicText(label(item), style = text, maxLines = 1, color = ColorProducer {
                    lerp(scheme.onSurfaceVariant, scheme.surface, (1f - abs(position.value - index)).coerceIn(0f, 1f))
                })
            }
        }
    }
}
