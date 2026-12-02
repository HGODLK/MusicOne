package com.musicone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** 参数均衡：自由增删、启用／停用频段，逐段编辑类型、频率、增益与 Q；点数值可精确输入。 */
@Composable
internal fun AudioEffectParametricEq(config: AudioEffectConfig, editor: AudioEffectEditorState) {
    // 间距放进各项内部：增删频段时间距随展开／收起一起过渡，不在开始或结束时跳一下。
    Column {
        SettingsReveal(config.parametricBands.isEmpty()) {
            Text("还没有频段，点下面加一个，或者直接导入", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp))
        }
        AudioEffectAnimatedItems(config.parametricBands, { it.id }) { band, index ->
            Box(Modifier.padding(bottom = 10.dp)) { ParametricBandCard(index, band, editor) }
        }
        LibraryActionButton(if (config.parametricBands.size >= AudioEffectMaxParametricBands) "最多只能加 $AudioEffectMaxParametricBands 个频段" else "添加频段",
            {
                AudioEffectStore.update { it.copy(parametricBands = it.parametricBands + ParametricBand(System.nanoTime()), presetName = null) }
            }, Modifier.fillMaxWidth(), enabled = config.parametricBands.size < AudioEffectMaxParametricBands, primary = false)
    }
}

@Composable
private fun ParametricBandCard(index: Int, band: ParametricBand, editor: AudioEffectEditorState) {
    val menu = LocalPlaybackSettingsMenu.current
    var typeBounds by remember { mutableStateOf(Rect.Zero) }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MusicOneSettingsSwitch(band.enabled, Modifier.clickable { updateBand(band.id) { it.copy(enabled = !it.enabled) } })
                Text("频段 ${index + 1}", style = MaterialTheme.typography.titleSmall)
                Text("${band.type.label} ›", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.onGloballyPositioned { typeBounds = it.boundsInRoot() }.clickable(enabled = menu != null) {
                        menu?.open("滤波器类型", typeBounds.center, ParametricFilterType.entries.map { type ->
                            PlaybackSettingsMenuOption(type.label, type == band.type) { updateBand(band.id) { it.copy(type = type) } }
                        })
                    })
                Text("删除", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).clickable {
                        AudioEffectStore.update { config ->
                            config.copy(parametricBands = config.parametricBands.filterNot { it.id == band.id }, presetName = null)
                        }
                    }, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
            Column(Modifier.alpha(if (band.enabled) 1f else .45f)) {
                AudioEffectValueLabel("频率", formatAudioEffectFrequency(band.frequency)) {
                    editor.ask(numberDialog("中心频率（Hz）", band.frequency, ParametricBand.MIN_FREQUENCY, ParametricBand.MAX_FREQUENCY, 0) { v ->
                        updateBand(band.id) { it.copy(frequency = v) }
                    })
                }
                AudioEffectHorizontalSlider(band.frequency, AudioEffectSliderScale.PEQ_FREQUENCY, bipolar = false,
                    onChange = { v -> updateBand(band.id) { it.copy(frequency = roundFrequency(v)) } },
                    onReset = { updateBand(band.id) { it.copy(frequency = 1000.0) } })
                // 切到低通／高通等无增益类型时，增益行收起而不是直接消失。
                SettingsReveal(band.type.hasGain) {
                    AudioEffectValueLabel("增益", "${formatAudioEffectDb(band.gainDb)} dB") {
                        editor.ask(numberDialog("增益（dB）", band.gainDb, -ParametricBand.MAX_GAIN, ParametricBand.MAX_GAIN, 1) { v ->
                            updateBand(band.id) { it.copy(gainDb = v) }
                        })
                    }
                    AudioEffectHorizontalSlider(band.gainDb, AudioEffectSliderScale.PEQ_GAIN,
                        onChange = { v -> updateBand(band.id) { it.copy(gainDb = v) } },
                        onReset = { updateBand(band.id) { it.copy(gainDb = 0.0) } })
                }
                AudioEffectValueLabel("Q", String.format(Locale.US, "%.2f", band.q)) {
                    editor.ask(numberDialog("Q 值", band.q, ParametricBand.MIN_Q, ParametricBand.MAX_Q, 2) { v ->
                        updateBand(band.id) { it.copy(q = v) }
                    })
                }
                AudioEffectHorizontalSlider(band.q, AudioEffectSliderScale.PEQ_Q, bipolar = false,
                    onChange = { v -> updateBand(band.id) { it.copy(q = Math.round(v * 100) / 100.0) } },
                    onReset = { updateBand(band.id) { it.copy(q = 1.0) } })
            }
        }
    }
}

private fun updateBand(id: Long, transform: (ParametricBand) -> ParametricBand) = AudioEffectStore.update { config ->
    config.copy(parametricBands = config.parametricBands.map { if (it.id == id) transform(it) else it }, presetName = null)
}

/** 频率按量级取整：100Hz 以下到 1Hz，1kHz 以下到 5Hz，以上到 10Hz。 */
private fun roundFrequency(hz: Double): Double {
    val step = when { hz < 100 -> 1.0; hz < 1000 -> 5.0; else -> 10.0 }
    return Math.round(hz / step) * step
}

private fun numberDialog(title: String, current: Double, min: Double, max: Double, digits: Int, apply: (Double) -> Unit) =
    AudioEffectTextDialog(title, "范围 ${format(min, digits)} ～ ${format(max, digits)}", format(current, digits), confirm = "确定") { text ->
        val value = text.trim().toDoubleOrNull() ?: return@AudioEffectTextDialog "请输入数字"
        if (value < min || value > max) return@AudioEffectTextDialog "超出范围"
        apply(value)
        null
    }

private fun format(value: Double, digits: Int) = String.format(Locale.US, "%.${digits}f", value)
