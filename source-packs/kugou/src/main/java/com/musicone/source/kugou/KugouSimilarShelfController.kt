package com.musicone.source.kugou

import com.musicone.source.sdk.SourceSimilarRecommendation
import com.musicone.source.sdk.SourceTrackDetails
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 酷狗首页货架 1（本机维护的相似推荐，参考 QQ 音乐货架 1 实现）状态。 */
internal data class KugouSimilarShelfState(
    val owner: KugouHomeOwner? = null,
    val baseTrack: SourceTrackDetails? = null,
    val pages: List<SourceSimilarRecommendation> = emptyList(),
    val loading: Boolean = false,
)

internal data class KugouSimilarShelfSnapshot(
    val pages: List<SourceSimilarRecommendation>,
    val refreshedDay: String,
)

/** 按账号持久化货架 1 本地快照，避免同天内反复向服务端重拉。 */
internal class KugouSimilarShelfSnapshotStore(
    private val directory: File,
    private val day: () -> String = ::kugouHomeDayKey,
) {
    fun dayKey(): String = day()

    fun read(account: String?): KugouSimilarShelfSnapshot? = runCatching {
        val target = file(account)
        if (!target.isFile) return null
        val root = JSONObject(target.readText(Charsets.UTF_8))
        val refreshedDay = root.optString("refreshedDay").trim()
        if (refreshedDay.isEmpty()) return null
        val rawPages = root.optJSONArray("pages") ?: return null
        val pages = buildList {
            for (index in 0 until rawPages.length()) {
                val item = rawPages.optJSONObject(index) ?: continue
                val base = readTrack(item.getJSONObject("base"))
                val title = item.optString("title").ifBlank { kugouSimilarShelfTitle(base) }
                val rawTracks = item.optJSONArray("tracks") ?: continue
                val tracks = buildList {
                    for (trackIndex in 0 until rawTracks.length()) {
                        add(readTrack(rawTracks.getJSONObject(trackIndex)))
                    }
                }
                if (tracks.isNotEmpty()) add(SourceSimilarRecommendation(base, title, tracks))
            }
        }
        pages.takeIf { it.isNotEmpty() }?.let { KugouSimilarShelfSnapshot(it, refreshedDay) }
    }.getOrNull()

    fun write(account: String?, snapshot: KugouSimilarShelfSnapshot) {
        if (snapshot.pages.isEmpty()) return
        directory.mkdirs()
        val pages = JSONArray()
        snapshot.pages.forEach { page ->
            val tracks = JSONArray()
            page.tracks.forEach { tracks.put(writeTrack(it)) }
            pages.put(
                JSONObject()
                    .put("base", writeTrack(page.baseTrack))
                    .put("title", page.title)
                    .put("tracks", tracks),
            )
        }
        val payload = JSONObject()
            .put("refreshedDay", snapshot.refreshedDay)
            .put("pages", pages)
        val target = file(account)
        val temp = File(directory, "${target.name}.${System.nanoTime()}.tmp")
        temp.writeText(payload.toString(), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(payload.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    private fun file(account: String?): File {
        require(account == null || account.toLongOrNull()?.let { it > 0 } == true)
        return File(directory, "similar-${account ?: "guest"}.json")
    }
}

/** 本机维护酷狗首页货架 1：从最近播放窗口随机挑种子，并发拉相似单曲、跨页去重并按天落盘。 */
internal class KugouSimilarShelfController(
    private val scope: CoroutineScope,
    private val ownerProvider: () -> KugouHomeOwner,
    private val snapshots: KugouSimilarShelfSnapshotStore,
    private val loadSimilar: suspend (SourceTrackDetails, Int) -> List<SourceTrackDetails>,
    private val shuffleSeeds: (List<SourceTrackDetails>) -> List<SourceTrackDetails> = { it.shuffled() },
    private val prepareArtwork: suspend (List<SourceSimilarRecommendation>) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(KugouSimilarShelfState())
    val state: StateFlow<KugouSimilarShelfState> = mutableState.asStateFlow()

    private var configuredOwner: KugouHomeOwner? = null
    private var recentCandidates: List<SourceTrackDetails> = emptyList()
    private var refreshedDay: String? = null
    private var lastAutoAttemptDay: String? = null
    private var snapshotLoaded = false
    private var loadJob: Job? = null
    private var generation = 0L

    @Synchronized fun clearMemory() {
        generation++
        loadJob?.cancel()
        loadJob = null
        configuredOwner = null
        recentCandidates = emptyList()
        refreshedDay = null
        lastAutoAttemptDay = null
        snapshotLoaded = false
        mutableState.value = KugouSimilarShelfState()
    }

    /** 根据当前账号和最近播放列表配置货架 1：先读本地缓存，当天未刷新时自动联网补充。 */
    @Synchronized fun configure(owner: KugouHomeOwner, recentTracks: List<SourceTrackDetails>) {
        val ownerChanged = configuredOwner != owner
        recentCandidates = kugouSimilarRecentCandidates(recentTracks)
        if (ownerChanged) {
            generation++
            val currentGen = generation
            loadJob?.cancel()
            configuredOwner = owner
            refreshedDay = null
            lastAutoAttemptDay = null
            snapshotLoaded = false
            mutableState.value = KugouSimilarShelfState(owner = owner, loading = owner.accountId != null)
            if (owner.accountId == null) {
                snapshotLoaded = true
                return
            }
            loadJob = scope.launch(Dispatchers.IO) {
                val cached = snapshots.read(owner.accountId)
                if (cached != null) runCatching { prepareArtwork(cached.pages) }
                synchronized(this@KugouSimilarShelfController) {
                    if (generation != currentGen || configuredOwner != owner) return@launch
                    snapshotLoaded = true
                    refreshedDay = cached?.refreshedDay
                    mutableState.value = KugouSimilarShelfState(
                        owner = owner,
                        baseTrack = cached?.pages?.firstOrNull()?.baseTrack,
                        pages = cached?.pages.orEmpty(),
                        loading = false,
                    )
                }
                refresh(force = false)
            }
            return
        }
        if (snapshotLoaded) refresh(force = false)
    }

    /** 刷新货架 1（force=false 时按天节流；force=true 时立即重新抽种子换一批）。 */
    @Synchronized fun refresh(force: Boolean = true) {
        val owner = configuredOwner ?: return
        if (owner.accountId == null || !snapshotLoaded) return
        val current = mutableState.value
        if (current.loading) return
        val today = snapshots.dayKey()
        if (!force) {
            if (current.pages.isNotEmpty() && refreshedDay == today) return
            if (lastAutoAttemptDay == today && current.pages.isEmpty()) return
        }
        val seeds = shuffleSeeds(recentCandidates).take(KUGOU_SIMILAR_PAGE_COUNT)
        val firstSeed = seeds.firstOrNull() ?: return
        if (!force) lastAutoAttemptDay = today
        val currentGen = ++generation
        val replaceWhenComplete = current.pages.isNotEmpty()
        val previousPages = current.pages
        mutableState.value = current.copy(baseTrack = firstSeed, loading = true)
        loadJob?.cancel()
        loadJob = scope.launch(Dispatchers.IO) {
            val pages = mutableListOf<SourceSimilarRecommendation>()
            val shownIds = if (replaceWhenComplete) {
                previousPages.flatMapTo(mutableSetOf()) { page -> page.tracks.map { it.stableId } }
            } else {
                mutableSetOf()
            }
            shownIds += seeds.map { it.stableId }
            try {
                coroutineScope {
                    val requests = seeds.map { seed ->
                        async(Dispatchers.IO) {
                            runCatching { loadSimilar(seed, KUGOU_SIMILAR_REQUEST_SIZE) }.getOrNull().orEmpty()
                        }
                    }
                    for (index in seeds.indices) {
                        currentCoroutineContext().ensureActive()
                        if (!isCurrent(owner, currentGen)) return@coroutineScope
                        val seed = seeds[index]
                        val fetched = requests[index].await()
                        val visible = fetched
                            .distinctBy { it.stableId }
                            .filterNot { it.stableId in shownIds }
                            .take(KUGOU_SIMILAR_PAGE_SIZE)
                        if (visible.isEmpty()) continue
                        shownIds += visible.map { it.stableId }
                        val page = SourceSimilarRecommendation(seed, kugouSimilarShelfTitle(seed), visible)
                        pages += page
                        if (!replaceWhenComplete && isCurrent(owner, currentGen)) {
                            synchronized(this@KugouSimilarShelfController) {
                                if (isCurrent(owner, currentGen)) {
                                    mutableState.value = mutableState.value.copy(
                                        baseTrack = pages.first().baseTrack,
                                        pages = pages.toList(),
                                        loading = true,
                                    )
                                }
                            }
                        }
                    }
                }
                if (pages.isNotEmpty()) runCatching { prepareArtwork(pages) }
                val shouldPersist = synchronized(this@KugouSimilarShelfController) {
                    if (!isCurrent(owner, currentGen)) return@launch
                    val finalPages = pages.takeIf { it.isNotEmpty() } ?: previousPages
                    mutableState.value = KugouSimilarShelfState(
                        owner = owner,
                        baseTrack = finalPages.firstOrNull()?.baseTrack ?: firstSeed,
                        pages = finalPages,
                        loading = false,
                    )
                    if (pages.isNotEmpty()) {
                        refreshedDay = today
                        true
                    } else false
                }
                if (shouldPersist) {
                    withContext(Dispatchers.IO) {
                        runCatching { snapshots.write(owner.accountId, KugouSimilarShelfSnapshot(pages.toList(), today)) }
                    }
                }
            } catch (cancelled: CancellationException) {
                synchronized(this@KugouSimilarShelfController) {
                    if (isCurrent(owner, currentGen)) {
                        mutableState.value = mutableState.value.copy(loading = false)
                    }
                }
                throw cancelled
            } catch (_: Throwable) {
                synchronized(this@KugouSimilarShelfController) {
                    if (isCurrent(owner, currentGen)) {
                        // 首页货架 1 是增强推荐，失败时不弹错误横幅，保留已有缓存。
                        mutableState.value = mutableState.value.copy(loading = false)
                    }
                }
            }
        }
    }

    private fun isCurrent(owner: KugouHomeOwner, expectedGen: Long): Boolean =
        configuredOwner == owner && ownerProvider() == owner && generation == expectedGen
}

internal fun kugouSimilarRecentCandidates(recentTracks: List<SourceTrackDetails>): List<SourceTrackDetails> =
    recentTracks
        .asSequence()
        .filter { it.track.identity.sourceId == KUGOU_SOURCE_ID && it.track.identity.remoteId.isNotBlank() }
        .distinctBy { it.stableId }
        .take(KUGOU_SIMILAR_RECENT_WINDOW_SIZE)
        .toList()

internal fun kugouSimilarShelfTitle(baseTrack: SourceTrackDetails): String =
    "听「${baseTrack.track.title}」也会喜欢"

internal const val KUGOU_SIMILAR_PAGE_COUNT = 3
internal const val KUGOU_SIMILAR_PAGE_SIZE = 3
internal const val KUGOU_SIMILAR_RECENT_WINDOW_SIZE = 20
