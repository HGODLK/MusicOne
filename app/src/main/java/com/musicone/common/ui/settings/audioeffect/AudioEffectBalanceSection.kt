package com.musicone

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/** 左右声道：全局平衡、进阶分频段平衡（关闭时保留数值）、合并单声道。 */
@Composable
internal fun AudioEffectBalanceSection(config: AudioEffectConfig) {
    SettingsGroup("左右声道") {
        Column(Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // 标题行固定为按钮高度，“归零”常驻原位只做淡入淡出：出现、消失都不撑高本行，滑条不会上下跳。
            val resetAlpha by animateFloatAsState(if (config.balanceActive) 1f else 0f, musicMotion(200), label = "平衡归零按钮")
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("左右平衡", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(formatAudioEffectBalance(config.balance), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary)
                LibraryActionButton("归零", { setBalance(0.0) },
                    Modifier.padding(start = 10.dp).graphicsLayer { alpha = resetAlpha }, enabled = config.balanceActive,
                    primary = false)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("L", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AudioEffectHorizontalSlider(config.balance, AudioEffectSliderScale.BALANCE,
                    onChange = ::setBalance, onReset = { setBalance(0.0) }, modifier = Modifier.weight(1f))
                Text("R", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("只会调轻另一边，不会强行放大单边；滑到中间附近会自动吸住，双击归零", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsSwitchRow("分频段左右调节（进阶）", "把高中低 10 个频段分开调左右轻重，会和上面的总平衡一起生效",
            config.bandBalanceEnabled) { on -> AudioEffectStore.update { it.copy(bandBalanceEnabled = on) } }
        SettingsReveal(config.bandBalanceEnabled) { AudioEffectBandBalance(config) }
        SettingsSwitchRow("合并为单声道", "先把左右两边混成一路声音，再套用左右平衡", config.mono) { on ->
            AudioEffectStore.update { it.copy(mono = on) }
        }
    }
}

@Composable
private fun AudioEffectBandBalance(config: AudioEffectConfig) {
    Column(Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp)) {
        config.bandBalance.forEachIndexed { index, offset ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(audioEffectBandLabel(index), fontSize = 12.sp, modifier = AudioEffectLabelWidth,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                AudioEffectHorizontalSlider(offset, AudioEffectSliderScale.GAIN,
                    onChange = { value -> setBandBalance(index, value) },
                    onReset = { setBandBalance(index, 0.0) }, modifier = Modifier.weight(1f))
                Text(formatBandOffset(offset), fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.width(64.dp),
                    color = if (abs(offset) < 0.01) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("往左滑会让右边变轻，往右滑会让左边变轻，双击归零", fontSize = 12.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            LibraryActionButton("全部归零", {
                AudioEffectStore.update { it.copy(bandBalance = List(AudioEffectBandCount) { 0.0 }) }
            }, enabled = config.bandBalance.any { abs(it) >= 0.01 }, primary = false)
        }
    }
}

private fun setBalance(value: Double) = AudioEffectStore.update { it.copy(balance = value) }

private fun setBandBalance(index: Int, value: Double) = AudioEffectStore.update { config ->
    if (config.bandBalance[index] == value) config
    else config.copy(bandBalance = config.bandBalance.toMutableList().also { it[index] = value })
}

/** 分频偏移文字：居中 / 左 2dB / 右 1.5dB。 */
private fun formatBandOffset(offset: Double): String = when {
    abs(offset) < 0.01 -> "居中"
    else -> "${if (offset < 0) "左" else "右"} ${formatAudioEffectDb(abs(offset)).removePrefix("+")}dB"
}
