package com.musicone

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import com.musicone.playerstyle.PlayerGlassOverlay

/** 给没有弹层采样的设置页套一层：内容照常画，弹窗出现时才采样背景。 */
@Composable
internal fun ClassicFontOverlayHost(content: @Composable (Modifier) -> Unit) {
    val backdrop = rememberGraphicsLayer()
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { bounds = it.boundsInRoot() }) {
        content(Modifier.playerQualityBackdropSnapshot(backdrop, ClassicFontSession.visible))
        ClassicFontOverlay(backdrop, bounds)
    }
}

/** 经典字体的下载弹窗，外壳与线路控件沿用播放器导入那一套。收起弹窗不会中断下载。 */
@Composable
internal fun ClassicFontOverlay(backdrop: GraphicsLayer, hostBounds: Rect) {
    val session = ClassicFontSession
    val visible = session.visible && session.form != null
    // 退场动画期间保留最后一份内容，避免弹层先变空再消失。
    var retained by remember { mutableStateOf<ClassicFontForm?>(null) }
    SideEffect { if (visible) retained = session.form }
    PlayerGlassOverlay(visible, backdrop, hostBounds, onDismiss = session::dismiss) {
        (if (visible) session.form else retained)?.let { ClassicFontBody(it, session.task) }
    }
}

@Composable
private fun ClassicFontBody(form: ClassicFontForm, task: CustomFontActiveTask?) {
    val context = LocalContext.current
    val session = ClassicFontSession
    Text("下载经典字体", style = MaterialTheme.typography.titleLarge)
    Text("歌词与展示标题使用思源宋体，界面仍是更纱黑体。共 ${formatFontFileSize(ClassicFontPack.totalBytes)}，" +
        "从 GitHub 下载，全部校验完成后自动切换。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (task != null) {
        val progress by animateFloatAsState((task.downloadedBytes.toFloat() / task.totalBytes.coerceAtLeast(1L)).coerceIn(0f, 1f),
            musicMotion(180), label = "经典字体下载进度")
        Text(task.summary, style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
    }
    form.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    GitHubDownloadChannelFields(form.channel, form.ghProxyPrefix, enabled = task == null,
        onChannelChange = { next -> session.update { it.copy(channel = next, error = null) } },
        onPrefixChange = { next -> session.update { it.copy(ghProxyPrefix = next, error = null) } })
    if (task != null) {
        LibraryActionRow("收起", "下载在后台继续", onClick = session::dismiss)
        LibraryActionRow("取消下载", onClick = session::cancel)
    } else {
        LibraryActionRow(if (form.error == null) "下载并使用" else "重试") { session.start(context) }
        LibraryActionRow("取消", onClick = session::dismiss)
    }
}
