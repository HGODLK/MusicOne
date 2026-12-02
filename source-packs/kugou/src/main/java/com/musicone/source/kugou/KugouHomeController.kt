package com.musicone.source.kugou

import com.musicone.source.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock

/** 酷狗首页数据控制器：各分区独立加载、容错和缓存。 */
internal class KugouHomeController(
    private val scope: CoroutineScope,
    private val owner: () -> KugouHomeOwner,
    private val discovery: SourceDiscovery,
    private val dailyRecommendations: SourceDailyRecommendations,
    private val snapshots: KugouHomeSnapshotStore,
    private val persist: (KugouHomeState, () -> Unit) -> Unit = snapshots::save,
    private val prepareArtwork: suspend (KugouHomeState) -> Unit = {},
) : AutoCloseable {
    private val mutableState = MutableStateFlow(KugouHomeState())
    val state: StateFlow<KugouHomeState> = mutableState.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()
    private val versions = mutableMapOf<String, Long>()
    @Volatile private var closed = false
    private val snapshotRevision = java.util.concurrent.atomic.AtomicLong()
    private val persistence = kotlinx.coroutines.sync.Mutex()
    private var activated: KugouHomeOwner? = null
    private var artworkJob: Job? = null
    private var lastDailyAttemptDay: String? = null
    private var lastHomeAttemptDay: String? = null
    private var visible = true
    private val visibleOwners = mutableSetOf<Any>()

    @Synchronized fun updateVisibility(owner: Any, active: Boolean) {
        if (active) visibleOwners.add(owner) else visibleOwners.remove(owner)
        setVisible(visibleOwners.isNotEmpty())
    }
    private var recentRevision = 0L
    private var loadedRecentRevision = 0L

    fun invalidateRecent(account: String, playedTrack: SourceTrackDetails? = null) { scope.launch(Dispatchers.IO) {
        synchronized(this@KugouHomeController) {
            if (closed || owner().accountId != account) return@synchronized
            selectOwner()
            // 上报成功后先乐观置顶到本地最近播放快照，避免用户切回首页时苦等云端全量翻页完成。
            if (playedTrack != null) {
                val current = mutableState.value
                val existing = current.recent.tracks
                val existed = existing.any { it.stableId == playedTrack.stableId }
                val updated = listOf(playedTrack) + existing.filterNot { it.stableId == playedTrack.stableId }
                val total = if (existed) maxOf(current.recent.totalTracks, updated.size)
                    else maxOf(current.recent.totalTracks + 1, updated.size)
                mutableState.value = current.copy(
                    recent = current.recent.copy(tracks = updated, totalTracks = total),
                    recentLoaded = true,
                    recentError = null,
                )
                snapshotRevision.incrementAndGet()
            }
            recentRevision++
            if (visible && activated != null) start("recent", false)
        }
    } }

    @Synchronized fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (!value) {
            if (jobs["daily"]?.isActive == true) lastDailyAttemptDay = null
            if (jobs["home"]?.isActive == true) lastHomeAttemptDay = null
            if (jobs["recent"]?.isActive == true) recentRevision++
            jobs.values.forEach { it.cancel() }
        } else {
            // 回到首页时刷一次云端最近播放，同步其他设备听过的记录
            recentRevision++
            load()
        }
    }

    @Synchronized fun checkOwner(expected: KugouHomeOwner) {
        if (closed || owner() != expected) throw CancellationException("酷狗账号已变化，首页旧请求已取消")
    }

    /** 启动时只先恢复本地缓存，联网刷新等首页真正可见时再触发。 */
    @Synchronized fun restoreSnapshot() { selectOwner() }

    /** 切换账号时立刻清掉旧账号的首页数据和在途请求，等页面可见时再加载新账号缓存。 */
    @Synchronized fun clearMemory() {
        snapshotRevision.incrementAndGet()
        artworkJob?.cancel()
        artworkJob = null
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        versions.clear()
        activated = null
        lastDailyAttemptDay = null
        lastHomeAttemptDay = null
        recentRevision = 0
        loadedRecentRevision = 0
        mutableState.value = KugouHomeState()
    }

    /** 当前账号首次进入首页时先展示缓存再联网刷新一次，从子页面返回时不重复拉。 */
    fun load(): Job = scope.launch(Dispatchers.IO) {
        val expected = synchronized(this@KugouHomeController) { selectOwner() }
        val requests = synchronized(this@KugouHomeController) {
            checkOwner(expected)
            if (!visible) return@synchronized emptyList<Job>()
            val first = activated != expected
            activated = expected
            if (first) prepareSnapshotArtwork(expected)
            val today = snapshots.dayKey()
            val value = mutableState.value
            buildList {
                if ((!value.homeLoaded || value.homeDate != today) && lastHomeAttemptDay != today)
                    add(start("home", false))
                if (expected.accountId != null && (!value.dailyLoaded || value.dailyDate != today) && lastDailyAttemptDay != today)
                    add(start("daily", value.dailyLoaded))
                if (expected.accountId != null && (first || loadedRecentRevision != recentRevision)) add(start("recent", false))
            }
        }
        requests.joinAll()
    }

    fun refreshHome(): Job = scope.launch(Dispatchers.IO) {
        val requests = synchronized(this@KugouHomeController) {
            val expected = selectOwner()
            buildList {
                add(start("home", true))
                if (expected.accountId != null) { add(start("daily", true)); add(start("recent", true)) }
            }
        }
        requests.joinAll()
    }

    fun refreshDaily(): Job = start("daily", true)
    fun refreshRecent(): Job = start("recent", true)
    fun ensureRecent(): Job = start("recent", false)
    fun refreshRecommendations(): Job = start("home", true)
    fun refreshHomeSections(): Job = start("home", true)

    @Synchronized private fun selectOwner(): KugouHomeOwner {
        check(!closed) { "酷狗首页已停用" }
        val expected = owner()
        if (mutableState.value.owner != expected) {
            snapshotRevision.incrementAndGet()
            jobs.values.forEach { it.cancel() }
            jobs.clear()
            versions.clear()
            activated = null
            lastDailyAttemptDay = null
            lastHomeAttemptDay = null
            recentRevision = 0
            loadedRecentRevision = 0
            val cached = snapshots.read(expected.accountId)
            checkOwner(expected)
            mutableState.value = (cached ?: KugouHomeState()).copy(owner = expected)
            artworkJob?.cancel()
            prepareSnapshotArtwork(expected)
        }
        return expected
    }

    private fun prepareSnapshotArtwork(expected: KugouHomeOwner) {
        if (artworkJob?.isActive == true) return
        val snapshot = mutableState.value
        artworkJob = scope.launch(Dispatchers.IO) {
            try {
                currentCoroutineContext().ensureActive(); checkOwner(expected)
                prepareArtwork(snapshot)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* 封面预热失败不影响首页正常展示 */ }
        }
    }

    @Synchronized private fun start(part: String, refresh: Boolean): Job {
        val expected = selectOwner()
        if (!refresh) jobs[part]?.takeIf { it.isActive }?.let { return it }
        jobs[part]?.cancel()
        val version = (versions[part] ?: 0) + 1
        versions[part] = version
        // 每天自动刷新只尝试一次，避免失败后每次返回首页都反复弹错（手动刷新不受限）
        val requestedRecentRevision = recentRevision
        val homeAttemptDay = if (part == "home") snapshots.dayKey().also { lastHomeAttemptDay = it } else null
        val dailyAttemptDay = if (part == "daily") snapshots.dayKey().also { lastDailyAttemptDay = it } else null
        mutableState.value = mutableState.value.loading(part, true, null)
        return scope.launch(Dispatchers.IO) {
            try {
                currentCoroutineContext().ensureActive(); checkOwner(expected)
                val policy = if (refresh) SourceFetchPolicy.REFRESH else SourceFetchPolicy.CACHE_FIRST
                val update: (KugouHomeState) -> KugouHomeState = when (part) {
                    "home" -> {
                        val sections = mutableListOf<SourceHomeSection>()
                        val cursors = mutableSetOf<String>()
                        var cursor: String? = null
                        do {
                            currentCoroutineContext().ensureActive(); checkOwner(expected)
                            val page = discovery.home(SourceCursorRequest(cursor, policy = policy))
                            sections += page.items
                            cursor = page.nextCursor
                            check(cursor == null || cursors.add(cursor)) { "酷狗首页分页没有前进" }
                        } while (cursor != null);
                        { value: KugouHomeState -> value.copy(homeSections = sections.toList(), homeLoaded = true, homeDate = homeAttemptDay) }
                    }
                    "daily" -> {
                        val tracks = dailyRecommendations.dailyRecommendations(policy);
                        { value: KugouHomeState -> value.copy(daily = tracks, dailyLoaded = true, dailyDate = dailyAttemptDay) }
                    }
                    else -> {
                        val recent = discovery.recentSnapshot();
                        { value: KugouHomeState -> value.copy(recent = recent, recentLoaded = true) }
                    }
                }
                val context = currentCoroutineContext()
                context.ensureActive()
                val saved = synchronized(this@KugouHomeController) {
                    checkOwner(expected)
                    if (versions[part] != version) return@launch
                    val result = update(mutableState.value).loading(part, false, null)
                    mutableState.value = result
                    val revision = snapshotRevision.incrementAndGet()
                    if (part == "recent") {
                        loadedRecentRevision = requestedRecentRevision
                        // 如果拉取期间又有新的播放上报，等这次完事后再补拉一次
                        if (visible && recentRevision != requestedRecentRevision) start("recent", true)
                    }
                    result to revision
                }
                // 序列化和写磁盘单独加锁，不阻塞页面状态更新，且旧结果不覆盖新快照。
                // 首页、日推、最近播放各自完成时都会走到这里：先等一小段，期间有更新的快照就让它去写，
                // 三个分区接连完成时只整份写一次。快照已是当前账号的完整状态，切后台不再丢弃这次写盘。
                withContext(NonCancellable) {
                    val guard = {
                        if (closed || owner() != expected || snapshotRevision.get() != saved.second)
                            throw CancellationException("酷狗首页快照已更新")
                    }
                    delay(PERSIST_COALESCE_MS)
                    guard()
                    persistence.withLock {
                        guard()
                        persist(saved.first, guard)
                    }
                }
            } catch (cancelled: CancellationException) {
                synchronized(this@KugouHomeController) {
                    if (!closed && owner() == expected && versions[part] == version) {
                        mutableState.value = mutableState.value.loading(part, false, null)
                    }
                }
                throw cancelled
            }
            catch (failure: Exception) {
                // 页面切后台取消协程导致的中断不算报错，不弹错误提示
                val context = currentCoroutineContext()
                synchronized(this@KugouHomeController) {
                    context.ensureActive()
                    if (!closed && owner() == expected && versions[part] == version) {
                        mutableState.value = mutableState.value.loading(part, false, failure.message ?: "酷狗首页加载失败")
                    }
                }
            } finally {
                if (!currentCoroutineContext().isActive) synchronized(this@KugouHomeController) {
                    if (!closed && owner() == expected && versions[part] == version) {
                        mutableState.value = mutableState.value.loading(part, false, null)
                    }
                }
            }
        }.also { jobs[part] = it }
    }

    @Synchronized override fun close() {
        closed = true
        clearMemory()
    }
}

// 首页各分区接连完成时合并成一次快照写盘的等待时长
private const val PERSIST_COALESCE_MS = 800L

private fun KugouHomeState.loading(part: String, loading: Boolean, error: String?) = when (part) {
    "home" -> copy(loadingHome = loading, homeError = error)
    "daily" -> copy(loadingDaily = loading, dailyError = error)
    else -> copy(loadingRecent = loading, recentError = error)
}
