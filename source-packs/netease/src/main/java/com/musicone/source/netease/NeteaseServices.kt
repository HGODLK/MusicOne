package com.musicone.source.netease

import android.content.Context
import com.musicone.source.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 网易云公开服务：业务页面全部由宿主公共模板渲染，这里只提供数据和规则。 */
internal class NeteaseServices(private val context: Context, private val session: NeteaseSession,
    radioPreferences: NeteaseRadioPreferences) :
    SourceCatalog, SourceDiscovery, SourceDailyRecommendations, SourceHomeSectionPresentation, SourceSearch,
    SourceCollections, SourceFavorites, SourceCollectionFavoritePolicy, SourceCollectionEditing,
    SourceCollectionMembership, SourceRadio, SourceLyricProvider, SourceTrackTheme, SourceMediaPlayback,
    SourcePlaybackSessionProvider, SourcePlayback, SourcePlaybackBehavior, SourceLyricBehavior,
    SourceCollectionReturnBehavior, SourceHomeContinuation, SourcePlayerPresentation {

    override val refreshLibraryAfterAnyReturn = true
    override val preserveVerbatimFallback = true
    override val waitForSingleSwitchSettlement = true
    override val missingArtworkHoldMs = 12_000L

    private val recent = NeteaseRecentStore(context)
    private val recentPlaylists = NeteaseRecentPlaylistStore(context)
    private val homes = NeteaseHomeSections(session)
    private val searchRepository = NeteaseSearchRepository(session)
    private val library = NeteaseLibraryRepository(session)
    private val entityRepository = NeteaseEntityRepository(session)
    private val editor = NeteasePlaylistEditor(context, session)
    private val radioRepository = NeteaseRadioRepository(session, radioPreferences)
    private val playbackResolver = NeteasePlaybackResolver(session, context)
    override val playbackSessions: SourcePlaybackSessionObserver = NeteaseListenReporter(session, recent, recentPlaylists)

    private suspend fun <T> io(work: suspend () -> T): T = try {
        val value = work()
        currentCoroutineContext().ensureActive()
        session.check()
        value
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: NeteaseApiException) {
        val code = if (error.apiCode == 301 || error.apiCode == 302) "AUTH_REQUIRED" else "SOURCE_REQUEST_FAILED"
        throw SourceOperationException(code, error.message ?: "网易云请求失败", retryable = error.apiCode == null)
    } catch (error: NeteaseSecurityVerificationRequired) {
        throw SourceOperationException("AUTH_REQUIRED", error.message ?: "请完成官方验证")
    } catch (error: NeteaseProtocolException) {
        throw SourceOperationException("PLAYBACK_RETRY_REQUIRED", error.message ?: "歌曲暂无可用播放地址", retryable = true)
    }

    // ===== 首页 / 每日推荐 / 相似 / 最近播放 =====
    override suspend fun home(request: SourceCursorRequest): SourcePage<SourceHomeSection> = io { homes.home(request) }
    override fun homePresentation(section: SourceHomeSection): SourceHomePresentation = homes.presentation(section)
    override fun hasBufferedHomeItems(cursor: String): Boolean = homes.hasBufferedItems(cursor)
    override suspend fun dailyRecommendations(policy: SourceFetchPolicy): List<SourceTrackDetails> =
        io { homes.dailyRecommendations(policy) }

    override val supportsSimilar = true
    override suspend fun similar(track: SourceTrackDetails, request: SourceCursorRequest): SourcePage<SourceTrackDetails> = io {
        withContext(Dispatchers.IO) {
            val account = session.account
            val limit = request.limit.coerceIn(1, 100)
            // 网易云 simiSong 的 offset 实际不生效，固定返回少量歌曲，不能继续翻页重复同一批。
            val songs = session.api.similarSongs(track.track.identity.remoteId, session.credential(), 0, limit)
                .parseSimilarSongs(account?.hasVipAccess == true)
            SourcePage(songs.take(limit).map { it.toDetails(account?.userId) }, null)
        }
    }

    override suspend fun similarSection(track: SourceTrackDetails, request: SourceCursorRequest): SourceHomeSection = io {
        withContext(Dispatchers.IO) {
            val account = session.account
            val response = session.api.similarSongs(track.track.identity.remoteId, session.credential(), 0, request.limit.coerceIn(1, 100))
            val songs = response.parseSimilarSongs(account?.hasVipAccess == true)
            SourceHomeSection(
                id = "similar:${track.stableId}",
                title = response.similarRecommendationTitle(neteaseSimilarFallbackTitle(track.track.title)),
                tracks = songs.map { it.toDetails(account?.userId) },
            )
        }
    }

    override val supportsRecent = true
    override suspend fun recent(request: SourceCursorRequest): SourcePage<SourceTrackDetails> = io {
        withContext(Dispatchers.IO) {
            val account = session.account
            val values = loadedRecent()
            val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val selected = values.drop(offset).take(request.limit.coerceIn(1, 100))
            SourcePage(selected.map { it.toDetails(account?.userId) }, (offset + selected.size).takeIf { it < values.size }?.toString())
        }
    }

    // 宿主把 tracks 生成「已播歌曲」入口，collections 拼成歌单卡片；albums 留空，不由歌曲合成假专辑。
    override suspend fun recentSnapshot(): SourceRecentSnapshot = io {
        withContext(Dispatchers.IO) {
            val account = session.account
            val values = loadedRecent()
            val playlists = loadedRecentPlaylists()
            SourceRecentSnapshot(
                tracks = values.map { it.toDetails(account?.userId) },
                totalTracks = values.size,
                collections = playlists.map { it.toCollection(account?.userId) },
            )
        }
    }

    /** 官方最近播放的歌单加上本机播放过的歌单；官方读取失败时只用本机记录。 */
    private fun loadedRecentPlaylists(): List<NeteasePlaylist> {
        val owner = session.account?.userId?.takeIf(String::isNotBlank) ?: return emptyList()
        val cookie = session.credential()
        val remote = if (cookie.isBlank()) emptyList()
            else runCatchingCancellable { session.api.recentPlaylists(cookie, owner) }.getOrNull().orEmpty()
        return mergeRecentPlaylists(remote, recentPlaylists.load(owner))
    }

    /** 合并网易云服务端「最近播放」歌曲与本机播放记录；只返回歌曲，不读也不合成歌单、专辑记录。 */
    private suspend fun loadedRecent(): List<NeteaseTrack> = withContext(Dispatchers.IO) {
        val account = session.account
        val owner = account?.userId
        val cookie = session.credential()
        val vip = account?.hasVipAccess == true
        val remote = if (!owner.isNullOrBlank() && cookie.isNotBlank()) {
            runCatchingCancellable { session.api.recentTracks(cookie, 100, vip) }.getOrNull().orEmpty()
        } else emptyList()
        val local = recent.load().filter {
            owner == null || it.sourceAccountId.isNullOrBlank() || it.sourceAccountId == owner
        }
        (remote + local).distinctBy { it.remoteId() }.take(200)
    }

    override suspend fun reportPlayed(track: SourceTrackDetails, playedMs: Long) {
        if (playedMs <= 0) return
        if (track.track.identity.sourceId != NETEASE_SOURCE_ID) return
        withContext(Dispatchers.IO) { runCatching { recent.record(track.toNetease()) } }
    }

    // ===== 搜索 =====
    override val kinds = setOf(SourceSearchKind.TRACK, SourceSearchKind.COLLECTION, SourceSearchKind.ARTIST, SourceSearchKind.ALBUM)
    override val supportsSuggestions = true
    override suspend fun search(query: String, kind: SourceSearchKind, request: SourceCursorRequest): SourceSearchResult =
        io { searchRepository.search(query, kind, request) }
    override suspend fun suggestions(query: String): List<String> = io { searchRepository.suggestions(query) }

    // ===== 实体 =====
    val entityService: SourceEntities = object : SourceEntities, SourceEntityArtwork {
        override val kinds = setOf("artist", "album")
        override fun supportsTrackSearch(reference: SourceEntityRef) = reference.kind == "artist"
        override fun trackSortOptions(reference: SourceEntityRef) = if (reference.kind == "artist")
            listOf(SourceCollectionSortOption("popular", "热门歌曲"), SourceCollectionSortOption("latest", "最新歌曲"))
        else emptyList()

        // 宿主用 searchTracks 应用歌手排序（查询为空），非空查询走歌手内搜索
        override suspend fun searchTracks(reference: SourceEntityRef, query: String, sortId: String?, request: SourceCursorRequest): SourcePage<SourceTrackDetails> {
            require(reference.kind == "artist") { "网易云暂不支持专辑内搜索" }
            return io {
                if (query.isBlank()) entityRepository.artistSongs(reference.id, if (sortId == "latest") "latest" else "popular", request)
                else entityRepository.searchArtistSongs(reference, query, request)
            }
        }

        override suspend fun entity(reference: SourceEntityRef): SourceEntity = io { entityRepository.entity(reference) }
        override suspend fun tracks(reference: SourceEntityRef, request: SourceCursorRequest): SourcePage<SourceTrackDetails> =
            io { entityRepository.tracks(reference, request) }
        override suspend fun collections(reference: SourceEntityRef, request: SourceCursorRequest): SourcePage<SourceCollection> =
            io { entityRepository.collections(reference, request) }
        override suspend fun artwork(reference: SourceEntityRef): SourceArtwork = io { entityRepository.artwork(reference) }
    }

    // ===== 资料库 / 歌单 =====
    override val librarySections = setOf(SourceLibrarySection.FAVORITE_TRACKS, SourceLibrarySection.CREATED_COLLECTIONS,
        SourceLibrarySection.SAVED_COLLECTIONS, SourceLibrarySection.SAVED_ALBUMS)

    override fun sortOptions(collection: SourceCollection) = session.collectionSort.options(collection, session.account?.userId)
    override fun selectedSort(collection: SourceCollection) = session.collectionSort.selected(collection, session.account?.userId)
    override fun selectSort(collection: SourceCollection, optionId: String) =
        session.collectionSort.select(collection, session.account?.userId, optionId)

    override suspend fun library(section: SourceLibrarySection, request: SourceCursorRequest): SourcePage<SourceCollection> =
        io { library.library(section, request) }
    override suspend fun detail(collection: SourceCollection): SourceCollection = io { library.detail(collection) }
    override suspend fun tracks(collection: SourceCollection, request: SourceCursorRequest): SourcePage<SourceTrackDetails> =
        io {
            val page = library.tracks(collection, request)
            page.copy(items = page.items.map { it.withPlaylistOrigin(collection) })
        }

    // ===== 收藏 =====
    override val supportsCollections = true
    override suspend fun favoriteTrackIds(): Set<String> = io {
        withContext(Dispatchers.IO) {
            val account = session.account
            session.api.likedTrackIds(session.credential(), account?.userId.orEmpty())
        }
    }

    override suspend fun isTrackFavorite(track: SourceTrackDetails): Boolean = track.stableId in favoriteTrackIds()
    override suspend fun setTrackFavorite(track: SourceTrackDetails, favorite: Boolean) = io {
        withContext(Dispatchers.IO) {
            session.api.setTrackLiked(session.credential(), session.account?.userId.orEmpty(),
                track.track.identity.remoteId, favorite)
        }
    }

    override fun favoriteIdentityKeys(collection: SourceCollection): Set<String> = buildSet {
        add(collection.stableId)
        neteaseAlbumId(collection)?.let { add("netease-" + NETEASE_ALBUM_ID_PREFIX + it) }
    }

    override suspend fun setCollectionFavorite(collection: SourceCollection, favorite: Boolean) = io {
        withContext(Dispatchers.IO) {
            val cookie = session.credential()
            val albumId = neteaseAlbumId(collection)
            if (albumId != null) session.api.setAlbumSubscribed(cookie, albumId, favorite)
            else {
                val playlistId = collection.identity.remoteId
                require(playlistId.isNotBlank() && playlistId.all(Char::isDigit)) { "只能收藏网易云歌单" }
                session.api.setPlaylistSubscribed(cookie, playlistId, favorite)
            }
        }
    }

    // ===== 歌单编辑与归属 =====
    override val supportedOperations = setOf(SourceCollectionOperation.CREATE, SourceCollectionOperation.EDIT,
        SourceCollectionOperation.DELETE, SourceCollectionOperation.CHANGE_TRACKS)
    override suspend fun writableCollections(): List<SourceCollection> = io { editor.writableCollections() }
    override suspend fun create(edit: SourceCollectionEdit): SourceCollection = io { editor.create(edit) }
    override suspend fun edit(collection: SourceCollection, edit: SourceCollectionEdit): SourceCollection = io { editor.edit(collection, edit) }
    override suspend fun delete(collection: SourceCollection) = io { editor.delete(collection) }
    override suspend fun changeTracks(collection: SourceCollection, tracks: List<SourceTrackDetails>, add: Boolean) =
        io { editor.changeTracks(collection, tracks, add) }
    override suspend fun reorder(collection: SourceCollection, orderedTrackIds: List<String>) {
        throw UnsupportedOperationException("网易云当前接入不提供远端自由重排")
    }
    override suspend fun cachedWritableCollections(): List<SourceCollection>? = editor.cachedWritableCollections()
    override suspend fun containedTracks(collection: SourceCollection, tracks: List<SourceTrackDetails>, policy: SourceFetchPolicy): Set<String>? =
        editor.containedTracks(collection, tracks, policy)

    // ===== 电台 =====
    override suspend fun next(previous: SourcePayload?): SourceRadioBatch = io { radioRepository.next(previous) }
    override suspend fun feedback(track: SourceTrackDetails, action: String) = io {
        when (action) {
            "like" -> setTrackFavorite(track, true)
            "unlike" -> setTrackFavorite(track, false)
            "skip" -> radioRepository.trash(track)
            else -> throw UnsupportedOperationException("网易云电台不支持此反馈")
        }
    }

    // ===== 歌词 / 主题 =====
    override val parserVersion = CURRENT_NETEASE_LYRIC_PARSER_VERSION
    override val refreshPlainLyricsForVerbatim = true
    override suspend fun lyrics(track: SourceTrackDetails): SourceLyrics = io {
        withContext(Dispatchers.IO) { session.api.lyrics(track.track.identity.remoteId, session.credential()) }.toSourceLyrics()
    }
    override fun timing(track: SourceTrackDetails) = SourceLyricTiming(NETEASE_LINE_LEAD_MS, NETEASE_WORD_LEAD_MS)
    override suspend fun colorArgb(track: SourceTrackDetails): Long = NETEASE_PAGE_COLOR

    // ===== 音质与播放 =====
    override val defaultQualityId = NETEASE_DEFAULT_QUALITY_ID
    override fun normalizePreferredQuality(savedQualityId: String?, mainQualityId: String?): String =
        neteaseNormalizePreferredQuality(savedQualityId, mainQualityId)
    override fun fallbackQualityIds(preferredId: String): List<String> = neteaseFallbackQualityIds(preferredId)

    override suspend fun qualities(track: SourceTrackDetails): List<SourceAudioQuality> = qualities(track) {}
    override suspend fun qualities(track: SourceTrackDetails, onProgress: (List<SourceAudioQuality>) -> Unit): List<SourceAudioQuality> =
        io { playbackResolver.qualities(track, onProgress) }
    override suspend fun enrich(track: SourceTrackDetails): SourceTrackDetails = io { playbackResolver.enrich(track) }
    override suspend fun resolve(request: SourcePlaybackRequest): SourcePlaybackResource = io { playbackResolver.resolve(request) }
    override suspend fun recover(request: SourcePlaybackRequest, previous: SourcePlaybackResource): SourcePlaybackResource = resolve(request)
    override suspend fun availability(tracks: List<SourceTrackDetails>): List<TrackAccessInfo> = io { playbackResolver.availability(tracks) }
    override suspend fun resolve(track: SourceTrack, quality: String?): PlaybackAddress = io { playbackResolver.resolveAddress(track, quality) }

    override suspend fun tracks(page: SourceRoute, cursor: String?): SourcePage<SourceTrack> {
        val request = SourceCursorRequest(cursor)
        val values = when (page.page) {
            "search" -> search(page.arguments["query"].orEmpty(), SourceSearchKind.TRACK, request).let { SourcePage(it.tracks, it.nextCursor) }
            "recent" -> recent(request)
            "daily" -> {
                val all = homes.dailyRecommendations(SourceFetchPolicy.CACHE_FIRST)
                val offset = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val selected = all.drop(offset).take(request.limit.coerceIn(1, 100))
                SourcePage(selected, (offset + selected.size).takeIf { it < all.size }?.toString())
            }
            else -> throw UnsupportedOperationException("请使用网易云首页或歌单能力")
        }
        return SourcePage(values.items.map { it.track }, values.nextCursor)
    }

    fun close() = homes.clear()
}