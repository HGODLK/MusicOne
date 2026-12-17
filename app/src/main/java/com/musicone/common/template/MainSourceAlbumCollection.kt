package com.musicone

import androidx.compose.runtime.compositionLocalOf
import com.musicone.source.sdk.SourceCollections
import com.musicone.source.sdk.SourceFavorites
import com.musicone.source.sdk.SourceLibrarySection

/** 专辑页收藏按钮需要的资料库状态与切换入口；应用根和公共音源页各自提供，与歌单页共用同一个资料库。 */
internal data class AlbumCollectionControls(
    val library: MainSourceLibraryUiState,
    val toggle: (MusicPlaylist) -> Unit,
)

internal val LocalAlbumCollectionControls = compositionLocalOf<AlbumCollectionControls?> { null }

/** 专辑与歌单共用收藏按钮；专辑只有音源声明“收藏的专辑”分区时才开放收藏。 */
internal fun albumCollectionOpen(collections: SourceCollections?): Boolean =
    SourceLibrarySection.SAVED_ALBUMS in collections?.librarySections.orEmpty()

/** 收藏判断只用于展示按钮状态；专辑与歌单各有一份收藏列表。 */
internal fun collectedCollectionsFor(library: MainSourceLibraryUiState, playlist: MusicPlaylist): List<MusicPlaylist> =
    if (playlist.isSourceAlbum) library.collectedAlbums else library.collectedPlaylists

internal fun isCollectionSaved(
    library: MainSourceLibraryUiState,
    playlist: MusicPlaylist,
    favorites: SourceFavorites?,
    accountId: String?,
): Boolean = collectedCollectionsFor(library, playlist).any { sameSourceCollection(it, playlist, favorites, accountId) }
