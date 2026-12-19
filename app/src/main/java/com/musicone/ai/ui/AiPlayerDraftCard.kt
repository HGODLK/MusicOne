package com.musicone

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musicone.playerstyle.draft.currentDevicePlayerSlot
import com.musicone.playerstyle.draft.draftExportFileName
import com.musicone.playerstyle.draft.exportPlayerDraftToUri
import com.musicone.playerstyle.draft.installPlayerDraft
import com.musicone.playerstyle.draft.playerFormDisplayName
import com.musicone.playerstyle.draft.playerSlotDisplayName
import kotlinx.coroutines.launch

/** 聊天消息下方的播放器草稿卡片：中性底色与克制按钮映衬主题色，提供试用、导入与导出。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiPlayerDraftCard(
    card: AiPlayerDraftCardUi,
    onPreviewImage: (String) -> Unit,
    onTrialDraft: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    var busy by remember { mutableStateOf(false) }
    var statusText by remember(card.draftId) { mutableStateOf<String?>(null) }
    var choosingInstall by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val title = exportPlayerDraftToUri(context, card.draftId, uri)
                statusText = "已导出「$title」(.mscs)"
                Toast.makeText(context, "已导出「$title」", Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                statusText = error.message ?: "导出失败"
            } finally { busy = false }
        }
    }

    val cardColor = if (dark) colors.surfaceContainerLow else colors.surfaceVariant
    val secondaryActionContainer = if (dark) colors.surfaceContainerHigh else Color.White

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = cardColor,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(card.title.ifBlank { card.draftId }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val formsText = card.forms.joinToString(" · ", transform = ::playerFormDisplayName)
                    if (formsText.isNotBlank()) {
                        Text(formsText, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                val badgeInk = if (card.checkOk) colors.primary else colors.error
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        if (card.checkOk) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = badgeInk,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        if (card.checkOk) "检查通过" else "${card.errorCount} 处待修复",
                        style = MaterialTheme.typography.labelMedium,
                        color = badgeInk,
                    )
                }
            }
            if (card.note.isNotBlank()) {
                Text(card.note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (card.images.isNotEmpty()) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val open: (String) -> Unit = { id ->
                        if (card.checkOk && !id.isMioVideo()) onTrialDraft(card.draftId) else onPreviewImage(id)
                    }
                    CompositionLocalProvider(LocalAiImagePreview provides { request -> open(request.imageId) }) {
                        AiBubbleImageGrid(card.images, maxWidth, open)
                    }
                }
            }
            statusText?.let { tip ->
                Text(tip, style = MaterialTheme.typography.bodySmall, color = colors.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AiDraftActionPill(
                    label = "导入/启用",
                    icon = Icons.Rounded.Download,
                    containerColor = colors.onSurface,
                    contentColor = colors.surface,
                    enabled = card.checkOk && !busy,
                    onClick = { choosingInstall = true },
                )
                AiDraftActionPill(
                    label = "试用预览",
                    icon = Icons.Rounded.PlayArrow,
                    containerColor = secondaryActionContainer,
                    contentColor = colors.onSurface,
                    enabled = card.checkOk && !busy,
                    onClick = { onTrialDraft(card.draftId) },
                )
                AiDraftActionPill(
                    label = "导出 .mscs",
                    icon = Icons.Rounded.SaveAlt,
                    containerColor = secondaryActionContainer,
                    contentColor = colors.onSurface,
                    enabled = card.checkOk && !busy,
                    onClick = { exporter.launch(draftExportFileName(card.title)) },
                )
            }
        }
    }

    if (choosingInstall) {
        val slot = remember { currentDevicePlayerSlot(context) }
        val slotLabel = playerSlotDisplayName(slot)
        AiGlassDialog(
            onDismissRequest = { if (!busy) choosingInstall = false },
            title = { Text("导入播放器草稿") },
            text = {
                Text("将「${card.title}」导入到播放器管理。是否同时设为当前设备（$slotLabel）的播放页？")
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        choosingInstall = false
                        scope.launch {
                            busy = true
                            try {
                                val res = installPlayerDraft(context, card.draftId, overwrite = true, slots = emptyList())
                                statusText = "已导入「${res.title}」到播放器管理"
                                Toast.makeText(context, statusText, Toast.LENGTH_SHORT).show()
                            } catch (error: Exception) {
                                statusText = error.message ?: "导入失败"
                            } finally { busy = false }
                        }
                    },
                ) { Text("仅导入") }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        choosingInstall = false
                        scope.launch {
                            busy = true
                            try {
                                val res = installPlayerDraft(context, card.draftId, overwrite = true, slots = listOf(slot))
                                statusText = "已导入并启用为${slotLabel}播放页（${res.title}）"
                                Toast.makeText(context, statusText, Toast.LENGTH_SHORT).show()
                            } catch (error: Exception) {
                                statusText = error.message ?: "导入并启用失败"
                            } finally { busy = false }
                        }
                    },
                ) { Text("导入并启用") }
            },
        )
    }
}

/** 统一草稿卡操作胶囊：中性底色与深色主按钮呼应歌单页与设置页视觉语言，不抢占主题色。 */
@Composable
private fun AiDraftActionPill(
    label: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val effectiveContainer = if (enabled) containerColor else containerColor.copy(alpha = .45f)
    val effectiveContent = if (enabled) contentColor else contentColor.copy(alpha = .45f)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = effectiveContainer,
        contentColor = effectiveContent,
    ) {
        Row(
            modifier = Modifier.height(38.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        }
    }
}
