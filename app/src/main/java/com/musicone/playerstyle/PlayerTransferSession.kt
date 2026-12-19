package com.musicone.playerstyle

import com.musicone.playerstyle.draft.PlayerPresetSignal

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.musicone.CustomFontActiveTask
import com.musicone.CustomFontDownloadChannel
import com.musicone.CustomFontLinkTarget
import com.musicone.CustomFontNotice
import com.musicone.CustomFontRemoteAsset
import com.musicone.CustomFontStore
import com.musicone.normalizeGhProxyPrefix
import com.musicone.parseCustomFontLink
import com.musicone.resolveCustomFontDownloadUrl
import com.musicone.validateGhProxyPrefix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PlayerGitHubForm(
    val url: String,
    val channel: CustomFontDownloadChannel,
    val ghProxyPrefix: String,
    val busy: Boolean = false,
    val error: String? = null,
)

internal data class PlayerReleasePicker(val repoLabel: String, val assets: List<CustomFontRemoteAsset>, val form: PlayerGitHubForm)

internal data class PlayerDuplicate(val pack: MscsPackage, val id: String, val name: String)

internal data class ImportedPlayer(val key: String, val name: String, val forms: Set<String>)

/**
 * 播放器导入会话，独立于管理页，离开页面不会中断任务。
 * 状态只在主线程改写；[runId] 让已取消任务的迟到回调失效。
 */
internal object PlayerTransferSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var runId = 0
    private var lastUrl = ""

    var activeTask by mutableStateOf<CustomFontActiveTask?>(null)
        private set
    /** 写入磁盘期间不可取消，避免提示已取消但实际已经保存。 */
    var cancellable by mutableStateOf(true)
        private set
    var notice by mutableStateOf<CustomFontNotice?>(null)
        private set
    var githubForm by mutableStateOf<PlayerGitHubForm?>(null)
        private set
    /** 测试播放器列表；只用到其中的线路、前缀与错误。 */
    var samples by mutableStateOf<PlayerGitHubForm?>(null)
        private set
    var releasePicker by mutableStateOf<PlayerReleasePicker?>(null)
        private set
    var duplicate by mutableStateOf<PlayerDuplicate?>(null)
        private set
    var imported by mutableStateOf<ImportedPlayer?>(null)
        private set

    val busy get() = activeTask != null || githubForm?.busy == true
    val hasOverlay get() = githubForm != null || samples != null || releasePicker != null || duplicate != null || imported != null

    fun postNotice(text: String, isError: Boolean = false) { notice = CustomFontNotice(text, isError) }

    fun clearNotice(ended: CustomFontNotice) { if (notice?.id == ended.id) notice = null }

    fun dismissOverlay() {
        if (busy) return
        githubForm = null
        samples = null
        releasePicker = null
        duplicate = null
        imported = null
    }

    fun cancelActive() {
        if (!busy || !cancellable) return
        runId++
        job?.cancel()
        activeTask = null
        githubForm = githubForm?.copy(busy = false)
        postNotice("已取消当前任务")
    }

    fun openGitHubForm() {
        if (busy) return
        val config = CustomFontStore.config
        githubForm = PlayerGitHubForm(lastUrl, config.downloadChannel, config.ghProxyPrefix)
    }

    fun updateGitHubForm(transform: (PlayerGitHubForm) -> PlayerGitHubForm) {
        githubForm = githubForm?.let(transform)?.also { lastUrl = it.url }
    }

    fun openSamples() {
        if (busy) return
        val config = CustomFontStore.config
        samples = PlayerGitHubForm("", config.downloadChannel, config.ghProxyPrefix)
    }

    fun updateSamples(transform: (PlayerGitHubForm) -> PlayerGitHubForm) { samples = samples?.let(transform) }

    /** 下载失败时回到列表并带上原因，方便换线路重试。 */
    fun downloadSample(context: Context, sample: PlayerSample) {
        val form = samples ?: return
        if (busy) return
        if (form.channel == CustomFontDownloadChannel.GHPROXY) validateGhProxyPrefix(form.ghProxyPrefix)?.let {
            samples = form.copy(error = it)
            return
        }
        val ready = form.copy(ghProxyPrefix = normalizeGhProxyPrefix(form.ghProxyPrefix), error = null)
        CustomFontStore.updateDownloadOptions(ready.channel, ready.ghProxyPrefix)
        samples = null
        download(context, sample.url, ready, sample.name) { samples = ready.copy(error = "${sample.name}：$it") }
    }

    fun submitGitHubForm(context: Context) {
        val form = githubForm ?: return
        if (busy) return
        if (form.channel == CustomFontDownloadChannel.GHPROXY) validateGhProxyPrefix(form.ghProxyPrefix)?.let {
            githubForm = form.copy(error = it)
            return
        }
        val target = parseCustomFontLink(form.url)
        if (target is CustomFontLinkTarget.Invalid) {
            githubForm = form.copy(error = target.reason)
            return
        }
        val ready = form.copy(ghProxyPrefix = normalizeGhProxyPrefix(form.ghProxyPrefix), error = null)
        CustomFontStore.updateDownloadOptions(ready.channel, ready.ghProxyPrefix)
        when (target) {
            is CustomFontLinkTarget.DirectFile -> download(context, target.originalUrl, ready)
            is CustomFontLinkTarget.GitHubRelease -> queryRelease(context, target, ready)
            is CustomFontLinkTarget.Invalid -> Unit
        }
    }

    private fun queryRelease(context: Context, target: CustomFontLinkTarget.GitHubRelease, form: PlayerGitHubForm) {
        githubForm = form.copy(busy = true)
        cancellable = true
        val id = ++runId
        job = scope.launch {
            try {
                val assets = withContext(Dispatchers.IO) { selectableMscsAssets(fetchMscsReleaseAssets(target)) }
                check(assets.isNotEmpty()) { "该 Release 下的方案包超过大小上限" }
                githubForm = null
                if (assets.size == 1) download(context, assets.single().downloadUrl, form)
                else releasePicker = PlayerReleasePicker("${target.owner}/${target.repo}", assets, form)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (runId == id) githubForm = form.copy(error = error.message ?: "获取 Release 失败")
            }
        }
    }

    fun selectReleaseAsset(context: Context, asset: CustomFontRemoteAsset) {
        val picker = releasePicker ?: return
        download(context, asset.downloadUrl, picker.form)
    }

    /** 下载失败时带着原链接和错误重新打开表单，方便直接换线路重试。 */
    private fun download(context: Context, url: String, form: PlayerGitHubForm, name: String = "播放器",
        onFailure: (String) -> Unit = { githubForm = form.copy(error = it) }) {
        val app = context.applicationContext
        githubForm = null
        releasePicker = null
        run("正在下载$name…", onFailure = onFailure) { id ->
            var reportedAt = 0L
            val finalUrl = resolveCustomFontDownloadUrl(url, form.channel, form.ghProxyPrefix)
            val pack = MscsStore(app).download(finalUrl) { done, total ->
                val now = System.nanoTime()
                if (now - reportedAt >= 80_000_000L || done == total) {
                    reportedAt = now
                    scope.launch { if (runId == id) activeTask = CustomFontActiveTask("正在下载$name", done, total) }
                }
            }
            store(app, pack)
        }
    }

    fun importLocal(context: Context, uri: Uri) {
        val app = context.applicationContext
        run("正在读取播放器…", "导入失败") { store(app, withContext(Dispatchers.IO) { readPlayerPackage(app, uri) }) }
    }

    private suspend fun store(app: Context, pack: MscsPackage) {
        if (isMscsPreset(pack.manifest)) {
            // 预设不是播放器：进预设库，供 Mio 和作者在播放器里引用。
            cancellable = false
            withContext(NonCancellable + Dispatchers.IO) { MscsPresetStore(app).save(pack) }
            PlayerPresetSignal.bump()
            postNotice("已导入预设「${pack.displayName()}」，可让 Mio 在播放器里引用")
            return
        }
        val ready = withContext(Dispatchers.Default) { pack.forPlayerImport() }
        val id = ready.manifest.getString("id")
        val exists = withContext(Dispatchers.IO) { MscsStore(app).list().any { it.optString("id") == id } }
        if (exists) duplicate = PlayerDuplicate(ready, id, ready.displayName())
        else imported = save(app, ready, asCopy = false)
    }

    private suspend fun save(app: Context, pack: MscsPackage, asCopy: Boolean): ImportedPlayer {
        cancellable = false
        activeTask = CustomFontActiveTask("正在保存播放器…")
        val id = withContext(NonCancellable + Dispatchers.IO) { MscsStore(app).save(pack, asCopy) }
        return ImportedPlayer("custom:$id", pack.displayName() + if (asCopy) " 副本" else "", pack.manifest.declaredForms())
    }

    fun resolveDuplicate(context: Context, asCopy: Boolean) {
        val prompt = duplicate ?: return
        if (busy) return
        duplicate = null
        val app = context.applicationContext
        run("正在保存播放器…", "保存失败") {
            val saved = save(app, prompt.pack, asCopy)
            // 覆盖正在使用的播放器会直接生效，不必再问是否使用。
            if (PlayerChoices.inUse(saved.key)) postNotice("已更新「${saved.name}」") else imported = saved
        }
    }

    fun applyImported(slots: List<String>) {
        val player = imported ?: return
        imported = null
        slots.forEach { PlayerChoices.select(it, player.key) }
        postNotice("已切换为「${player.name}」")
    }

    private fun run(label: String, failure: String = "", onFailure: ((String) -> Unit)? = null, block: suspend (Int) -> Unit) {
        if (busy) return
        notice = null
        cancellable = true
        activeTask = CustomFontActiveTask(label)
        val id = ++runId
        job = scope.launch {
            try {
                block(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (runId == id) {
                    val detail = error.message?.trim().orEmpty()
                    if (onFailure != null) onFailure(detail.ifEmpty { "下载失败，请重试" })
                    else postNotice(if (detail.isEmpty()) failure else "$failure：$detail", isError = true)
                }
            } finally {
                if (runId == id) {
                    runId++
                    activeTask = null
                    cancellable = true
                }
            }
        }
    }
}

private fun MscsPackage.displayName(): String = manifest.optString("name").trim().ifBlank { "播放器" }

private fun readPlayerPackage(context: Context, uri: Uri): MscsPackage =
    context.contentResolver.openInputStream(uri)?.use(MscsArchive::readAny) ?: error("无法读取所选文件")
