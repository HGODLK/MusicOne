package com.musicone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*

/** 卡片保留原位置并抬起，侧翼与输入区共享同一块玻璃表面。 */
@Composable
internal fun MainSourcePlaylistEditorOverlay(editor: MainSourcePlaylistEditorState, host: Rect, backdrop: androidx.compose.ui.graphics.layer.GraphicsLayer, bottomInset: Dp,
    onChanged: (PlaylistEditMode, MusicPlaylist?) -> Unit, onRestored: () -> Unit, onClosed: () -> Unit) {
    val progress = remember { Animatable(0f) }
    var retained by remember { mutableStateOf(false) }
    LaunchedEffect(editor.open) {
        if (editor.open) retained = true
        progress.animateTo(if (editor.open) 1f else 0f, musicMotion(320))
        if (!editor.open) {
            onRestored()
            withFrameNanos { }
            withFrameNanos { }
            retained = false
            editor.releaseArtwork()
            onClosed()
        }
    }
    if (!editor.open && !retained) return
    BackHandler { editor.back() }
    if (editor.remoteOrderOpen) MainSourceRemoteOrderDialog(editor, onChanged)
    val density = LocalDensity.current
    val backdropBounds = host
    // 页面铺到屏幕顶端时补上状态栏高度；外层已避让的页面不重复计算。
    val statusTop = playerStableStatusBarInsets().getTop(density)
    val minPanelTop = with(density) { (statusTop - host.top).coerceAtLeast(0f).toDp() } + 80.dp
    val target = editor.playlist
    val libraryUi = LocalMusicLibraryUi.current
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress.value }
            .background(Color.Black.copy(alpha = .12f))
            .clickable(remember { MutableInteractionSource() }, null) { editor.back() })
        val card = editor.currentAnchor.translate(-host.left, -host.top)
        val cardSize = with(density) { card.width.toDp() }
        val right = card.center.x < host.width / 2
        val wingWidth = 108.dp
        val x = with(density) { card.left.toDp() }
        val y = with(density) { card.top.toDp() }
        val deleting = !editor.open && editor.completedAction == PlaylistEditMode.Delete
        val displayedMode = if (!editor.open && target != null && !deleting) PlaylistEditMode.Actions else editor.mode
        val actions = displayedMode == PlaylistEditMode.Actions
        val form by androidx.compose.animation.core.animateFloatAsState(if (actions) 0f else 1f, musicMotion(280), label = "歌单表单交接")
        val sideWidth = (cardSize + wingWidth * progress.value).coerceAtMost(maxWidth - 24.dp)
        val formWidth = minOf(360.dp, maxWidth - 32.dp)
        val sideX = (x - if (right) 0.dp else wingWidth * progress.value)
            .coerceIn(12.dp, (maxWidth - sideWidth - 12.dp).coerceAtLeast(12.dp))
        val formX = x.coerceIn(12.dp, (maxWidth - formWidth - 12.dp).coerceAtLeast(12.dp))
        val panelWidth = sideWidth + (formWidth - sideWidth) * form
        val panelX = sideX + (formX - sideX) * form
        val panelY = (if (target == null) maxHeight * .25f else y)
            .coerceIn(minPanelTop, (maxHeight - bottomInset - 240.dp).coerceAtLeast(minPanelTop))
        val animatedY by androidx.compose.animation.core.animateDpAsState(panelY, musicMotion(300), label = "编辑窗口位置")
        MusicOneBackdropGlass(backdrop, backdropBounds,
            Modifier.offset(panelX, animatedY).width(panelWidth)
                .then(if (target != null && actions) Modifier.height(cardSize) else Modifier)
                .graphicsLayer {
                    alpha = progress.value
                }, RoundedCornerShape(24.dp), containerColor = playlistMenuContainer) {
            AnimatedContent(displayedMode, transitionSpec = {
                (fadeIn(musicMotion(240)) + slideInHorizontally(musicMotion(300)) { it / 8 }) togetherWith
                    (fadeOut(musicMotion(160)) + slideOutHorizontally(musicMotion(220)) { -it / 8 })
            }, label = "卡片菜单展开输入框") { mode ->
                if (mode == PlaylistEditMode.Actions && target != null) {
                    Row(Modifier.fillMaxWidth().height(cardSize), verticalAlignment = Alignment.CenterVertically) {
                        if (right) Spacer(Modifier.weight(1f))
                        Column(Modifier.width(wingWidth).heightIn(max = cardSize).verticalScroll(rememberScrollState()).graphicsLayer {
                            translationX = (if (right) -1 else 1) * wingWidth.toPx() * (1f - progress.value)
                            alpha = progress.value
                        }, horizontalAlignment = Alignment.CenterHorizontally) {
                            if (editor.supports(PlaylistEditMode.Rename)) IconButton(onClick = { editor.mode = PlaylistEditMode.Rename }, Modifier.size(48.dp),
                                enabled = !editor.busy && target.id != UNIFIED_PLAYLIST_ID && target.id != PHONE_STORAGE_PLAYLIST_ID) {
                                Icon(Icons.Rounded.Edit, "编辑歌单")
                            }
                            if (editor.supportsRemoteOrder) IconButton(onClick = { editor.remoteOrderOpen = true }, Modifier.size(48.dp), enabled = !editor.busy) {
                                Icon(Icons.Rounded.SwapVert, "调整云端歌曲顺序")
                            }
                            if (editor.supports(PlaylistEditMode.Delete)) IconButton(onClick = {
                                // 手机存储即全部本地音乐，删除走音乐库的不再跟踪确认，而不是普通歌单删除。
                                if (target.id == PHONE_STORAGE_PLAYLIST_ID) { editor.close(); libraryUi.removeLocal(emptyList(), all = true) }
                                else { editor.mode = PlaylistEditMode.Delete }
                            }, Modifier.size(48.dp), enabled = !editor.busy && !(target.id == PHONE_STORAGE_PLAYLIST_ID && libraryUi.busy)) {
                                Icon(Icons.Rounded.DeleteOutline, "删除歌单", tint = MaterialTheme.colorScheme.error)
                            }
                            if (editor.subscribed) {
                                IconButton(onClick = { editor.submit(onChanged, PlaylistEditMode.RefreshSubscription) },
                                    modifier = Modifier.size(48.dp), enabled = !editor.busy) { Icon(Icons.Rounded.Refresh, "刷新订阅") }
                                IconButton(onClick = { editor.submit(onChanged, PlaylistEditMode.StopSubscription) },
                                    modifier = Modifier.size(48.dp), enabled = !editor.busy) { Icon(Icons.Rounded.LinkOff, "停止订阅并保留内容") }
                            }
                            if (editor.busy) Text("处理中…", style = MaterialTheme.typography.labelSmall)
                            editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp)) }
                        }
                        if (!right) Spacer(Modifier.weight(1f))
                    }
                } else {
                    Column(Modifier.fillMaxWidth().heightIn(max = (maxHeight - animatedY - 16.dp).coerceAtLeast(120.dp))
                        .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(when (mode) { PlaylistEditMode.Create -> "新建歌单"; PlaylistEditMode.Delete -> "删除歌单？"; else -> if (editor.local) "重命名歌单" else "编辑歌单" },
                            style = MaterialTheme.typography.titleLarge)
                        if (mode == PlaylistEditMode.Delete) Text(
                            if (editor.local) "将删除本地歌单「${target?.title}」，原音乐文件会保留。"
                            else "将从${editor.source.label}删除「${target?.title}」，此操作无法撤销。", style = MaterialTheme.typography.bodyMedium)
                        else MainSourceCollectionForm(editor)
                        editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = editor::back, enabled = !editor.busy) { Text("取消") }
                            TextButton(onClick = { editor.submit(onChanged) }, enabled = !editor.busy &&
                                !(mode == PlaylistEditMode.Create && editor.createUnconfirmed) &&
                                (mode == PlaylistEditMode.Delete || editor.name.isNotBlank())) {
                                Text(if (editor.busy) "正在处理…" else if (mode == PlaylistEditMode.Delete) "确认删除" else "保存")
                            }
                        }
                    }
                }
            }
        }
        // 表单完全展开后移除透明卡片的点击层，返回动作时仍恢复原卡片转场。
        if (target != null && (actions || form < 1f)) {
            val lifted = if (deleting) 0f else 1f - form
            CompositionLocalProvider(LocalPlaylistMotion provides null, LocalPlaylistCardTransition provides null) {
            MainSourcePlaylistCard(target, {}, {}, Modifier.offset(x, y + (animatedY - y) * progress.value).width(cardSize).graphicsLayer {
                scaleX = 1f + .035f * progress.value; scaleY = scaleX
                alpha = lifted; shadowElevation = 16.dp.toPx() * progress.value
                shape = RoundedCornerShape(20.dp); clip = true
            }, width = cardSize, sharedTransition = false, artworkVersion = editor.artworkVersion,
                initialArtwork = editor.artworkLayers, freezeArtwork = true)
            }
        }
    }
}
