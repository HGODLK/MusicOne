package com.musicone

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal class LibraryEditForm(val title: String, val labels: List<String>, initial: List<String>, val detail: String? = null,
    val save: suspend (List<String>) -> Unit) {
    val values = initial.map { mutableStateOf(it) }
}

/** 集中管理本地音乐库的文件选择、弹窗编辑和后台任务，根页面只负责挂载宿主。 */
@Stable
internal class MusicLibraryUiController(val context: Context, private val scope: CoroutineScope) {
    val store = MusicLibraryStore.get(context)
    val importer = LocalMusicImporter(context, store)
    val archive = MusicLibraryArchive(context, store)
    var snapshot by mutableStateOf(LibrarySnapshot())
    var localMode by mutableStateOf(false)
    var form by mutableStateOf<LibraryEditForm?>(null)
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var progress by mutableStateOf("")
    var copyFiles by mutableStateOf(false)
    var preview by mutableStateOf<MusicArchivePreview?>(null)
    private var job: Job? = null
    var chooseFiles: () -> Unit = {}
    var chooseDirectory: (LibraryFolder?) -> Unit = {}
    var chooseLyrics: (MusicTrack) -> Unit = {}
    var chooseCover: (MusicTrack) -> Unit = {}
    var chooseRelinkFile: (MusicTrack) -> Unit = {}
    var chooseArchive: () -> Unit = {}
    var exportDialog by mutableStateOf(false)
    var reuseAudio by mutableStateOf(true)
    var deleteArchive by mutableStateOf(false)
    var exportArchive: (ArchiveOptions) -> Unit = {}
    var chooseArchiveDirectory: () -> Unit = {}
    var removeFromQueue: (List<MusicTrack>) -> Unit = {}

    fun work(label: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true; progress = label; message = null
        job = scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { message = "已取消，已完成的导入内容保留"; throw cancelled }
            catch (error: Exception) {
                android.util.Log.e("MusicLibrary", "操作失败: $label", error)
                val msg = error.message.orEmpty()
                message = when {
                    error is ArchivePartialImport -> "音乐库已合并，部分附加内容导入失败，原归档已保留"
                    msg.contains("目录访问已失效") -> "目录访问已失效，请重新关联"
                    msg.contains("未找到有效歌词时间轴") -> "未找到有效歌词时间轴"
                    msg.contains("请输入有效秒数") -> "请输入有效秒数"
                    label.contains("导入") -> "导入失败，请重试"
                    label.contains("刷新") -> "刷新失败，请重试"
                    else -> "操作失败，请重试"
                }
            }
            finally { busy = false; progress = ""; job = null }
        }
    }
    fun cancel() { job?.cancel() }
    fun submit() {
        val current = form ?: return
        work("正在保存…") { current.save(current.values.map { it.value }); form = null }
    }
    fun createPlaylist() {
        form = LibraryEditForm("新建本地歌单", listOf("歌单名称"), listOf("")) { store.createPlaylist(it.first()); message = "歌单已创建" }
    }
    fun renamePlaylist(playlist: MusicPlaylist) {
        form = LibraryEditForm("重命名歌单", listOf("歌单名称"), listOf(playlist.title)) { store.renamePlaylist(playlist.id, it.first()) }
    }
    fun deletePlaylist(playlist: MusicPlaylist) {
        form = LibraryEditForm("删除「${playlist.title}」？原音乐文件会保留。", emptyList(), emptyList()) { store.deletePlaylist(playlist.id) }
    }
    /** 不再跟踪本地歌曲；涉及复制副本、目录降级或整单删除时先经玻璃确认框确认。 */
    fun removeLocal(tracks: List<MusicTrack>, all: Boolean = false, onRemoved: () -> Unit = {}) = work("正在检查…") {
        val ids = tracks.filter { it.source == MusicSource.LOCAL }.map { it.id }
        val plan = withContext(Dispatchers.IO) { store.localRemovalPlan(ids, all) }
        if (plan.songIds.isEmpty()) { message = "没有可移除的本地歌曲"; return@work }
        if (plan.needsConfirmation) {
            form = LibraryEditForm(plan.confirmTitle(), emptyList(), emptyList(), plan.confirmDetail()) { untrack(plan, onRemoved) }
        } else {
            untrack(plan, onRemoved)
        }
    }
    private suspend fun untrack(plan: LocalRemovalPlan, onRemoved: () -> Unit) {
        val result = store.untrackLocalSongs(plan.songIds, plan.all)
        // 数据库已提交，再删除应用私有文件并释放不再需要的授权。
        withContext(Dispatchers.IO) {
            result.privateFiles.forEach { it.delete() }
            result.releasedUris.forEach { uri ->
                runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
        removeFromQueue(result.removed)
        onRemoved()
        message = "已移除 ${result.removed.size} 首本地歌曲" + if (plan.copied > 0) "，应用内副本已删除" else "，原文件保留"
    }
    fun addTo(playlistId: String, track: MusicTrack) = work("正在添加…") {
        store.addTracks(playlistId, listOf(track))
    }
    fun editTrack(track: MusicTrack) = work("正在读取资料…") {
        val overrides = withContext(Dispatchers.IO) { store.overrides(track.id) }
        form = LibraryEditForm("编辑歌曲资料", listOf("曲名（留空恢复默认）", "创作者（留空恢复默认）"),
            listOf(overrides.first.orEmpty(), overrides.second.orEmpty())) { values ->
            store.updateOverrides(track.id, values[0].takeIf(String::isNotBlank), values[1].takeIf(String::isNotBlank), overrides.third)
        }
    }
    fun offset(track: MusicTrack) = work("正在读取歌词设置…") {
        require(track.source.supportsLyricOffset) { "此音源不支持歌词偏移" }
        store.saveTrack(track)
        val offset = withContext(Dispatchers.IO) { store.lyricAsset(track.id).second }
        form = LibraryEditForm("歌词时间偏移", listOf("秒：正数延后，负数提前；留空恢复为零"), listOf((offset / 1000.0).toString())) {
            val value = it.first().takeIf(String::isNotBlank)?.toDoubleOrNull() ?: if (it.first().isBlank()) 0.0 else error("请输入有效秒数")
            require(value.isFinite()) { "请输入有效秒数" }
            store.setLyricOffset(track.id, (value * 1000).toLong())
        }
    }
    fun shift(track: MusicTrack, delta: Long) = work("正在调整歌词…") {
        require(track.source.supportsLyricOffset) { "此音源不支持歌词偏移" }
        // 紧接着写偏移时一起发布，不单独刷新一次。
        store.saveTrack(track, publishChanges = false)
        val offset = withContext(Dispatchers.IO) { store.lyricAsset(track.id).second }
        store.setLyricOffset(track.id, offset + delta)
    }
    fun restoreCover(track: MusicTrack) = work("正在恢复封面…") {
        val old = withContext(Dispatchers.IO) { store.overrides(track.id) }
        store.updateOverrides(track.id, old.first, old.second, null)
    }
    fun importLyrics(track: MusicTrack, uri: Uri) = work("正在导入歌词…") {
        require(track.source.supportsManualLyrics) { "此音源不支持手动歌词替换" }
        val extension = withContext(Dispatchers.IO) {
            readLocalLyricExtension(context, uri)
        }
        val file = File(store.assets, "lyrics/${track.id}-${UUID.randomUUID()}.$extension")
        var committed = false
        try {
            withContext(Dispatchers.IO) {
                file.parentFile?.mkdirs()
                context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: error("无法读取歌词")
                require(parseLibraryLyrics(file).isNotEmpty()) { "未找到有效歌词时间轴" }
                // 直接播放的在线曲目可能尚未入库，先保留曲目身份再挂接歌词文件。
                store.saveTrack(track)
                store.setLyrics(track.id, file.absolutePath, onCommitted = { committed = true })
            }
            message = "歌词已保存"
        } finally {
            if (!committed) file.delete()
        }
    }
    suspend fun imported(result: LocalImportResult) {
        if (result.failed.isNotEmpty()) {
            android.util.Log.w("MusicLibrary", "导入完成，未导入 ${result.failed.size} 项:\n${result.failed.joinToString("\n")}")
        }
        message = result.displaySummary()
        // 开关打开时导入后顺带整理；整理失败不影响已完成的导入。
        if (LibraryAutoOrganizePreference(context).enabled) {
            try { store.organizeLocalLibrary(AutoPlaylistKind.entries) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.w("MusicLibrary", "导入后自动整理失败", error) }
        }
    }
    fun refresh(folder: LibraryFolder) = work("正在刷新目录…") { imported(importer.refresh(folder) { progress = it }) }
    fun mergeArchive(directory: Uri? = null) {
        val pending = preview ?: return
        val remove = deleteArchive
        work("正在合并归档…") {
            try {
                archive.merge(pending, directory, reuseAudio)
                message = if (!remove) "音乐库已合并" else withContext(Dispatchers.IO) {
                    val deleted = runCatching {
                        android.provider.DocumentsContract.deleteDocument(context.contentResolver, pending.uri)
                    }.getOrDefault(false)
                    if (deleted) "音乐库已合并，原归档已删除" else "音乐库已合并，原归档未能删除，可手动清理"
                }
            } finally { preview = null }
        }
    }
}

internal val LocalMusicLibraryUi = staticCompositionLocalOf<MusicLibraryUiController> { error("音乐库宿主尚未挂载") }
/** 供离屏预览等不挂载音乐库宿主的场景安全读取。 */
internal val LocalMusicLibraryUiOrNull = staticCompositionLocalOf<MusicLibraryUiController?> { null }
