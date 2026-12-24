package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
private fun ArchiveChoice(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, enabled = enabled)
        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun ArchiveExportChoices(ui: MusicLibraryUiController) {
    var options by remember { mutableStateOf(ArchiveOptions()) }
    Text("导出音乐库", style = MaterialTheme.typography.titleLarge)
    Text("包含歌单、歌曲资料、封面、歌词和音乐偏好。", style = MaterialTheme.typography.bodySmall)
    ArchiveChoice("本地音频", options.audio) { options = options.copy(audio = it) }
    ArchiveChoice("听歌记录与回顾", options.listening) { options = options.copy(listening = it) }
    ArchiveChoice("自定义播放器（MSCS）", options.players) { options = options.copy(players = it) }
    HorizontalDivider()
    ArchiveChoice("直接写入，省去临时副本", options.direct) { options = options.copy(direct = it) }
    Text("MusicOne 不会删除原音乐文件，随时可以再次导出。MSCO 是可直接解压的 ZIP 压缩包。", style = MaterialTheme.typography.bodySmall)
    LibraryActionRow("选择保存位置") { ui.exportDialog = false; ui.exportArchive(options) }
}

@Composable
internal fun ArchiveImportChoices(ui: MusicLibraryUiController, preview: MusicArchivePreview) {
    val extras = listOfNotNull(
        "听歌记录与回顾".takeIf { preview.manifest.optBoolean("listening") },
        "MSCS 播放器".takeIf { preview.manifest.optBoolean("players") }
    )
    if (extras.isNotEmpty()) Text("一并导入" + extras.joinToString("、") + "，同 ID 内容保留本机版本。", style = MaterialTheme.typography.bodySmall)
    if (preview.containsAudio) ArchiveChoice("存入应用时复用已有音频", ui.reuseAudio, !ui.busy) { ui.reuseAudio = it }
    ArchiveChoice("合并成功后删除所选 MSCO 原包", ui.deleteArchive, !ui.busy) { ui.deleteArchive = it }
    Text(if (ui.deleteArchive) "仅删除所选压缩包，无法撤销。合并后不会保留冲突项的归档版本。"
        else "MusicOne 不会删除原文件。音乐库可随时导出，MSCO 可以直接解压。", style = MaterialTheme.typography.bodySmall)
}
