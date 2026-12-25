package com.musicone.playerstyle.market

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.musicone.CustomFontActiveTask
import com.musicone.CustomFontNotice
import com.musicone.CustomFontStore
import com.musicone.MusicOneVersion
import com.musicone.downloadHttpToFile
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.MscsStore
import com.musicone.playerstyle.PlayerChoices
import com.musicone.playerstyle.clearMscsUserData
import com.musicone.playerstyle.forPlayerImport
import com.musicone.playerstyle.isMscsPreset
import com.musicone.resolveCustomFontDownloadUrl
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 试用中的主题：包只在内存里，关掉即丢弃。 */
internal data class MarketTrial(val theme: MarketTheme, val pack: MscsPackage)

private const val INDEX_MAX_BYTES = 1L * 1024L * 1024L

/**
 * 主题市场会话，独立于页面，离开市场页不会中断下载。状态只在主线程改写；[runId] 让已取消任务的迟到回调失效。
 * 下载线路与 ghproxy 前缀沿用字体、播放器导入的共享配置。
 */
internal object ThemeMarketSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var indexJob: Job? = null
    private var runId = 0
    private var indexRunId = 0

    /** null 表示还没拿到过列表（网络和缓存都没有）。 */
    var themes by mutableStateOf<List<MarketTheme>?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    /** 从市场安装的主题 id → 包哈希。 */
    var records by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var detail by mutableStateOf<MarketTheme?>(null)
        private set
    var trial by mutableStateOf<MarketTrial?>(null)
        private set
    var activeTask by mutableStateOf<CustomFontActiveTask?>(null)
        private set
    /** 写入磁盘期间不可取消，避免提示已取消但实际已经保存。 */
    var cancellable by mutableStateOf(true)
        private set
    var notice by mutableStateOf<CustomFontNotice?>(null)
        private set

    val busy get() = activeTask != null

    fun postNotice(text: String, isError: Boolean = false) { notice = CustomFontNotice(text, isError) }

    fun clearNotice(ended: CustomFontNotice) { if (notice?.id == ended.id) notice = null }

    /**
     * 先显示缓存，再静默拉最新索引；拉取失败时保留已有列表，只在没有任何列表时显示错误。
     * [restart] 用于切换线路：放弃进行中的请求，用新线路重拉；[indexRunId] 让旧请求的迟到结果失效。
     */
    fun refresh(context: Context, restart: Boolean = false) {
        if (indexJob?.isActive == true) {
            if (!restart) return
            indexJob?.cancel()
        }
        val id = ++indexRunId
        val app = context.applicationContext
        val version = installedVersion(app)
        loading = true
        loadError = null
        indexJob = scope.launch {
            val store = ThemeMarketStore(app)
            try {
                if (themes == null) {
                    withContext(Dispatchers.IO) { store.cachedIndex() }?.let { cached ->
                        runCatching { parseThemeMarketIndex(cached, version) }.getOrNull()?.let { show(store, it) }
                    }
                }
                val text = withContext(Dispatchers.IO) { fetchIndex(app) }
                val parsed = parseThemeMarketIndex(text, version)
                withContext(Dispatchers.IO) { store.saveIndex(text) }
                show(store, parsed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (indexRunId != id) return@launch
                val detail = error.message?.trim().orEmpty().ifEmpty { "获取主题列表失败" }
                if (themes == null) loadError = detail else postNotice("刷新失败：$detail", isError = true)
            } finally {
                if (indexRunId == id) loading = false
            }
        }
    }

    private suspend fun show(store: ThemeMarketStore, list: List<MarketTheme>) {
        records = withContext(Dispatchers.IO) { list.mapNotNull { theme -> store.recordedSha(theme.id)?.let { theme.id to it } }.toMap() }
        themes = list
    }

    fun openDetail(theme: MarketTheme) { if (trial == null) detail = theme }

    fun dismissDetail() { if (!busy) detail = null }

    fun closeTrial() { trial = null }

    fun cancelActive() {
        if (!busy || !cancellable) return
        runId++
        job?.cancel()
        activeTask = null
        postNotice("已取消当前任务")
    }

    fun startTrial(context: Context, theme: MarketTheme) {
        val app = context.applicationContext
        run("正在下载「${theme.name}」…", "试用失败") { id ->
            val pack = download(app, theme, id)
            trial = MarketTrial(theme, withContext(Dispatchers.Default) { pack.forPlayerImport() })
        }
    }

    /** 获取或更新：校验哈希后覆盖保存，记下哈希；正在使用的播放器覆盖后直接生效。 */
    fun install(context: Context, theme: MarketTheme) {
        val app = context.applicationContext
        val updating = theme.id in records
        run("正在下载「${theme.name}」…", if (updating) "更新失败" else "获取失败") { id ->
            val pack = download(app, theme, id)
            require(!isMscsPreset(pack.manifest)) { "这是预设，不是播放器" }
            val ready = withContext(Dispatchers.Default) { pack.forPlayerImport() }
            require(ready.manifest.optString("id") == theme.id) { "主题包与市场记录不一致" }
            cancellable = false
            activeTask = CustomFontActiveTask("正在保存「${theme.name}」…")
            withContext(NonCancellable + Dispatchers.IO) {
                MscsStore(app).save(ready, asCopy = false)
                ThemeMarketStore(app).record(theme.id, theme.sha256)
            }
            records = records + (theme.id to theme.sha256)
            postNotice(if (updating) "已更新「${theme.name}」" else "已获取「${theme.name}」")
        }
    }

    fun delete(context: Context, theme: MarketTheme) {
        val app = context.applicationContext
        run("正在删除「${theme.name}」…", "删除失败") {
            cancellable = false
            val key = "custom:${theme.id}"
            withContext(NonCancellable + Dispatchers.IO) {
                MscsStore(app).delete(theme.id)
                clearMscsUserData(app, key)
                ThemeMarketStore(app).forget(theme.id)
            }
            PlayerChoices.remove(key)
            records = records - theme.id
            postNotice("已删除「${theme.name}」")
        }
    }

    fun apply(theme: MarketTheme, slots: List<String>) {
        slots.forEach { PlayerChoices.select(it, "custom:${theme.id}") }
        postNotice("已切换为「${theme.name}」")
    }

    private suspend fun download(app: Context, theme: MarketTheme, id: Int): MscsPackage {
        val config = CustomFontStore.config
        val store = MscsStore(app)
        val label = "正在下载「${theme.name}」"
        var reportedAt = 0L
        val progress: (Long, Long) -> Unit = { done, total ->
            val now = System.nanoTime()
            if (now - reportedAt >= 80_000_000L || done == total) {
                reportedAt = now
                scope.launch { if (runId == id) activeTask = CustomFontActiveTask(label, done, total) }
            }
        }
        suspend fun fetch(source: String) = store.download(
            resolveCustomFontDownloadUrl(source, config.downloadChannel, config.ghProxyPrefix), theme.sha256, progress)
        // 附件线路不可用时沿用仓库原包，两条线路都校验同一份哈希。
        if (theme.releaseUrl != null) try {
            return fetch(theme.releaseUrl)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportedAt = 0L
        }
        return fetch(theme.url)
    }

    private suspend fun fetchIndex(app: Context): String {
        val config = CustomFontStore.config
        val url = resolveCustomFontDownloadUrl(THEME_MARKET_INDEX_URL, config.downloadChannel, config.ghProxyPrefix)
        val temp = File(app.cacheDir, "theme_index_${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            downloadHttpToFile(url, temp, INDEX_MAX_BYTES) { _, _ -> }
            return temp.readText()
        } finally {
            temp.delete()
        }
    }

    private fun installedVersion(app: Context): MusicOneVersion? = runCatching {
        MusicOneVersion.installed(app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty())
    }.getOrNull()

    private fun run(label: String, failure: String, block: suspend (Int) -> Unit) {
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
                    postNotice(if (detail.isEmpty()) failure else "$failure：$detail", isError = true)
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
