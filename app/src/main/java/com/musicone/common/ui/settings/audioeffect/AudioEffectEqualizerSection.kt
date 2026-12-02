package com.musicone

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 均衡器开关、当前设备与预设：手机放最上方，平板放右栏顶部。 */
@Composable
internal fun AudioEffectSwitchGroup(config: AudioEffectConfig, editor: AudioEffectEditorState) {
    SettingsGroup("设备与预设") {
        AudioEffectDeviceHeader()
        Box(Modifier.animateContentSize(musicMotion(240))) {
            SettingsSwitchRow("均衡器", if (config.enabled) "已开启，调整会实时生效" else "已关闭，之前的调整会留着",
                config.enabled) { on -> AudioEffectStore.update { it.copy(enabled = on) } }
        }
        val presets = AudioEffectPresets.builtIn + AudioEffectStore.userPresets
        SettingsMenuRow("预设", config.presetName ?: "自定义", presets.map { preset ->
            PlaybackSettingsMenuOption(preset.name, preset.name == config.presetName,
                description = if (preset.builtIn) null else "自定义预设") { AudioEffectStore.applyPreset(preset) }
        })
        AudioEffectPresetActions(config, editor)
    }
}

/**
 * 保存／覆盖／重命名／删除：内置预设只能另存。“另存为预设”独占一行；选中自定义预设时，
 * 覆盖、重命名、删除在下一行展开，收起时保留最后的预设名，不挤压原有按钮。
 */
@Composable
private fun AudioEffectPresetActions(config: AudioEffectConfig, editor: AudioEffectEditorState) {
    val selected = AudioEffectStore.userPresets.firstOrNull { it.name == config.presetName }
    // 收起动画期间仍显示最后选中的自定义预设（普通变量，不在组合中写快照状态）。
    val last = remember { arrayOfNulls<AudioEffectPreset>(1) }
    if (selected != null) last[0] = selected
    Column(Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 10.dp)) {
        LibraryActionButton("另存为预设", {
            editor.ask(AudioEffectTextDialog("保存预设", "预设名称", selected?.name.orEmpty(),
                detail = "如果和已有的自定义预设重名，会直接覆盖", confirm = "保存") { name ->
                if (AudioEffectStore.savePreset(name)) null
                else if (name.isBlank()) "请输入名称" else "不能与内置预设同名"
            })
        }, Modifier.fillMaxWidth(), primary = false)
        SettingsReveal(selected != null) {
            val current = last[0] ?: return@SettingsReveal
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryActionButton("覆盖", { AudioEffectStore.savePreset(current.name); editor.message = "已覆盖「${current.name}」" },
                    Modifier.weight(1f), primary = false)
                LibraryActionButton("重命名", {
                    editor.ask(AudioEffectTextDialog("重命名预设", "新名称", current.name, confirm = "保存") { name ->
                        if (AudioEffectStore.renamePreset(current.name, name)) null
                        else if (name.isBlank()) "请输入名称" else "名称已被占用"
                    })
                }, Modifier.weight(1f), primary = false)
                LibraryActionButton("删除", {
                    editor.ask(AudioEffectTextDialog("删除预设", null, detail = "确定删除「${current.name}」吗？正在用的调节会留着，并显示为自定义",
                        confirm = "删除") { AudioEffectStore.deletePreset(current.name); null })
                }, Modifier.weight(1f), primary = false)
            }
        }
    }
}

/** 频响曲线 + 模式切换 + 图形／参数均衡 + 前置增益与防削波。 */
@Composable
internal fun AudioEffectEqualizerPanel(config: AudioEffectConfig, editor: AudioEffectEditorState) {
    // 与右栏一致用设置页分组样式（卡片上方小标题），避免同页两种标题字形。
    SettingsGroup("均衡调节") {
        Column(AudioEffectGroupPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            AudioEffectResponseCurve(config)
            LibrarySectionTabs(if (config.mode == EqualizerMode.GRAPHIC) 0 else 1, listOf("图形均衡", "参数均衡")) { index ->
                AudioEffectStore.update { it.copy(mode = if (index == 0) EqualizerMode.GRAPHIC else EqualizerMode.PARAMETRIC, presetName = null) }
            }
            val contentAlpha by animateFloatAsState(if (config.enabled) 1f else .45f, musicMotion(240), label = "均衡弱化")
            Column(Modifier.graphicsLayer { alpha = contentAlpha }, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // 图形／参数均衡左右切换，复用首页根页签的横移淡入淡出；高度随同一进度过渡。
                AudioEffectModePager(if (config.mode == EqualizerMode.GRAPHIC) 0 else 1, 2) { page ->
                    if (page == 0) AudioEffectGraphicEq(config) else AudioEffectParametricEq(config, editor)
                }
                AudioEffectPreamp(config)
            }
        }
        AudioEffectClipProtection(config)
    }
}

/** 分组卡片内自由排版内容的统一内边距（对齐设置行的左右缩进）。 */
internal val AudioEffectGroupPadding = Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 16.dp)

@Composable
private fun AudioEffectGraphicEq(config: AudioEffectConfig) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            config.graphicGains.forEachIndexed { index, gain ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(formatAudioEffectDb(gain), fontSize = 11.sp, maxLines = 1, textAlign = TextAlign.Center,
                        color = if (gain == 0.0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                    AudioEffectVerticalSlider(gain, AudioEffectSliderScale.GAIN,
                        onChange = { value -> setGraphicGain(index, value) },
                        onReset = { setGraphicGain(index, 0.0) },
                        modifier = Modifier.fillMaxWidth())
                    Text(audioEffectBandLabel(index), fontSize = 11.sp, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text("双击滑块归零", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun setGraphicGain(index: Int, value: Double) = AudioEffectStore.update { config ->
    if (config.graphicGains[index] == value) config
    else config.copy(graphicGains = config.graphicGains.toMutableList().also { it[index] = value }, presetName = null)
}

@Composable
private fun AudioEffectPreamp(config: AudioEffectConfig) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        AudioEffectValueLabel("前置增益", "${formatAudioEffectDb(config.preampDb)} dB",
            titleStyle = MaterialTheme.typography.titleMedium)
        AudioEffectHorizontalSlider(config.preampDb, AudioEffectSliderScale.PREAMP,
            onChange = { value -> AudioEffectStore.update { it.copy(preampDb = value, presetName = null) } },
            onReset = { AudioEffectStore.update { it.copy(preampDb = 0.0, presetName = null) } })
    }
}

/** 自动防削波开关作为分组里的独立设置行。 */
@Composable
private fun AudioEffectClipProtection(config: AudioEffectConfig) {
    Box(Modifier.animateContentSize(musicMotion(240))) {
        val headroom = config.autoHeadroomDb()
        SettingsSwitchRow("自动防破音", when {
            !config.clipProtection -> "关掉后，把声音拉太高可能会破音、发刺"
            headroom >= 0.05 -> "已自动降低 ${formatAudioEffectDb(headroom).removePrefix("+")} dB${if (config.preampDb > 0) "，并用防破音保护压住多余音量" else ""}"
            config.preampDb > 0 -> "已开启防破音保护，避免声音过大失真"
            else -> "把某段声音拉高时，自动压低总音量来防止破音"
        }, config.clipProtection) { on -> AudioEffectStore.update { it.copy(clipProtection = on) } }
    }
}

/** 标题 + 右侧数值；点数值可精确输入。 */
@Composable
internal fun AudioEffectValueLabel(title: String, value: String, modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleSmall, onValueClick: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = titleStyle, modifier = Modifier.weight(1f))
        val valueModifier = if (onValueClick != null) Modifier.clickable(onClick = onValueClick).padding(start = 8.dp)
            else Modifier.padding(start = 8.dp)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = valueModifier)
    }
}

/** 频段名列宽，分频平衡与参数均衡共用。 */
internal val AudioEffectLabelWidth = Modifier.width(44.dp)
