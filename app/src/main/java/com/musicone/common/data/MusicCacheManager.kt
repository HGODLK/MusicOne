package com.musicone

import android.content.Context
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheWriter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class MusicCacheState(
    val playlists: List<MusicPlaylist> = emptyList(),
    val cachedTracks: List<MusicTrack> = emptyList(),
    val statuses: Map<String, String> = emptyMap(),
    val audioDetails: Map<String, CachedAudioDetails> = emptyMap(),
    val blocked: Map<String, String> = emptyMap(),
    val protected: Set<String> = emptySet(),
    val usage: CacheUsage = CacheUsage(),
    val limits: CacheLimits = CacheLimits(),
    val appliedLimits: CacheLimits = CacheLimits(),
    val busyPlaylist: String? = null,
    val busyTrack: String? = null,
    val message: String? = null,
    val loading: Boolean = false,
    val initialized: Boolean = false,
    val directoryRevision: Long = 0,
)

/** 下载任务独立于页面生命周期，进度刷新不会重置歌单目录或重播入场动画。 */
@OptIn(FlowPreview::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MusicCacheManager private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val directory = CachePlaylistDirectory(context)
    private val offline = OfflineMusicStore(context)
    private val disk = MusicDiskCache.get(context)
    private val mutable = MutableStateFlow(MusicCacheState(limits = disk.limits.value, appliedLimits = disk.limits.value))
    val state = mutable.asStateFlow()
    @Volatile private var owners = emptyList<Pair<String, String>>()
    private val statusLock = Any()
    private var supplied = emptyList<MusicPlaylist>()
    private var configured = false
    private var batch: Job? = null
    private var loadJob: Job? = null
    private val operationMutex = Mutex()
    private val previewRevision = MutableStateFlow(0L)
    private val previews = CachePlaylistPreviews(directory, offline, mutable, { owners }) { previewRevision.update { it + 1 } }
    private val writers: MutableSet<CacheWriter> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<CacheWriter, Boolean>())
    private val settingsDraft = CacheSettingsDraft()

    @Synchronized fun stageCapacity(independent: Boolean, capacity: CacheCapacity) {
        val next = settingsDraft.select(disk.limits.value, independent, capacity)
        mutable.update { it.copy(limits = next) }
    }

    @Synchronized fun applyPendingSettings() {
        val pending = settingsDraft.consume() ?: return
        scope.launch { disk.applyLimits(pending) }
    }

    fun clear(mode: CacheClearMode) {
        val oldBatch = batch
        cancel()
        scope.launch { oldBatch?.join(); operationMutex.withLock {
            try {
                when (mode) {
                    CacheClearMode.ALL -> disk.clearAll()
                    CacheClearMode.ORDINARY -> disk.clearOrdinary()
                    CacheClearMode.OUTSIDE_PLAYLISTS -> {
                        val requestedOwners = directory.signature()
                        val library = MusicLibraryStore.get(context).state.value.playlists
                        val plan = directory.cleanupPlaylists(offline.recordedSources())
                        clearOutsideConfirmedCachePlaylists(plan) { identities ->
                            disk.clearOutsidePlaylists(identities) {
                                directory.signature() == requestedOwners && MusicLibraryStore.get(context).state.value.playlists == library
                            }
                        }
                    }
                }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { it.copy(message = if (error is CacheDirectoryUnconfirmedException)
                error.message else "部分缓存暂时无法清理，已保留缓存，请稍后重试") } }
            refreshStatuses()
        } }
    }

    init {
        scope.launch { previewRevision.debounce(250).collect {
            if (it > 0) { directory.save(mutable.value.playlists); refreshStatuses() }
        } }
        // 慢速下载时分片间隔可能超过防抖时长，再限一次频率，避免每个分片都重算全部歌单状态
        scope.launch { disk.audioRevision.debounce(250).throttleLatest(1_000).collect { refreshStatuses() } }
        // 歌单列表立即跟上，全部歌曲的缓存状态合并计算；歌词等不影响歌单的改动直接跳过。
        val libraryRevision = MutableStateFlow(0L)
        scope.launch { MusicLibraryStore.get(context).state.map { it.playlists }.distinctUntilChanged().collect { playlists ->
            mutable.update { old -> old.copy(playlists = replaceCacheProviderPlaylists(old.playlists, MusicSource.LOCAL, playlists)) }
            libraryRevision.update { it + 1 }
        } }
        scope.launch { libraryRevision.filter { it > 0 }.throttleLatest(1_000).collect { refreshStatuses() } }
    }

    suspend fun configure(source: MusicSource, incoming: List<MusicPlaylist>) = withContext(Dispatchers.IO) {
        val nextOwners = directory.signature()
        ensureActive()
        if (configured && nextOwners == owners && supplied == incoming) return@withContext
        val accountChanged = owners != nextOwners
        if (accountChanged) cancel()
        configured = true
        supplied = incoming
        owners = nextOwners
        loadJob?.cancel()
        previews.clear()
        loadJob = scope.launch {
            val cached = directory.cached()
            ensureActive()
            if (accountChanged) mutable.update { it.copy(directoryRevision = it.directoryRevision + 1, playlists = cached, cachedTracks = emptyList(), statuses = emptyMap(), audioDetails = emptyMap(), message = null) }
            else mutable.update { it.copy(directoryRevision = it.directoryRevision + 1, playlists = cached) }
            refreshStatuses()
            if (!offline.hasNetwork()) return@launch
            for (provider in directory.networkSources()) {
                try {
                    val remote = directory.remote(provider)
                    ensureActive()
                    if (owners != nextOwners || directory.signature() != nextOwners) return@launch
                    if (remote.isNotEmpty() || directory.signedIn(provider)) {
                        val merged = mergeCacheDirectoryTracks(remote, mutable.value.playlists)
                        mutable.update { it.copy(directoryRevision = it.directoryRevision + 1, playlists = replaceCacheProviderPlaylists(it.playlists, provider, merged)) }
                        directory.save(mutable.value.playlists)
                        refreshStatuses()
                        remote.filter { it.isPrimaryCachePlaylist }.forEach { favorite ->
                            val detail = directory.load(favorite)
                            ensureActive()
                            if (owners == nextOwners) updatePlaylist(detail)
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* 刷新失败保留已保存的目录，打开歌单时可以重试。 */ }
            }
            refreshStatuses()
        }
    }

    suspend fun preview(playlist: MusicPlaylist) = previews.load(playlist)

    fun open(playlist: MusicPlaylist) {
        val requestedOwners = owners
        scope.launch {
            if ((playlist.tracks.size >= playlist.count && playlist.tracks.isNotEmpty()) || !offline.hasNetwork()) {
                refreshStatuses(); return@launch
            }
            mutable.update { it.copy(loading = true, message = null) }
            try {
                val detail = directory.load(playlist)
                if (owners == requestedOwners && directory.signature() == requestedOwners) updatePlaylist(detail)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { it.copy(message = error.asUserMessage()) } }
            finally { mutable.update { it.copy(loading = false) }; refreshStatuses() }
        }
    }

    suspend fun selectionTracks(playlist: MusicPlaylist): List<MusicTrack> = withContext(Dispatchers.IO) {
        val requestedOwners = owners
        val detail = if (playlist.tracks.size < playlist.count) directory.load(playlist) else playlist
        check(owners == requestedOwners && directory.signature() == requestedOwners) { "账号已变化，请重新打开歌单" }
        check(detail.tracks.size >= detail.count) { "歌单歌曲尚未加载完整，请重试" }
        updatePlaylist(detail)
        detail.tracks.distinctBy { it.cacheIdentity() }
    }

    fun play(playlist: MusicPlaylist, onReady: (MusicPlaylist) -> Unit) {
        val requestedOwners = owners
        scope.launch {
            try {
                val detail = if (offline.hasNetwork() && playlist.tracks.size < playlist.count) directory.load(playlist) else playlist
                if (owners != requestedOwners || directory.signature() != requestedOwners) return@launch
                if (detail.tracks.isEmpty()) { mutable.update { it.copy(message = "暂无可播放歌曲") }; return@launch }
                updatePlaylist(detail)
                withContext(Dispatchers.Main) { onReady(detail) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { it.copy(message = error.asUserMessage()) } }
        }
    }

    fun cache(playlist: MusicPlaylist) {
        if (batch?.isCompleted == false) return
        val requestedOwners = owners
        mutable.update { it.copy(busyPlaylist = cachePlaylistKey(playlist), message = null) }
        batch = scope.launch {
            operationMutex.withLock {
                try {
                    if (!offline.hasNetwork()) throw PlatformApiException("请联网后缓存歌曲")
                    val detail = if (playlist.tracks.size < playlist.count || playlist.tracks.isEmpty()) directory.load(playlist) else playlist
                    ensureActive()
                    check(directory.signature() == requestedOwners) { "账号已变化，缓存任务已停止" }
                    updatePlaylist(detail)
                    val resolver = PlatformPlaybackResolver(context, requestOrigin = PlaybackRequestOrigin.BATCH_CACHE)
                    val failed = java.util.concurrent.atomic.AtomicInteger(0)
                    // 最多 BATCH_CACHE_PARALLEL 首同时下载；每次真正开始下载与上一次相隔随机 3～8 秒，避免集中请求平台
                    val slots = kotlinx.coroutines.sync.Semaphore(BATCH_CACHE_PARALLEL)
                    var nextStartAt = 0L
                    coroutineScope {
                        for (track in detail.tracks.distinctBy { it.cacheIdentity() }) {
                            ensureActive()
                            check(directory.signature() == requestedOwners) { "账号已变化，缓存任务已停止" }
                            if (track.source == MusicSource.LOCAL) { setStatus(track, "本地文件 · 无需缓存"); continue }
                            if (offline.keys(track).any(offline::complete)) { setStatus(track, offline.status(track)); continue }
                            disk.blockReason(track)?.let { setStatus(track, it); throw CacheQuotaException(it) }
                            setStatus(track, "等待缓存")
                            slots.acquire()
                            val wait = nextStartAt - android.os.SystemClock.elapsedRealtime()
                            if (wait > 0) delay(wait)
                            nextStartAt = android.os.SystemClock.elapsedRealtime() +
                                kotlin.random.Random.nextLong(BATCH_CACHE_GAP_MIN_MS, BATCH_CACHE_GAP_MAX_MS + 1)
                            launch {
                                try { cacheOne(track, resolver, requestedOwners) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (quota: CacheQuotaException) { setStatus(track, quota.message.orEmpty()); throw quota }
                                catch (error: Exception) {
                                    if (error.stopsSourcePlaybackFallback()) throw error
                                    failed.incrementAndGet(); setStatus(track, "缓存失败 · ${error.asUserMessage()}")
                                } finally { slots.release() }
                            }
                        }
                    }
                    mutable.update { it.copy(message = if (failed.get() == 0) "本次缓存处理完成" else "${failed.get()} 首缓存失败，可重试") }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { mutable.update { it.copy(message = error.asUserMessage()) } }
                finally {
                    mutable.update { it.copy(busyPlaylist = null, busyTrack = null) }
                    refreshStatuses()
                }
            }
        }
    }

    /** 批量缓存中的单首：解析首选音质、整首写入、校验完整性并预热歌词；并发调用，写入器各自登记以便取消。 */
    private suspend fun cacheOne(track: MusicTrack, resolver: PlatformPlaybackResolver, requestedOwners: Any?) = coroutineScope {
        mutable.update { it.copy(busyTrack = track.title) }
        val preferred = PlaybackQualityPreferences(context).read(track.source)
        val resolved = resolver.resolvePreferred(track, preferred)
        if (resolved.source.trial) throw PlatformApiException("只有试听音源")
        ensureActive()
        check(directory.signature() == requestedOwners) { "账号已变化，缓存任务已停止" }
        val key = playbackCacheKey(context, resolved.track)
        val url = cacheDownloadUrl(resolved.source)
        val upstream = DefaultDataSource.Factory(context, DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(mapOf("User-Agent" to PlatformHttp.DEFAULT_USER_AGENT))
            .setConnectTimeoutMs(8_000).setReadTimeoutMs(8_000))
        val dataSource = disk.streamingFactory(upstream, strict = true).createDataSource()
        val downloadSpec = cacheDownloadSpec(resolved.source, upstream, disk.audio, key) { write ->
            ensureActive()
            check(directory.signature() == requestedOwners) { "账号已变化，缓存任务已停止" }
            write()
        }
        val currentWriter = CacheWriter(dataSource, downloadSpec, null) { length, bytes, _ ->
            ensureActive()
            setStatus(track, if (length > 0) "正在缓存 ${(bytes * 100 / length).coerceIn(0, 100)}%" else "正在缓存")
        }
        writers += currentWriter
        try { currentWriter.cache() } finally { writers -= currentWriter }
        ensureActive()
        if (resolved.source.verificationPending) {
            val duration = cachedAudioDuration(disk.audio, key, url)
            val full = duration != null && mediaDurationMatches(duration, track.durationMs)
            offline.verify(key, full)
            if (!full) { offline.remove(track); throw PlatformApiException("该音源不是完整歌曲") }
        }
        if (!offline.complete(key)) throw PlatformApiException("音频未完整缓存，请重试")
        disk.audioChanged()
        setStatus(track, offline.status(track))
        // 预热的是音源歌词缓存，AI 歌词层不参与。
        try { resolver.sourceLyrics(resolved.track) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* 歌词失败不影响已完成的音频。 */ }
    }

    fun cacheTrack(track: MusicTrack) = cache(singleTrackPlaylist(track))
    fun removeTrack(track: MusicTrack) = remove(singleTrackPlaylist(track))
    fun cancel() { writers.forEach(CacheWriter::cancel); batch?.cancel() }
    private fun singleTrackPlaylist(track: MusicTrack) = MusicPlaylist("cache-track:${track.id}", track.source,
        track.title, "", "", 1, track.artworkStart, track.artworkEnd, track.artworkMark, listOf(track), track.artworkUrl)

    fun remove(playlist: MusicPlaylist) {
        removeTracks(playlist.tracks)
    }

    fun removeTracks(tracks: List<MusicTrack>) {
        val oldBatch = batch
        cancel()
        scope.launch {
            oldBatch?.join()
            operationMutex.withLock {
                try {
                    disk.removeTracks(tracks)
                    refreshStatuses()
                    mutable.update { it.copy(message = null) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { mutable.update { it.copy(message = error.asUserMessage()) } }
            }
        }
    }

    private fun updatePlaylist(playlist: MusicPlaylist) {
        if (!isCacheLibraryPlaylist(playlist)) return
        mutable.update { state -> state.copy(playlists = canonicalCachePlaylists(
            state.playlists.filterNot { cachePlaylistKey(it) == cachePlaylistKey(playlist) } + playlist)) }
        directory.save(mutable.value.playlists)
    }

    private fun refreshStatuses() = synchronized(statusLock) {
        val playlists = mutable.value.playlists
        val requestedOwners = owners
        val tracks = (playlists.flatMap { it.tracks } + (MusicSource.entries + offline.recordedSources()).distinct().flatMap(offline::savedTracks))
            .distinctBy { it.cacheIdentity() }
        val protected = disk.protectedIdentities()
        val snapshot = offline.snapshot()
        val cached = tracks.filter { it.source != MusicSource.LOCAL && it.cacheIdentity() in snapshot.cached }
        val statuses = tracks.associate { track -> track.cacheIdentity() to if (track.source == MusicSource.LOCAL) "本地文件 · 无需缓存"
            else when (track.cacheIdentity()) {
                in snapshot.complete -> "已缓存 · ${if (track.cacheIdentity() in protected) "受保护" else "可被清理"}"
                in snapshot.cached -> "部分缓存"
                else -> "未缓存"
            } }
        val usage = disk.usage()
        val blocked = disk.blockReasons(tracks, usage)
        if (owners != requestedOwners || mutable.value.playlists != playlists) return@synchronized
        mutable.update { state -> state.copy(initialized = true, cachedTracks = cached, protected = protected, usage = usage,
            limits = settingsDraft.pending ?: disk.limits.value, appliedLimits = disk.limits.value,
            blocked = blocked, audioDetails = snapshot.audioDetails, statuses = statuses.mapValues { (id, text) ->
                state.statuses[id]?.takeIf { it.startsWith("缓存失败") || (state.busyPlaylist != null && (it.startsWith("正在缓存") || it == "等待缓存")) } ?: text
            }) }
    }
    private fun setStatus(track: MusicTrack, text: String) {
        val id = track.cacheIdentity()
        mutable.update { if (it.statuses[id] == text) it else it.copy(statuses = it.statuses + (id to text)) }
    }

    companion object {
        /** 批量缓存最多同时下载的歌曲数。 */
        private const val BATCH_CACHE_PARALLEL = 3
        /** 相邻两首开始下载的最小／最大间隔（随机取值）。 */
        private const val BATCH_CACHE_GAP_MIN_MS = 3_000L
        private const val BATCH_CACHE_GAP_MAX_MS = 8_000L
        @Volatile private var instance: MusicCacheManager? = null
        fun get(context: Context): MusicCacheManager = instance ?: synchronized(this) {
            instance ?: MusicCacheManager(context.applicationContext).also { instance = it }
        }
        fun available(): MusicCacheManager? = instance
    }
}
