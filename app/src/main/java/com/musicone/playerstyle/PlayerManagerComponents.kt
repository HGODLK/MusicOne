package com.musicone.playerstyle

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musicone.LibraryActionRow
import com.musicone.LocalPlaybackSettingsMenu
import com.musicone.MusicOneBackdropGlass
import com.musicone.PlaybackSettingsMenuOption
import com.musicone.SettingsRowInset
import com.musicone.musicMotion
import com.musicone.playlistMenuContainer

@Composable
internal fun PlayerManagerStyleRow(
    style: PlayerStyle,
    selected: Boolean,
    unavailableHint: String?,
    onSelect: () -> Unit,
    onRequestDelete: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .selectable(selected, enabled = unavailableHint == null, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = SettingsRowInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(style.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (unavailableHint == null) 1f else .38f))
            unavailableHint?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (style.hasSettings) IconButton(onClick = onOpenSettings) {
            Icon(Icons.Default.Settings, "${style.name}设置")
        }
        if (playerStyleDeletable(style)) PlayerMoreButton(style.name, onRequestDelete)
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(selected, enter = fadeIn(musicMotion(180)) + scaleIn(musicMotion(200)),
                exit = fadeOut(musicMotion(140)) + scaleOut(musicMotion(140))) {
                Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** 只有已导入的播放器能删除，其余来源不显示更多按钮。 */
@Composable
private fun PlayerMoreButton(name: String, onRequestDelete: () -> Unit) {
    val menu = LocalPlaybackSettingsMenu.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    IconButton(modifier = Modifier.onGloballyPositioned { origin = it.boundsInRoot().center }, onClick = {
        menu?.open(name, origin, listOf(PlaybackSettingsMenuOption("删除", false, destructive = true, select = onRequestDelete)))
    }) { Icon(Icons.Default.MoreHoriz, "${name}更多操作") }
}

/** 删除确认浮层；退出动画期间保留最后一份内容，避免弹窗内容提前消失。 */
@Composable
internal fun PlayerDeleteOverlay(
    backdrop: GraphicsLayer,
    hostBounds: Rect,
    target: PlayerStyle?,
    deleting: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: (PlayerStyle) -> Unit,
) {
    var retained by remember { mutableStateOf<PlayerStyle?>(null) }
    SideEffect { if (target != null) retained = target }
    PlayerGlassOverlay(target != null, backdrop, hostBounds, onDismiss = onCancel) {
        (target ?: retained)?.let { PlayerManagerDeleteConfirmBody(it, deleting, error, onConfirm, onCancel) }
    }
}

/** 管理页各弹层共用的玻璃外壳：沿用字体库浮层的采样、缩放淡入淡出与返回规则。 */
@Composable
internal fun PlayerGlassOverlay(
    visible: Boolean,
    backdrop: GraphicsLayer,
    hostBounds: Rect,
    onDismiss: () -> Unit,
    onBack: () -> Unit = onDismiss,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(musicMotion(220)) + scaleIn(musicMotion(280), initialScale = .84f),
        exit = fadeOut(musicMotion(180)) + scaleOut(musicMotion(220), targetScale = .92f),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().imePadding()
                .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            val cardMaxHeight = maxHeight * .86f
            MusicOneBackdropGlass(
                backdropLayer = backdrop,
                backdropBounds = hostBounds,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)
                    .widthIn(max = 480.dp).fillMaxWidth()
                    .clickable(remember { MutableInteractionSource() }, null) {},
                shape = RoundedCornerShape(28.dp),
                containerColor = playlistMenuContainer,
            ) {
                Column(
                    modifier = Modifier.heightIn(max = cardMaxHeight)
                        .verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { content() }
            }
        }
    }
    if (visible) BackHandler(onBack = onBack)
}

@Composable
private fun PlayerManagerDeleteConfirmBody(
    style: PlayerStyle,
    deleting: Boolean,
    error: String?,
    onConfirm: (PlayerStyle) -> Unit,
    onCancel: () -> Unit,
) {
    Text(
        text = "删除播放器「${style.name}」？",
        style = MaterialTheme.typography.titleLarge,
    )
    Text(
        text = "删除后，使用它的播放页将恢复为经典。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    error?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (deleting) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(
                text = "正在删除播放器包…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        LibraryActionRow(
            title = "确认删除",
            subtitle = "删除后重新导入即可恢复",
            onClick = { onConfirm(style) },
        )
        LibraryActionRow(title = "取消", onClick = onCancel)
    }
}
