package com.musicone.playerstyle

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.musicone.SettingsEntryRow
import com.musicone.SettingsRowInset
import com.musicone.musicMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 颜色的三个分量；灰色和黑色也保留原来的色相，拖回来时不会突然变红。 */
internal data class MscsHsv(val hue: Float, val saturation: Float, val value: Float) {
    fun color(): Color = Color.hsv(hue.coerceIn(0f, 360f), saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
    fun hex(): String = String.format(Locale.US, "#%06X", color().toArgb() and 0xFFFFFF)
}

internal fun mscsHsv(color: Color): MscsHsv {
    val max = maxOf(color.red, color.green, color.blue)
    val min = minOf(color.red, color.green, color.blue)
    val span = max - min
    val hue = when {
        span <= 0f -> 0f
        max == color.red -> 60f * (((color.green - color.blue) / span) % 6f)
        max == color.green -> 60f * ((color.blue - color.red) / span + 2f)
        else -> 60f * ((color.red - color.green) / span + 4f)
    }
    return MscsHsv((hue + 360f) % 360f, if (max <= 0f) 0f else span / max, max)
}

/** 颜色：点开就地展开色相、饱和度、明度三条滑条，边拖边生效。 */
@Composable
internal fun MscsColorRow(definition: MscsSettingDefinition, value: String, onChange: (Any) -> Unit) {
    val stored = parseMscsColor(value, emptyMap()) ?: Color.White
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(mscsHsv(stored)) }
    // 外部改了颜色（恢复默认、另一处设置）时跟上；自己写回来的同一个颜色不重新换算，保住色相。
    if (editing.hex() != String.format(Locale.US, "#%06X", stored.toArgb() and 0xFFFFFF)) editing = mscsHsv(stored)
    fun update(next: MscsHsv) { editing = next; onChange(next.hex()) }
    Column {
        SettingsEntryRow(definition.label, "", trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(editing.hex(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.size(26.dp).clip(CircleShape).background(editing.color())
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .5f), CircleShape))
            }
        }) { expanded = !expanded }
        AnimatedVisibility(expanded, enter = expandVertically(musicMotion(280)) + fadeIn(musicMotion(220)),
            exit = shrinkVertically(musicMotion(240)) + fadeOut(musicMotion(160))) {
            Column(Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset), horizontalAlignment = Alignment.End) {
                val hue = editing.hue
                MscsGradientSlider("色相", hue / 360f, (0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }) { update(editing.copy(hue = it * 360f)) }
                MscsGradientSlider("饱和度", editing.saturation, listOf(Color.hsv(hue, 0f, editing.value.coerceAtLeast(.3f)),
                    Color.hsv(hue, 1f, editing.value.coerceAtLeast(.3f)))) { update(editing.copy(saturation = it)) }
                MscsGradientSlider("明度", editing.value, listOf(Color.Black, Color.hsv(hue, editing.saturation, 1f))) { update(editing.copy(value = it)) }
                TextButton(onClick = { onChange(definition.defaultValue) }) { Text("恢复默认") }
            }
        }
    }
}

@Composable
private fun MscsGradientSlider(label: String, value: Float, colors: List<Color>, onChange: (Float) -> Unit) {
    val latest by rememberUpdatedState(onChange)
    Canvas(Modifier.fillMaxWidth().height(44.dp).semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
        setProgress { latest(it.coerceIn(0f, 1f)); true }
    }.pointerInput(Unit) {
        fun report(x: Float) {
            val inset = 12.dp.toPx()
            latest(((x - inset) / (size.width - inset * 2).coerceAtLeast(1f)).coerceIn(0f, 1f))
        }
        awaitEachGesture {
            val down = awaitFirstDown()
            // 竖着划是在翻页，只有点按和横向拖动才改颜色。
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
            if (drag == null) {
                val up = currentEvent.changes.firstOrNull { it.id == down.id }
                if (up != null && !up.pressed && !up.isConsumed) report(up.position.x)
                return@awaitEachGesture
            }
            report(drag.position.x)
            horizontalDrag(drag.id) { change -> change.consume(); report(change.position.x) }
        }
    }) {
        val inset = 12.dp.toPx()
        val thickness = 12.dp.toPx()
        drawRoundRect(Brush.horizontalGradient(colors, startX = inset, endX = size.width - inset),
            Offset(inset - thickness / 2f, (size.height - thickness) / 2f),
            androidx.compose.ui.geometry.Size(size.width - inset * 2f + thickness, thickness), CornerRadius(thickness / 2f))
        val center = Offset(inset + (size.width - inset * 2f) * value.coerceIn(0f, 1f), size.height / 2f)
        drawCircle(Color.White, 11.dp.toPx(), center)
        drawCircle(Color.Black.copy(alpha = .28f), 11.dp.toPx(), center, style = Stroke(1.dp.toPx()))
    }
}

/** 图片：从系统相册选，存一份到应用内；恢复默认后用播放器自带的图。 */
@Composable
internal fun MscsImageRow(styleKey: String, definition: MscsSettingDefinition, value: String, onChange: (Any) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onChange)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val saved = saveMscsUserImage(context.applicationContext, styleKey, uri)
            if (saved != null) latest(saved) else Toast.makeText(context, "这张图片无法读取", Toast.LENGTH_SHORT).show()
        }
    }
    val chosen = value.startsWith(MSCS_USER_IMAGE)
    val preview by produceState<ImageBitmap?>(null, value) {
        this.value = if (!chosen) null else withContext(Dispatchers.IO) { mscsUserImagePreview(context, styleKey, value)?.asImageBitmap() }
    }
    SettingsEntryRow(definition.label, "", trailing = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (chosen) TextButton(onClick = { onChange(definition.defaultValue) }) { Text("恢复默认") }
            val shown = preview
            if (chosen && shown != null) Image(shown, null, Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            else Text("选择图片 ›", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
    }) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}
