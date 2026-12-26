package com.musicone

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.musicone.source.sdk.*
import com.musicone.sourceintegration.*

internal data class MainSourceLibraryUiState(
    val signedIn: Boolean = false,
    val favoritePlaylist: MusicPlaylist? = null,
    val createdPlaylists: List<MusicPlaylist> = emptyList(),
    val collectedPlaylists: List<MusicPlaylist> = emptyList(),
    // 收藏的专辑与收藏的歌单分开存放，两个分区各自加载、各自失败。
    val collectedAlbums: List<MusicPlaylist> = emptyList(),
    val loadingFavorites: Boolean = false,
    val loadingCreated: Boolean = false,
    val loadingCollected: Boolean = false,
    val loadingAlbums: Boolean = false,
    val favoritesMessage: String? = null,
    val createdMessage: String? = null,
    val collectedMessage: String? = null,
    val albumsMessage: String? = null,
    /** 已经有过读取结果（含失败）的分区；之后刷新时保留空提示，不先撤掉再放回。 */
    val settledSections: Set<SourceLibrarySection> = emptySet(),
    val updatingCollections: Set<String> = emptySet(),
    val collectionMessage: String? = null,
    val artworkVersions: Map<String, Long> = emptyMap(),
)

internal class MainSourceLibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = PlatformPreferences(application)
    private var configuredSource = preferences.selectedSource()
    private val controller = SourcePackageController.get(application)
    private val _state = MutableStateFlow(MainSourceLibraryUiState())
    val state: StateFlow<MainSourceLibraryUiState> = _state.asStateFlow()
    private var configurationKey = ""
    private var favoritesJob: Job? = null
    private var createdJob: Job? = null
    private var collectedJob: Job? = null
    private var albumsJob: Job? = null
    private val collectionJobs = mutableMapOf<String, Job>()
    private var favoriteChanges: Map<String, Pair<MusicTrack, Boolean>> = emptyMap()
    private val favoriteSnapshot = MainSourceFavoritePlaylistSnapshot()
    private val snapshots = MainSourceLibrarySnapshotStore(application)
    private var configuredNamespace = ""
    // 已经把本地存档读进界面的账号；启动时两次配置紧挨着，第一次的读取会被第二次取消。
    private var restoredNamespace = ""
    private var restoreJob: Job? = null
    private var changesJob: Job? = null
    private val restoreRefresh = MainSourceLibraryRestoreRefresh()

    private fun favoriteAccess(source: MusicSource, signedIn: Boolean): MainSourceFavoriteAccess {
        val entry = controller.running(source.id)?.entry
        return mainSourceFavoriteAccess(signedIn, source.requiresAccount, entry?.authentication != null,
            SourceLibrarySection.FAVORITE_TRACKS in entry?.collections?.librarySections.orEmpty())
    }

    private suspend fun loadLibrary(source: MusicSource, section: SourceLibrarySection, policy: SourceFetchPolicy): List<MusicPlaylist> {
        val service = requireNotNull(controller.running(source.id)?.entry?.collections) { "音源未启用资料库" }
        return service.loadMainSourceLibrary(section, policy).map { it.toMusicPlaylist() }
    }
    private fun collectionsOf(state: MainSourceLibraryUiState, album: Boolean): List<MusicPlaylist> =
        if (album) state.collectedAlbums else state.collectedPlaylists

    fun syncFavoriteChanges(changes: Map<String, Pair<MusicTrack, Boolean>>) {
        favoriteChanges = changes
        _state.update { state -> state.copy(favoritePlaylist = favoriteSnapshot.present(changes)) }
    }

    fun toggleCollected(playlist: MusicPlaylist) {
        val favorites = controller.running(configuredSource.id)?.entry?.favorites
        if (!playlist.canCollectWith(favorites, preferences.readSession(configuredSource).account?.userId)) return
        if (playlist.id in _state.value.updatingCollections) return
        val session = preferences.readSession(configuredSource)
        val requestedKey = configurationKey
        // 专辑与歌单各有一份收藏列表，切换时只改对应的那一份。
        val album = playlist.isSourceAlbum
        val collected = collectionsOf(_state.value, album).none { sameSourceCollection(it, playlist, favorites, session.account?.userId) }
        collectionJobs[playlist.id] = viewModelScope.launch {
            _state.update { it.copy(updatingCollections = it.updatingCollections + playlist.id, collectionMessage = null) }
            try {
                requireNotNull(controller.running(session.source.id)?.entry?.favorites).setCollectionFavorite(playlist.toSourceCollection(session.account?.userId), collected)
                if (configurationKey == requestedKey) {
                    if (album) albumsJob?.cancel() else collectedJob?.cancel()
                    _state.update {
                        val remaining = collectionsOf(it, album).filterNot { item -> sameSourceCollection(item, playlist, favorites, session.account?.userId) }
                        val updated = if (collected) listOf(playlist) + remaining else remaining
                        if (album) it.copy(collectedAlbums = updated, loadingAlbums = false,
                            settledSections = it.settledSections + SourceLibrarySection.SAVED_ALBUMS)
                        else it.copy(collectedPlaylists = updated, loadingCollected = false,
                            settledSections = it.settledSections + SourceLibrarySection.SAVED_COLLECTIONS)
                    }
                    val playlists = collectionsOf(_state.value, album)
                    withContext(Dispatchers.IO) {
                        if (album) snapshots.saveAlbums(session, playlists) else snapshots.saveCollected(session, playlists)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (configurationKey == requestedKey) _state.update { it.copy(collectionMessage = error.asUserMessage()) }
            } finally {
                if (configurationKey == requestedKey) _state.update { it.copy(updatingCollections = it.updatingCollections - playlist.id) }
            }
        }
    }

    fun configure(source: MusicSource, sessionRevision: Long) {
        val session = preferences.readSession(source)
        val accountState = controller.running(source.id)?.entry?.authentication?.currentAccount()
        val authenticated = accountState == null || accountState.status == SourceSessionStatus.AUTHENTICATED
        val key = "$source\n$sessionRevision\n${session.credential}\n$authenticated"
        if (key == configurationKey) return
        configurationKey = key
        restoreJob?.cancel()
        changesJob?.cancel()
        restoreRefresh.cancel()
        favoritesJob?.cancel()
        createdJob?.cancel()
        collectedJob?.cancel()
        albumsJob?.cancel()
        collectionJobs.values.forEach { it.cancel() }
        collectionJobs.clear()
        configuredSource = source
        val signedIn = authenticated && session.credential.isNotBlank() && session.account != null
        val readable = signedIn || favoriteAccess(source, signedIn) == MainSourceFavoriteAccess.AVAILABLE
        // 存档还没读完就不能按“同账号续期”保留现状：此时界面是空的，离线冷启动没有联网结果补上，会一直读不到存档。
        val namespaceUnchanged = readable && configuredNamespace == session.cacheNamespace()
        val sameAccount = namespaceUnchanged && restoredNamespace == configuredNamespace
        configuredNamespace = if (readable) session.cacheNamespace() else ""
        // 账号真的变了才丢弃待同步的收藏改动；只是存档没读完时保留，重新读一遍存档即可。
        if (!namespaceUnchanged) {
            favoriteChanges = emptyMap()
            favoriteSnapshot.clear()
        }
        if (!sameAccount) restoredNamespace = ""
        val restoration = if (readable) restoreRefresh.begin() else null
        // 同账号续期只更新请求归属，不能先清空已显示的目录。
        _state.value = if (sameAccount) _state.value.copy(
            loadingFavorites = false, loadingCreated = false, loadingCollected = false, loadingAlbums = false,
            updatingCollections = emptySet(), collectionMessage = null,
        ) else MainSourceLibraryUiState(signedIn = signedIn)
        if (restoration == null) return
        session.account?.let { account ->
            changesJob = viewModelScope.observeSourceLibraryChanges(controller.running(source.id)?.entry?.collections,
                account.userId, { configurationKey == key }) { sections ->
                if (restoreRefresh.defer(SourceFetchPolicy.CACHE_FIRST, emptySet())) return@observeSourceLibraryChanges
                if (SourceLibrarySection.FAVORITE_TRACKS in sections) loadFavorites(session, key)
                if (SourceLibrarySection.CREATED_COLLECTIONS in sections) loadCreated(session, key)
                if (SourceLibrarySection.SAVED_COLLECTIONS in sections) loadCollected(session, key)
                if (SourceLibrarySection.SAVED_ALBUMS in sections) loadAlbums(session, key)
            }
        }
        restoreJob = viewModelScope.launch {
            if (!sameAccount) {
                val cached = withContext(Dispatchers.IO) { snapshots.read(session) }
                if (key != configurationKey) return@launch
                cached.favoritePlaylist?.let(favoriteSnapshot::record)
                _state.value = cached.copy(signedIn = signedIn, favoritePlaylist = favoriteSnapshot.present(favoriteChanges))
                restoredNamespace = session.cacheNamespace()
            }
            val request = restoreRefresh.complete(restoration) ?: return@launch
            loadFavorites(session, key, request.forceArtworkIds, request.policy)
            loadCreated(session, key, request.forceArtworkIds, request.policy)
            loadCollected(session, key, request.forceArtworkIds, request.policy)
            loadAlbums(session, key, request.forceArtworkIds, request.policy)
        }
    }

    fun refresh() {
        refresh(SourceFetchPolicy.REFRESH, emptySet())
    }

    fun refreshAfterPlaylistReturn(playlistId: String, contentChanged: Boolean) {
        refresh(libraryReturnFetchPolicy(contentChanged), forcedArtworkRefreshIds(playlistId, contentChanged))
    }

    private fun refresh(policy: SourceFetchPolicy, forceArtworkIds: Set<String>) {
        val session = preferences.readSession(configuredSource)
        if ((!_state.value.signedIn || session.account == null) &&
            favoriteAccess(configuredSource, false) != MainSourceFavoriteAccess.AVAILABLE) return
        if (restoreRefresh.defer(policy, forceArtworkIds)) return
        loadFavorites(session, configurationKey, forceArtworkIds, policy)
        loadCreated(session, configurationKey, forceArtworkIds, policy)
        loadCollected(session, configurationKey, forceArtworkIds, policy)
        loadAlbums(session, configurationKey, forceArtworkIds, policy)
    }

    private fun loadFavorites(
        session: PlatformSession,
        requestedKey: String,
        forceArtworkIds: Set<String> = emptySet(),
        policy: SourceFetchPolicy = SourceFetchPolicy.CACHE_FIRST,
    ) {
        if (favoriteAccess(session.source, _state.value.signedIn && session.account != null) != MainSourceFavoriteAccess.AVAILABLE) return
        favoritesJob?.cancel()
        favoritesJob = viewModelScope.launch {
            _state.update { it.copy(loadingFavorites = true, favoritesMessage = null) }
            try {
                val playlist = withContext(Dispatchers.IO) {
                    val service = requireNotNull(controller.running(session.source.id)?.entry?.collections)
                    val (detail, tracks) = service.loadMainSourceFavorites(policy)
                    detail.toMusicPlaylist(tracks.map { it.toMusicTrack() })
                }
                if (requestedKey == configurationKey) {
                    withContext(Dispatchers.IO) { snapshots.saveFavorites(session, playlist) }
                    if (requestedKey != configurationKey) return@launch
                    favoriteSnapshot.record(playlist)
                    _state.update { state ->
                        val refreshed = requireNotNull(favoriteSnapshot.present(favoriteChanges))
                        state.copy(
                            favoritePlaylist = refreshed,
                            loadingFavorites = false,
                            artworkVersions = refreshedArtworkVersions(
                                state.artworkVersions,
                                listOfNotNull(state.favoritePlaylist),
                                listOf(refreshed),
                                forceArtworkIds,
                            ),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (requestedKey == configurationKey) {
                    _state.update { it.copy(loadingFavorites = false, favoritesMessage = error.asUserMessage()) }
                }
            }
        }
    }

    private fun loadCreated(
        session: PlatformSession,
        requestedKey: String,
        forceArtworkIds: Set<String> = emptySet(),
        policy: SourceFetchPolicy = SourceFetchPolicy.CACHE_FIRST,
    ) {
        val account = session.account ?: return
        createdJob?.cancel()
        createdJob = viewModelScope.launch {
            _state.update { it.copy(loadingCreated = true) }
            try {
                val playlists = withContext(Dispatchers.IO) {
                    loadLibrary(session.source, SourceLibrarySection.CREATED_COLLECTIONS, policy)
                }
                if (requestedKey == configurationKey) {
                    withContext(Dispatchers.IO) { snapshots.saveCreated(session, playlists) }
                    if (requestedKey != configurationKey) return@launch
                    _state.update { state -> state.copy(
                        createdPlaylists = playlists,
                        loadingCreated = false,
                        createdMessage = null,
                        settledSections = state.settledSections + SourceLibrarySection.CREATED_COLLECTIONS,
                        artworkVersions = refreshedArtworkVersions(
                            state.artworkVersions,
                            state.createdPlaylists,
                            playlists,
                            forceArtworkIds,
                        ),
                    ) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (requestedKey == configurationKey) {
                    _state.update { it.copy(loadingCreated = false, createdMessage = error.asUserMessage(),
                        settledSections = it.settledSections + SourceLibrarySection.CREATED_COLLECTIONS) }
                }
            }
        }
    }

    private fun loadCollected(
        session: PlatformSession,
        requestedKey: String,
        forceArtworkIds: Set<String> = emptySet(),
        policy: SourceFetchPolicy = SourceFetchPolicy.CACHE_FIRST,
    ) {
        val account = session.account ?: return
        collectedJob?.cancel()
        collectedJob = viewModelScope.launch {
            _state.update { it.copy(loadingCollected = true) }
            try {
                val playlists = withContext(Dispatchers.IO) {
                    loadLibrary(session.source, SourceLibrarySection.SAVED_COLLECTIONS, policy)
                }
                if (requestedKey == configurationKey) {
                    withContext(Dispatchers.IO) { snapshots.saveCollected(session, playlists) }
                    if (requestedKey != configurationKey) return@launch
                    _state.update { state -> state.copy(
                        collectedPlaylists = playlists,
                        loadingCollected = false,
                        collectedMessage = null,
                        settledSections = state.settledSections + SourceLibrarySection.SAVED_COLLECTIONS,
                        artworkVersions = refreshedArtworkVersions(
                            state.artworkVersions,
                            state.collectedPlaylists,
                            playlists,
                            forceArtworkIds,
                        ),
                    ) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (requestedKey == configurationKey) {
                    _state.update { it.copy(loadingCollected = false, collectedMessage = error.asUserMessage(),
                        settledSections = it.settledSections + SourceLibrarySection.SAVED_COLLECTIONS) }
                }
            }
        }
    }

    // 收藏的专辑按账号单独读取，与收藏的歌单互不影响；音源未声明时目录为空。
    private fun loadAlbums(
        session: PlatformSession,
        requestedKey: String,
        forceArtworkIds: Set<String> = emptySet(),
        policy: SourceFetchPolicy = SourceFetchPolicy.CACHE_FIRST,
    ) {
        if (session.account == null) return
        albumsJob?.cancel()
        albumsJob = viewModelScope.launch {
            _state.update { it.copy(loadingAlbums = true) }
            try {
                val albums = withContext(Dispatchers.IO) {
                    // 收藏专辑分区的条目一律按专辑处理，与搜索结果的专辑标记保持一致，音源包无需自行标记。
                    loadLibrary(session.source, SourceLibrarySection.SAVED_ALBUMS, policy)
                        .map { it.copy(providerData = it.providerData + ("templateEntityKind" to "album")) }
                }
                if (requestedKey == configurationKey) {
                    withContext(Dispatchers.IO) { snapshots.saveAlbums(session, albums) }
                    if (requestedKey != configurationKey) return@launch
                    _state.update { state -> state.copy(
                        collectedAlbums = albums,
                        loadingAlbums = false,
                        albumsMessage = null,
                        settledSections = state.settledSections + SourceLibrarySection.SAVED_ALBUMS,
                        artworkVersions = refreshedArtworkVersions(
                            state.artworkVersions,
                            state.collectedAlbums,
                            albums,
                            forceArtworkIds,
                        ),
                    ) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (requestedKey == configurationKey) {
                    _state.update { it.copy(loadingAlbums = false, albumsMessage = error.asUserMessage(),
                        settledSections = it.settledSections + SourceLibrarySection.SAVED_ALBUMS) }
                }
            }
        }
    }

    override fun onCleared() {
        // 即使音源错误吞掉取消，旧请求也不能再写入已销毁的资料库。
        configurationKey = ""
        super.onCleared()
    }
}

internal fun libraryReturnFetchPolicy(contentChanged: Boolean): SourceFetchPolicy =
    if (contentChanged) SourceFetchPolicy.REFRESH else SourceFetchPolicy.CACHE_FIRST

internal fun forcedArtworkRefreshIds(playlistId: String, contentChanged: Boolean): Set<String> =
    if (contentChanged) setOf(playlistId) else emptySet()

internal fun refreshedArtworkVersions(
    current: Map<String, Long>,
    previous: List<MusicPlaylist>,
    refreshed: List<MusicPlaylist>,
    forceRefreshIds: Set<String> = emptySet(),
): Map<String, Long> {
    val previousById = previous.associateBy(MusicPlaylist::id)
    val result = current.toMutableMap()
    refreshed.forEach { playlist ->
        val previousPlaylist = previousById[playlist.id]
        // 首次出现时应直接复用磁盘缓存；只有已展示内容变化后才强制刷新远端封面。
        if (playlist.id in forceRefreshIds ||
            previousPlaylist != null && !previousPlaylist.hasSameLibraryCardPresentation(playlist)
        ) {
            result[playlist.id] = (result[playlist.id] ?: 0L) + 1L
        }
    }
    return result
}

internal fun MusicPlaylist.withFavoriteChanges(changes: Map<String, Pair<MusicTrack, Boolean>>): MusicPlaylist {
    val kept = tracks
        .filterNot { changes[it.id]?.second == false }
        // 已存在的远端收藏也要采用本地刚补全的封面，不能只在新增行时使用变更对象。
        .map { track -> changes[track.id]?.takeIf { it.second }?.first ?: track }
    val additions = changes.values.filter { (track, liked) ->
        liked && track.source == source && kept.none { it.id == track.id }
    }.map { it.first }
    val updated = (if (isPlatformFavorites) additions.asReversed() else additions) + kept
    return copy(tracks = updated, count = (count + updated.size - tracks.size).coerceAtLeast(0),
        artworkUrl = if (isPlatformFavorites) updated.firstOrNull()?.artworkUrl else artworkUrl)
}
