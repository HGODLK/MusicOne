package com.musicone

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 顶部的当前设备标识：说明这套参数存在哪里。 */
@Composable
internal fun AudioEffectDeviceHeader() {
    val device = AudioEffectStore.device
    val eligible by AudioEffectRuntime.outputEligible.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 12.dp)) {
        Text("当前设备", style = MaterialTheme.typography.titleMedium)
        Text(if (AudioEffectStore.perDevice) "${device.label} · 会单独记住这个设备的设置" else "${device.label} · 所有设备都共用同一套",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp).animateContentSize(musicMotion(240)))
        // 杜比／多声道提示展开收起，不顶跳下方内容。
        SettingsReveal(AudioEffectStore.config.processing && !eligible) {
            Text("这首歌是杜比或多声道，会跳过音效直接原样播放", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** 分设备记忆的开关与已保存设备列表。 */
@Composable
internal fun AudioEffectDeviceManagement(editor: AudioEffectEditorState) {
    SettingsGroup("记住不同设备") {
        Box(Modifier.animateContentSize(musicMotion(240))) {
            SettingsSwitchRow("按设备单独记住设置", if (AudioEffectStore.perDevice) "换耳机、连蓝牙或插 USB 时，自动切回上次调好的声音"
                else "关掉后，所有设备都用同一套设置", AudioEffectStore.perDevice, AudioEffectStore::changePerDevice)
        }
        val records = AudioEffectStore.devices.values.sortedBy { it.label }
        SettingsReveal(records.isEmpty()) {
            Text("还没有存过设备，新连上的设备默认关掉音效", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = SettingsRowInset, vertical = 14.dp))
        }
        // 清除或新增设备时该行展开／收起。
        AudioEffectAnimatedItems(records, { it.key }) { record, _ ->
            Row(Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(record.label + if (record.key == AudioEffectStore.device.key) "（当前）" else "",
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(record.config.audioEffectSummary(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                LibraryActionButton("清除", {
                    editor.ask(AudioEffectTextDialog("清除设备设置", null, detail = "要清除「${record.label}」的音效设置吗？之后这个设备会恢复默认关闭。",
                        confirm = "清除") { AudioEffectStore.clearDevice(record.key); null })
                }, primary = false)
            }
        }
    }
}
