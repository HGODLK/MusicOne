package com.musicone

import android.content.Context

/** 按账号及分区保存成功加载的目录，单个分区刷新失败不覆盖其他快照。 */
internal class MainSourceLibrarySnapshotStore(
    private val readList: (String) -> List<MusicPlaylist>,
    private val saveList: (String, List<MusicPlaylist>) -> Unit,
) {
    constructor(context: Context) : this(CachedPlaylistStore(context))
    private constructor(store: CachedPlaylistStore) : this(store::read, store::save)

    private fun key(session: PlatformSession, section: String) = "library:${session.cacheNamespace()}:$section"

    fun read(session: PlatformSession): MainSourceLibraryUiState = MainSourceLibraryUiState(
        signedIn = true,
        favoritePlaylist = readList(key(session, "favorites")).firstOrNull()?.copy(isPlatformFavorites = true),
        createdPlaylists = readList(key(session, "created")),
        collectedPlaylists = readList(key(session, "collected")),
        collectedAlbums = readList(key(session, "albums")),
    )

    fun saveFavorites(session: PlatformSession, playlist: MusicPlaylist) =
        saveList(key(session, "favorites"), listOf(playlist))

    fun saveCreated(session: PlatformSession, playlists: List<MusicPlaylist>) =
        saveList(key(session, "created"), playlists)

    fun saveCollected(session: PlatformSession, playlists: List<MusicPlaylist>) =
        saveList(key(session, "collected"), playlists)

    fun saveAlbums(session: PlatformSession, albums: List<MusicPlaylist>) =
        saveList(key(session, "albums"), albums)
}
