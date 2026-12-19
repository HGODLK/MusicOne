package com.musicone.playerstyle

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.LibraryActionRow
import com.musicone.LocalPlaybackSettingsMenu
import com.musicone.PlaybackSettingsMenuOption
import com.musicone.SettingsGroup
import com.musicone.SettingsRowInset
import com.musicone.playerstyle.draft.PlayerDraftStoreSignal
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.checkDraft
import com.musicone.playerstyle.draft.draftExportFileName
import com.musicone.playerstyle.draft.draftForms
import com.musicone.playerstyle.draft.exportPlayerDraftToUri
import com.musicone.playerstyle.draft.installPlayerDraft
import com.musicone.playerstyle.draft.playerSlotDisplayName
import com.musicone.playerstyle.draft.savePresetDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class PlayerManagerDraftItem(
    val id: String,
    val title: String,
    val forms: Set<String>,
    val checkOk: Boolean,
    val errorCount: Int,
    /** 预设草稿：不能试用或当播放器导入，只能存进预设库或导出。 */
    val preset: Boolean = false,
    val componentCount: Int = 0,
)

private data class DraftWorkspaceSnapshot(
    val items: List<PlayerManagerDraftItem> = emptyList(),
    val usedBytes: Long = 0L,
)

/** 播放器管理页内的 Mio 草稿区：无草稿时自动隐藏，支持试用、导入启用、导出 .mscs 与删除。 */
@Composable
internal fun PlayerManagerDraftsSection(
    slot: String,
    onTrialDraft: (String) -> Unit,
    onRequestDelete: (PlayerManagerDraftItem) -> Unit,
    onNotice: (String, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by PlayerDraftStoreSignal.revision.collectAsStateWithLifecycle()
    var snapshot by remember { mutableStateOf(DraftWorkspaceSnapshot()) }
    var busyDraftId by remember { mutableStateOf<String?>(null) }
    var exportingItem by remember { mutableStateOf<PlayerManagerDraftItem?>(null) }

    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val item = exportingItem
        exportingItem = null
        if (uri == null || item == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyDraftId = item.id
            try {
                val title = exportPlayerDraftToUri(context, item.id, uri)
                onNotice("已导出「$title」(.mscs)", false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onNotice(error.message?.takeIf { it.isNotBlank() } ?: "导出草稿失败", true)
            } finally {
                busyDraftId = null
            }
        }
    }

    LaunchedEffect(revision) {
        snapshot = withContext(Dispatchers.IO) {
            val workspace = PlayerWorkspace.get(context)
            val list = workspace.list().map { draft ->
                val check = checkDraft(workspace.pack(draft))
                PlayerManagerDraftItem(
                    id = draft.id,
                    title = draft.title.ifBlank { draft.id },
                    forms = draftForms(draft.manifest).toSet(),
                    checkOk = check.errors.isEmpty(),
                    errorCount = check.errors.size,
                    preset = isMscsPreset(draft.manifest),
                    componentCount = draft.manifest.optJSONObject("components")?.length() ?: 0,
                )
            }
            DraftWorkspaceSnapshot(list, workspace.usedBytes())
        }
    }

    if (snapshot.items.isEmpty()) return

    val usedMb = String.format(Locale.ROOT, "%.1f", snapshot.usedBytes / 1_048_576.0)
    val limitMb = PlayerWorkspace.LIMIT_BYTES shr 20

    SettingsGroup("Mio 播放器草稿（$usedMb / $limitMb MB）") {
        snapshot.items.forEach { item ->
            key(item.id) {
                PlayerManagerDraftRow(
                    item = item,
                    slot = slot,
                    busy = busyDraftId == item.id,
                    onTrial = {
                        if (item.checkOk) onTrialDraft(item.id)
                        else onNotice("草稿「${item.title}」还有 ${item.errorCount} 处错误，请在 Mio 中修复后再试玩", true)
                    },
                    onInstall = { applyToSlot ->
                        if (busyDraftId != null) return@PlayerManagerDraftRow
                        scope.launch {
                            busyDraftId = item.id
                            try {
                                val targetSlots = if (applyToSlot) listOf(slot) else emptyList()
                                val result = installPlayerDraft(context, item.id, overwrite = true, slots = targetSlots)
                                val tip = if (applyToSlot) {
                                    "已导入「${result.title}」并设为${playerSlotDisplayName(slot)}播放页"
                                } else {
                                    "已导入「${result.title}」到已导入列表"
                                }
                                onNotice(tip, false)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                onNotice(error.message?.takeIf { it.isNotBlank() } ?: "导入草稿失败", true)
                            } finally {
                                busyDraftId = null
                            }
                        }
                    },
                    onExport = {
                        if (busyDraftId != null) return@PlayerManagerDraftRow
                        if (!item.checkOk) {
                            onNotice("草稿还有 ${item.errorCount} 处错误，修复通过后才能导出", true)
                            return@PlayerManagerDraftRow
                        }
                        exportingItem = item
                        exporter.launch(draftExportFileName(item.title))
                    },
                    onRequestDelete = { onRequestDelete(item) },
                    onSavePreset = {
                        if (busyDraftId != null) return@PlayerManagerDraftRow
                        scope.launch {
                            busyDraftId = item.id
                            try {
                                onNotice("已保存预设「${savePresetDraft(context, item.id)}」到预设库", false)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                onNotice(error.message?.takeIf { it.isNotBlank() } ?: "保存预设失败", true)
                            } finally {
                                busyDraftId = null
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PlayerManagerDraftRow(
    item: PlayerManagerDraftItem,
    slot: String,
    busy: Boolean,
    onTrial: () -> Unit,
    onInstall: (applyToSlot: Boolean) -> Unit,
    onExport: () -> Unit,
    onRequestDelete: () -> Unit,
    onSavePreset: () -> Unit,
) {
    val menu = LocalPlaybackSettingsMenu.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val supportsSlot = playerSupports(item.forms, slot)
    val subtitle = buildString {
        append(if (item.preset) "预设 · ${item.componentCount} 个组件" else playerStyleFormsLabel(item.forms))
        append(" · ")
        append(if (item.checkOk) "检查通过" else "${item.errorCount} 处待修复")
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = !busy, onClick = if (item.preset) onSavePreset else onTrial)
            .padding(horizontal = SettingsRowInset, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (item.checkOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
        }
        if (busy) {
            CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
        } else {
            if (item.checkOk && !item.preset) {
                IconButton(onClick = onTrial) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "试用「${item.title}」")
                }
            }
            IconButton(
                modifier = Modifier.onGloballyPositioned { origin = it.boundsInRoot().center },
                onClick = {
                    val options = buildList {
                        if (item.checkOk && item.preset) {
                            add(PlaybackSettingsMenuOption("保存到预设库", false, select = onSavePreset))
                            add(PlaybackSettingsMenuOption("导出 .mscs 文件", false, select = onExport))
                        } else if (item.checkOk) {
                            add(PlaybackSettingsMenuOption("试用预览", false, select = onTrial))
                            if (supportsSlot) {
                                add(PlaybackSettingsMenuOption("导入并用于${playerSlotDisplayName(slot)}", false) { onInstall(true) })
                            }
                            add(PlaybackSettingsMenuOption("仅导入到播放器管理", false) { onInstall(false) })
                            add(PlaybackSettingsMenuOption("导出 .mscs 文件", false, select = onExport))
                        }
                        add(PlaybackSettingsMenuOption("删除草稿", false, destructive = true, select = onRequestDelete))
                    }
                    menu?.open(item.title, origin, options)
                },
            ) {
                Icon(Icons.Default.MoreHoriz, contentDescription = "${item.title}更多操作")
            }
        }
    }
}

/** Mio 草稿删除确认浮层，复用管理页玻璃外壳与动效。 */
@Composable
internal fun PlayerDraftDeleteOverlay(
    backdrop: GraphicsLayer,
    hostBounds: Rect,
    target: PlayerManagerDraftItem?,
    deleting: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: (PlayerManagerDraftItem) -> Unit,
) {
    var retained by remember { mutableStateOf<PlayerManagerDraftItem?>(null) }
    SideEffect { if (target != null) retained = target }
    PlayerGlassOverlay(target != null, backdrop, hostBounds, onDismiss = onCancel) {
        (target ?: retained)?.let { item ->
            Text(text = "删除草稿「${item.title}」？", style = MaterialTheme.typography.titleLarge)
            Text(
                text = "仅删除 Mio 工作区中的草稿，不会影响已导入的播放器。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (deleting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = "正在删除草稿…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LibraryActionRow(
                    title = "确认删除",
                    subtitle = "删除后无法恢复",
                    onClick = { onConfirm(item) },
                )
                LibraryActionRow(title = "取消", onClick = onCancel)
            }
        }
    }
}
