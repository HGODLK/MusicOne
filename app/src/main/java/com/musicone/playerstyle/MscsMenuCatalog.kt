package com.musicone.playerstyle

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.musicone.*
import com.musicone.sourceintegration.collectPlaybackState
import kotlinx.coroutines.*

internal data class MscsMenuRow(val label: String, val detail: String = "", val action: String = "",
    val cover: String? = null, val key: String? = null, val track: MusicTrack? = null)
internal data class MscsMenuRows(val title: String, val rows: List<MscsMenuRow>, val tracks: List<MusicTrack> = emptyList(),
    val source: String = "", val message: String = "暂无内容")

private fun MusicPlaylist.menuKey() = "${source.id}:${sourceAccountId.orEmpty()}:$id"
private fun MusicTrack.albumKey() = "${source.id}:${sourceAccountId.orEmpty()}:" +
    albumId.ifBlank { album + "/" + artists }

internal class MscsMenuCatalog(private val queue: List<MusicTrack>, local: LibrarySnapshot,
    library: MainSourceLibraryUiState?, favoriteIds: Set<String>) {
    private val favorites = library?.favoritePlaylist
    private val saved = library?.collectedAlbums.orEmpty()
    private val playlists = (library?.createdPlaylists.orEmpty() + library?.collectedPlaylists.orEmpty() +
        local.playlists).distinctBy { it.menuKey() }
    private val localSongs by lazy { local.tracks.filter { it.source == MusicSource.LOCAL } }
    val songs by lazy {
        (queue.asSequence() + local.tracks.asSequence() + favorites?.tracks.orEmpty().asSequence() +
            (playlists + saved).asSequence().flatMap { it.tracks.asSequence() })
            .distinctBy { Triple(it.source, it.sourceAccountId, it.id) }.toList()
    }
    private val liked by lazy { (favorites?.tracks.orEmpty() + songs.filter { it.id in favoriteIds }).distinctBy { it.id } }
    private val albums by lazy { songs.groupBy { it.albumKey() } }
    private val artists by lazy {
        val groups = linkedMapOf<String, MutableList<MusicTrack>>()
        for (track in songs) {
            val names = track.artistRefs.map { it.name }.ifEmpty { listOf(track.artists.ifBlank { "未知歌手" }) }
            names.distinct().forEach { name -> groups.getOrPut(name) { mutableListOf() }.add(track) }
        }
        groups
    }

    fun collection(source: String, key: String?): MusicPlaylist? = when (source) {
        "playlists" -> playlists.firstOrNull { it.menuKey() == key }
        "savedAlbums" -> saved.firstOrNull { it.menuKey() == key }
        "favorites" -> favorites
        else -> null
    }

    fun rows(page: MscsMenuPage, key: String?, loaded: MusicPlaylist? = null): MscsMenuRows {
        val source = page.source
        val title = page.title
        page.staticRows?.let { return it }
        if (key == null) when (source) {
            "artists", "albums" -> {
                val groups = if (source == "artists") artists else albums
                return MscsMenuRows(title, groups.map { (id, tracks) ->
                    val first = tracks.first()
                    MscsMenuRow(if (source == "artists") id else first.album.ifBlank { "未知专辑" },
                        "${tracks.size} 首歌曲", cover = first.artworkUrl, key = id)
                }.sortedBy { it.label })
            }
            "playlists", "savedAlbums" -> return MscsMenuRows(title,
                (if (source == "playlists") playlists else saved).map {
                    MscsMenuRow(it.title, "${it.count} 首歌曲", cover = it.artworkUrl, key = it.menuKey())
                })
        }
        val playlist = loaded ?: collection(source, key)
        val tracks = when (source) {
            "queue" -> queue
            "songs" -> songs
            "local" -> localSongs
            "favorites" -> loaded?.tracks ?: liked
            "artists" -> artists[key].orEmpty()
            "albums" -> albums[key].orEmpty()
            else -> playlist?.tracks.orEmpty()
        }
        val header = when (source) {
            "artists" -> key
            "albums" -> tracks.firstOrNull()?.album
            else -> playlist?.title
        }
        val rows = object : AbstractList<MscsMenuRow>() {
            override val size = tracks.size
            override fun get(index: Int) = tracks[index].let {
                MscsMenuRow(it.title, it.artists, cover = it.artworkUrl, track = it)
            }
        }
        return MscsMenuRows(header?.takeIf { it.isNotBlank() } ?: title, rows, tracks, source)
    }
}

/** 只在进入菜单后整理已授权资料，点击尚未加载的歌单才按宿主原有路径取详情。 */
@Composable
internal fun rememberMscsMenuCatalog(env: MscsEnvironment): MscsMenuCatalog {
    val queue by env.playback.collectPlaybackState { it.queue }
    val local = LocalMusicLibraryUiOrNull.current?.snapshot ?: LibrarySnapshot()
    val library = LocalAlbumCollectionControls.current?.library
    val favorites = LocalMusicFavorites.current.state.ids
    return remember(queue, local, library, favorites) { MscsMenuCatalog(queue, local, library, favorites) }
}

@Composable
internal fun rememberMscsRows(page: MscsMenuPage, frame: MscsMenuFrame, catalog: MscsMenuCatalog,
    interactive: Boolean, retry: Int): MscsMenuRows {
    page.staticRows?.let { return it }
    val context = LocalContext.current.applicationContext
    val playlist = catalog.collection(page.source, frame.key)
    val fetch = playlist != null && playlist.source != MusicSource.LOCAL &&
        (playlist.tracks.isEmpty() || playlist.tracks.size < playlist.count)
    return key(frame, catalog, retry) {
        val rows by produceState(MscsMenuRows(page.title, emptyList(), message = "正在读取…"), interactive) {
            if (!interactive) return@produceState
            try {
                val loaded = if (fetch) withContext(Dispatchers.IO) {
                    PlatformCatalogRepository(context).playlistDetail(requireNotNull(playlist))
                } else null
                value = withContext(Dispatchers.Default) { catalog.rows(page, frame.key, loaded) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                value = MscsMenuRows(page.title, emptyList(), message = "读取失败，按中心键重试")
            }
        }
        rows
    }
}
