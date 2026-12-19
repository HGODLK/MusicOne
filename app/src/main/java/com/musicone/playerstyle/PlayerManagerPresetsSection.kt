package com.musicone.playerstyle

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.LocalPlaybackSettingsMenu
import com.musicone.PlaybackSettingsMenuOption
import com.musicone.SettingsGroup
import com.musicone.SettingsRowInset
import com.musicone.playerstyle.draft.PlayerPresetSignal
import com.musicone.playerstyle.draft.draftExportFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 播放器管理页内的预设库：没有预设时隐藏，只提供导出与删除；引用预设交给 Mio 或作者在清单里完成。 */
@Composable
internal fun PlayerManagerPresetsSection(onNotice: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by PlayerPresetSignal.revision.collectAsStateWithLifecycle()
    var presets by remember { mutableStateOf(emptyList<JSONObject>()) }
    var exporting by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(revision) { presets = withContext(Dispatchers.IO) { MscsPresetStore(context).list() } }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val item = exporting
        exporting = null
        if (uri == null || item == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val pack = MscsPresetStore(context).load(item.optString("id")) ?: error("预设已不存在")
                    (context.contentResolver.openOutputStream(uri) ?: error("无法写入目标文件")).use { MscsArchive.write(pack, it) }
                }
                onNotice("已导出预设「${item.optString("name")}」", false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onNotice(error.message?.takeIf { it.isNotBlank() } ?: "导出预设失败", true)
            }
        }
    }
    if (presets.isEmpty()) return
    SettingsGroup("预设库") {
        presets.forEach { preset ->
            key(preset.optString("id")) {
                PresetRow(preset,
                    onExport = {
                        exporting = preset
                        exporter.launch(draftExportFileName(preset.optString("name")))
                    },
                    onDelete = {
                        scope.launch {
                            withContext(Dispatchers.IO) { MscsPresetStore(context).delete(preset.optString("id")) }
                            PlayerPresetSignal.bump()
                            onNotice("已删除预设「${preset.optString("name")}」，已引用它的播放器不受影响", false)
                        }
                    })
            }
        }
    }
}

@Composable
private fun PresetRow(preset: JSONObject, onExport: () -> Unit, onDelete: () -> Unit) {
    val menu = LocalPlaybackSettingsMenu.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val name = preset.optString("name")
    val count = preset.optJSONObject("components")?.length() ?: 0
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = SettingsRowInset, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(preset.optString("version").takeIf { it.isNotBlank() }?.let { "v$it" }, "$count 个组件",
                preset.optString("description").takeIf { it.isNotBlank() }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(modifier = Modifier.onGloballyPositioned { origin = it.boundsInRoot().center }, onClick = {
            menu?.open(name, origin, listOf(
                PlaybackSettingsMenuOption("导出 .mscs 文件", false, select = onExport),
                PlaybackSettingsMenuOption("删除预设", false, destructive = true, select = onDelete)))
        }) { Icon(Icons.Default.MoreHoriz, contentDescription = "${name}更多操作") }
    }
}
