package com.musicone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.dp

/** 音效页的输入弹窗：label 为空时是纯确认框；onConfirm 返回错误文字时不关闭。 */
internal class AudioEffectTextDialog(
    val title: String,
    val label: String?,
    initial: String = "",
    val detail: String? = null,
    val confirm: String = "确定",
    val onConfirm: (String) -> String?,
) {
    var value by mutableStateOf(initial)
    var error by mutableStateOf<String?>(null)
}

/** 音效页的弹窗与一次性提示（只活在页面里，不进配置）。 */
@Stable
internal class AudioEffectEditorState {
    var dialog by mutableStateOf<AudioEffectTextDialog?>(null)
    var message by mutableStateOf<String?>(null)

    fun ask(dialog: AudioEffectTextDialog) {
        this.dialog = dialog
    }
}

/** 弹窗沿用音乐库表单的玻璃卡片、出入场曲线与返回规则。 */
@Composable
internal fun AudioEffectDialogOverlay(editor: AudioEffectEditorState, backdrop: GraphicsLayer, bounds: Rect) {
    var retained by remember { mutableStateOf<AudioEffectTextDialog?>(null) }
    val visible = editor.dialog != null
    SideEffect { if (visible) retained = editor.dialog }
    fun dismiss() { editor.dialog = null }
    AnimatedVisibility(visible, enter = fadeIn(musicMotion(220)) + scaleIn(musicMotion(280), initialScale = .84f),
        exit = fadeOut(musicMotion(180)) + scaleOut(musicMotion(220), targetScale = .92f)) {
        Box(Modifier.fillMaxSize().imePadding().clickable(remember { MutableInteractionSource() }, null) { dismiss() },
            contentAlignment = Alignment.Center) {
            MusicOneBackdropGlass(backdrop, bounds, Modifier.padding(24.dp).widthIn(max = 420.dp).fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, null) {}, RoundedCornerShape(28.dp), containerColor = playlistMenuContainer) {
                val dialog = retained ?: return@MusicOneBackdropGlass
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(dialog.title, style = MaterialTheme.typography.titleLarge)
                    dialog.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    dialog.label?.let { label -> LibraryFormField(label, dialog.value, { dialog.value = it; dialog.error = null }) }
                    dialog.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    LibraryActionRow(dialog.confirm) {
                        val error = dialog.onConfirm(dialog.value)
                        if (error == null) dismiss() else dialog.error = error
                    }
                    LibraryActionRow("取消") { dismiss() }
                }
            }
        }
    }
    if (visible) BackHandler { dismiss() }
}
