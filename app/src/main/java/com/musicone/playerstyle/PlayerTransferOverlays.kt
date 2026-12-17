package com.musicone.playerstyle

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalContext
import com.musicone.GitHubDownloadChannelFields
import com.musicone.LibraryActionRow
import com.musicone.LibraryFormField
import com.musicone.formatFontFileSize
import com.musicone.readClipboardText

private data class PlayerTransferPrompt(val github: PlayerGitHubForm?, val release: PlayerReleasePicker?,
    val duplicate: PlayerDuplicate?, val imported: ImportedPlayer?, val samples: PlayerGitHubForm?)

/** 导入过程中的弹层：链接与线路、测试播放器、附件选择、重复处理、导入后启用。[installed] 为已导入的播放器键。 */
@Composable
internal fun PlayerTransferOverlays(backdrop: GraphicsLayer, hostBounds: Rect, phone: Boolean,
    installed: Set<String>) {
    val session = PlayerTransferSession
    val visible = session.hasOverlay
    val current = PlayerTransferPrompt(session.githubForm, session.releasePicker, session.duplicate, session.imported,
        session.samples)
    // 退场动画期间保留最后一份内容，避免弹层先变空再消失。
    var retained by remember { mutableStateOf(current) }
    SideEffect { if (visible) retained = current }
    val shown = if (visible) current else retained
    PlayerGlassOverlay(visible, backdrop, hostBounds, onDismiss = session::dismissOverlay,
        onBack = { if (session.busy) session.cancelActive() else session.dismissOverlay() }) {
        when {
            shown.duplicate != null -> DuplicateBody(shown.duplicate)
            shown.imported != null -> ImportedBody(shown.imported, phone)
            shown.release != null -> ReleaseBody(shown.release)
            shown.samples != null -> SamplesBody(shown.samples, installed)
            shown.github != null -> GitHubBody(shown.github)
        }
    }
}

@Composable
private fun GitHubBody(form: PlayerGitHubForm) {
    val context = LocalContext.current
    val session = PlayerTransferSession
    Text("从 GitHub 导入播放器", style = MaterialTheme.typography.titleLarge)
    Hint("支持仓库主页、Release 页、blob/raw 文件或 .mscs 直链。")
    LibraryFormField("下载链接", form.url, { next -> session.updateGitHubForm { it.copy(url = next, error = null) } }, !form.busy)
    LibraryActionRow("从剪贴板粘贴链接", enabled = !form.busy) {
        val text = readClipboardText(context)
        session.updateGitHubForm { if (text.isNullOrBlank()) it.copy(error = "剪贴板为空") else it.copy(url = text, error = null) }
    }
    GitHubDownloadChannelFields(form.channel, form.ghProxyPrefix, enabled = !form.busy,
        onChannelChange = { next -> session.updateGitHubForm { it.copy(channel = next, error = null) } },
        onPrefixChange = { next -> session.updateGitHubForm { it.copy(ghProxyPrefix = next, error = null) } })
    form.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    LibraryActionRow(if (form.busy) "正在获取发布列表…" else "下载并导入", enabled = !form.busy) {
        session.submitGitHubForm(context)
    }
    LibraryActionRow(if (form.busy) "取消当前任务" else "取消") {
        if (form.busy) session.cancelActive() else session.dismissOverlay()
    }
}

@Composable
private fun SamplesBody(form: PlayerGitHubForm, installed: Set<String>) {
    val context = LocalContext.current
    val session = PlayerTransferSession
    Text("测试", style = MaterialTheme.typography.titleLarge)
    Hint("各家模型做的播放器，点一个下载并导入。")
    form.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Column {
        PLAYER_SAMPLES.forEach { sample ->
            LibraryActionRow(sample.name, if ("custom:${sample.id}" in installed) "已导入" else null) {
                session.downloadSample(context, sample)
            }
        }
    }
    GitHubDownloadChannelFields(form.channel, form.ghProxyPrefix, enabled = true,
        onChannelChange = { next -> session.updateSamples { it.copy(channel = next, error = null) } },
        onPrefixChange = { next -> session.updateSamples { it.copy(ghProxyPrefix = next, error = null) } })
    LibraryActionRow("取消", onClick = session::dismissOverlay)
}

@Composable
private fun ReleaseBody(picker: PlayerReleasePicker) {
    val context = LocalContext.current
    Text("选择 Release 附件", style = MaterialTheme.typography.titleLarge)
    Hint(picker.repoLabel)
    picker.assets.forEach { asset ->
        LibraryActionRow(asset.name, formatFontFileSize(asset.sizeBytes)) {
            PlayerTransferSession.selectReleaseAsset(context, asset)
        }
    }
    LibraryActionRow("取消", onClick = PlayerTransferSession::dismissOverlay)
}

@Composable
private fun DuplicateBody(duplicate: PlayerDuplicate) {
    val context = LocalContext.current
    Text("播放器已存在", style = MaterialTheme.typography.titleLarge)
    Hint("已经导入过「${duplicate.name}」（${duplicate.id}）。")
    LibraryActionRow("覆盖原有播放器", "保留已调整的播放器设置") { PlayerTransferSession.resolveDuplicate(context, asCopy = false) }
    LibraryActionRow("保存为副本") { PlayerTransferSession.resolveDuplicate(context, asCopy = true) }
    LibraryActionRow("取消", onClick = PlayerTransferSession::dismissOverlay)
}

@Composable
private fun ImportedBody(player: ImportedPlayer, phone: Boolean) {
    val targets = playerApplyTargets(phone, player.forms)
    Text("已导入「${player.name}」", style = MaterialTheme.typography.titleLarge)
    if (targets.isEmpty()) {
        Hint("当前设备形态用不上：${playerSupportHint(player.forms)}。它会保留在「已导入」里，不用时可以删除。")
        LibraryActionRow("知道了", onClick = PlayerTransferSession::dismissOverlay)
    } else {
        Hint("支持${playerStyleFormsLabel(player.forms)}。")
        targets.forEach { (label, slots) -> LibraryActionRow(label) { PlayerTransferSession.applyImported(slots) } }
        LibraryActionRow("稍后", onClick = PlayerTransferSession::dismissOverlay)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
