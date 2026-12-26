package com.musicone

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
internal fun MusicLibraryHost(playback: MusicPlaybackRuntime, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val ui = remember { MusicLibraryUiController(context, scope) }
    val snapshot by ui.store.state.collectAsStateWithLifecycle()
    var lyricTarget by remember { mutableStateOf<MusicTrack?>(null) }
    var coverTarget by remember { mutableStateOf<MusicTrack?>(null) }
    var relinkTarget by remember { mutableStateOf<MusicTrack?>(null) }
    var cropUri by remember { mutableStateOf<Uri?>(null) }
    var relink by remember { mutableStateOf<LibraryFolder?>(null) }
    var exportOptions by remember { mutableStateOf(ArchiveOptions()) }
    val backdrop = rememberGraphicsLayer()
    var bounds by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(ui) { ui.store.ensureCurrent() }
    SideEffect { ui.snapshot = snapshot }
    PrepareLibraryArtwork(snapshot)
    ObserveLibraryFileAvailability(snapshot, ui.store)
    LaunchedEffect(snapshot.tracks) {
        // 对照表在后台建好，主线程只查当前队列。
        val saved = withContext(Dispatchers.Default) { snapshot.tracks.associateBy { it.id } }
        playback.refreshLibraryMetadata(saved)
    }
    LaunchedEffect(snapshot.lyricRevision) { playback.refreshManualLyrics() }
    val aiLyricRevision by AiLyricLayer.revision.collectAsStateWithLifecycle()
    LaunchedEffect(aiLyricRevision) { if (aiLyricRevision > 0) playback.refreshLyrics() }
    LaunchedEffect(ui.message) { ui.message?.takeIf(String::isNotBlank)?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) ui.work("正在导入文件…") { ui.imported(ui.importer.files(uris, ui.copyFiles) { ui.progress = it }) }
    }
    val relinkFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = relinkTarget; relinkTarget = null
        if (uri != null && target != null) ui.work("正在重新关联文件…") { ui.importer.relink(target, uri); ui.message = "文件已重新关联" }
    }
    val directory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val folder = relink; relink = null
        if (uri != null) ui.work("正在导入目录…") { ui.imported(ui.importer.directory(uri, folder?.copyFiles ?: ui.copyFiles, { ui.progress = it }, folder)) }
    }
    val lyrics = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = lyricTarget; lyricTarget = null
        if (uri != null && target != null) ui.importLyrics(target, uri)
    }
    val cover = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) coverTarget = null else cropUri = uri
    }
    val archive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) ui.work("正在读取归档…") { ui.deleteArchive = false; ui.reuseAudio = true; ui.preview = ui.archive.preview(uri) }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) ui.work("正在导出归档…") { ui.archive.export(uri, exportOptions); ui.message = "归档已导出" }
    }
    val archiveDirectory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onSuccess { ui.mergeArchive(uri) }.onFailure { ui.message = "无法取得目录授权，请重新选择" }
        }
    }
    SideEffect {
        ui.chooseFiles = { files.launch(arrayOf("audio/*", "application/octet-stream")) }
        ui.chooseDirectory = { relink = it; directory.launch(null) }
        // LRC / XLRC / SPL 的 MIME 类型因文件管理器而异，全部可选，再按格式校验时间轴。
        ui.chooseLyrics = { lyricTarget = it; lyrics.launch(arrayOf("*/*")) }
        ui.chooseCover = { coverTarget = it; cover.launch(arrayOf("image/*")) }
        ui.chooseRelinkFile = { relinkTarget = it; relinkFile.launch(arrayOf("audio/*", "application/octet-stream")) }
        ui.chooseArchive = { archive.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
        ui.exportArchive = { exportOptions = it; export.launch("MusicOne-${System.currentTimeMillis()}.msco") }
        ui.chooseArchiveDirectory = { archiveDirectory.launch(null) }
        ui.removeFromQueue = playback::removeTracksFromQueue
    }
    val playbackActions = remember(playback) { LibraryPlaybackActions(playback::playTrack, { playback.playPlaylist(it) }) }
    val selectionBar = remember { PlaylistSelectionBarHost() }
    CompositionLocalProvider(LocalMusicLibraryUi provides ui, LocalMusicLibraryUiOrNull provides ui,
        LocalLibraryPlaybackActions provides playbackActions,
        LocalPlaylistSelectionBarHost provides selectionBar) {
        PlaybackSettingsMenuHost {
            Box(Modifier.fillMaxSize().onGloballyPositioned { bounds = it.boundsInRoot() }) {
                Box(Modifier.fillMaxSize().playerQualityBackdropSnapshot(backdrop, ui.form != null || cropUri != null ||
                    ui.exportDialog || ui.preview != null || selectionBar.confirm != null)) { content() }
                LibraryFormsOverlay(ui, backdrop, bounds)
                // 歌单卡片批量操作的确认框，与上面的编辑弹窗共用同一张背景快照。
                PlaylistBatchConfirmOverlay(selectionBar, backdrop, bounds)
                cropUri?.let { uri ->
                    LibraryArtworkCrop(uri, backdrop, bounds, onDismiss = { cropUri = null; coverTarget = null }) { bitmap, selection ->
                        val target = coverTarget
                        cropUri = null; coverTarget = null
                        if (target != null) ui.work("正在保存封面…") {
                            val file = File(ui.store.assets, "artwork/${target.id}-${UUID.randomUUID()}.jpg")
                            var committed = false
                            try { withContext(Dispatchers.IO) {
                                val rect = sourceCropRect(bitmap.width, bitmap.height, selection)
                                val cropped = Bitmap.createBitmap(bitmap, rect.x, rect.y, rect.width, rect.height)
                                val scaled = Bitmap.createScaledBitmap(cropped, 1024, 1024, true)
                                try {
                                    file.parentFile?.mkdirs(); file.outputStream().use { check(scaled.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
                                } finally { if (scaled !== cropped) scaled.recycle(); if (cropped !== bitmap) cropped.recycle() }
                                val old = ui.store.overrides(target.id)
                                ui.store.updateOverrides(target.id, old.first, old.second, Uri.fromFile(file).toString(), onCommitted = { committed = true })
                            } } finally { if (!committed) file.delete() }
                        }
                    }
                }
            }
        }
    }

}
