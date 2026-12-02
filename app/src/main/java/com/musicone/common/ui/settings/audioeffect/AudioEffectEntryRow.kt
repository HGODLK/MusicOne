package com.musicone

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** 设置 → 播放 → 音频输出里的唯一入口，副标题摘要当前状态。 */
@Composable
internal fun AudioEffectEntryRow(onOpen: () -> Unit) {
    val context = LocalContext.current
    remember { AudioEffectStore.initialize(context); true }
    SettingsEntryRow("均衡器与声道", AudioEffectStore.config.audioEffectSummary(), trailing = {
        Text(" ›", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }, onClick = onOpen)
}

/** 摘要：关闭 / 人声清晰 · 左偏 10% · 分频平衡 · 单声道。 */
internal fun AudioEffectConfig.audioEffectSummary(): String {
    val parts = ArrayList<String>()
    if (equalizerActive) parts += presetName ?: if (mode == EqualizerMode.PARAMETRIC) "参数均衡" else "自定义均衡"
    if (balanceActive) parts += "${if (balance < 0) "左偏" else "右偏"} ${(abs(balance) * 100).roundToInt()}%"
    if (bandBalanceActive) parts += "分频平衡"
    if (mono) parts += "单声道"
    return parts.joinToString(" · ").ifEmpty { "关闭" }
}

/** 音效确实在改写输出（配置非中性且当前格式可处理），状态描述据此加“非 Bit-Perfect”提示。 */
@Composable
internal fun rememberAudioEffectProcessing(): Boolean {
    val eligible by AudioEffectRuntime.outputEligible.collectAsState()
    return AudioEffectStore.config.processing && eligible
}

internal fun withAudioEffectNote(description: String, processing: Boolean): String =
    if (processing) "$description · $AudioEffectNonBitPerfectLabel" else description
