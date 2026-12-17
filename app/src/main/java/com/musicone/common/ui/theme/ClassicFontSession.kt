package com.musicone

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 下载好以后用在哪：整个应用，或自定义字体的回退。 */
internal enum class ClassicFontUse { APP, CUSTOM_FALLBACK }

internal data class ClassicFontForm(val use: ClassicFontUse, val channel: CustomFontDownloadChannel,
    val ghProxyPrefix: String, val error: String? = null)

/**
 * 经典字体的下载会话，独立于设置页，离开页面不中断。全部文件校验通过后才切换字体，取消或失败都保持原样。
 * 状态只在主线程改写；[runId] 让已取消任务的迟到回调失效。
 */
internal object ClassicFontSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var runId = 0

    var form by mutableStateOf<ClassicFontForm?>(null)
        private set
    /** 弹窗可以先收起，下载照常进行。 */
    var visible by mutableStateOf(false)
        private set
    var task by mutableStateOf<CustomFontActiveTask?>(null)
        private set

    /** 手机上有经典字体就直接切换，一个都没有才打开下载弹窗。 */
    fun choose(use: ClassicFontUse) {
        if (ClassicFontStore.state == ClassicFontState.NONE) openDownload(use) else apply(use)
    }

    fun openDownload(use: ClassicFontUse) {
        if (task == null) {
            val config = CustomFontStore.config
            form = ClassicFontForm(use, config.downloadChannel, config.ghProxyPrefix)
        }
        visible = true
    }

    fun update(transform: (ClassicFontForm) -> ClassicFontForm) { if (task == null) form = form?.let(transform) }

    fun dismiss() { visible = false }

    fun start(context: Context) {
        ClassicFontStore.initialize(context)
        start(::downloadClassicFont)
    }

    internal fun start(download: suspend (url: String, target: File, onBytes: (Long) -> Unit) -> Unit) {
        val current = form ?: return
        if (task != null) return
        if (current.channel == CustomFontDownloadChannel.GHPROXY) validateGhProxyPrefix(current.ghProxyPrefix)?.let {
            form = current.copy(error = it)
            return
        }
        val ready = current.copy(ghProxyPrefix = normalizeGhProxyPrefix(current.ghProxyPrefix), error = null)
        form = ready
        CustomFontStore.updateDownloadOptions(ready.channel, ready.ghProxyPrefix)
        install(ready, ClassicFontStore.installer { file, target, onBytes ->
            download(resolveCustomFontDownloadUrl(ClassicFontPack.ROOT + file.path, ready.channel, ready.ghProxyPrefix), target, onBytes)
        })
    }

    private fun install(request: ClassicFontForm, installer: ClassicFontInstaller) {
        val label = "正在下载经典字体"
        task = CustomFontActiveTask(label, 0L, ClassicFontPack.totalBytes)
        // 下载途中用户改选了别的字体，下完就不再替他切换。
        val chosen = selection(request.use)
        val id = ++runId
        job = scope.launch {
            try {
                var reportedAt = 0L
                installer.install { done, total ->
                    val now = System.nanoTime()
                    if (now - reportedAt >= 80_000_000L || done == total) {
                        reportedAt = now
                        scope.launch { if (runId == id && task != null) task = CustomFontActiveTask(label, done, total) }
                    }
                }
                if (runId != id) return@launch
                ClassicFontStore.refresh()
                check(ClassicFontStore.state == ClassicFontState.FULL) { "字体文件不完整，请重试" }
                if (selection(request.use) == chosen) apply(request.use)
                visible = false
                form = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (runId == id) form = request.copy(error = error.message?.trim().orEmpty().ifEmpty { "下载失败，请重试或更换线路" })
            } finally {
                if (runId == id) task = null
            }
        }
    }

    fun cancel() {
        if (task == null) return
        runId++
        job?.cancel()
        task = null
        form = form?.copy(error = "已取消，下载好的部分会保留，可以继续")
    }

    /** 等当前下载结束，供单测使用。 */
    internal suspend fun join() { job?.join() }

    private fun selection(use: ClassicFontUse): Any = when (use) {
        ClassicFontUse.APP -> ExperiencePreferences.options.fontMode
        ClassicFontUse.CUSTOM_FALLBACK -> CustomFontStore.config.fallback
    }

    private fun apply(use: ClassicFontUse) = when (use) {
        ClassicFontUse.APP -> ExperiencePreferences.update(ExperiencePreferences.options.copy(fontMode = AppFontMode.CLASSIC))
        ClassicFontUse.CUSTOM_FALLBACK -> CustomFontStore.updateFallback(CustomFontFallback.CLASSIC)
    }
}

private suspend fun downloadClassicFont(url: String, target: File, onBytes: (Long) -> Unit) {
    downloadHttpToFile(url, target, ClassicFontPack.files.maxOf { it.size }) { done, _ -> onBytes(done) }
}
