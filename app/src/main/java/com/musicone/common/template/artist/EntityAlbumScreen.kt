package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

/** 专辑详情沿用歌单内容、搜索、定位和排序，默认保持专辑原曲序。 */
@Composable
internal fun EntityAlbumScreen(initial: MusicPlaylist, state: MusicOneUiState, bottomInset: Dp,
    created: List<MusicPlaylist>, onBack: () -> Unit, onPlay: (List<MusicTrack>, MusicTrack?) -> Unit,
    onChanged: (MusicPlaylist) -> Unit, onShuffle: (MusicPlaylist) -> Unit) {
    val context = LocalContext.current
    // 专辑页入口可能来自歌手页或实体桥接，统一补齐专辑标记，避免收藏状态误落入歌单列表。
    val initialAlbum = remember(initial) {
        if (initial.isSourceAlbum) initial
        else initial.copy(providerData = initial.providerData + ("templateEntityKind" to "album"))
    }
    var album by remember(initialAlbum.id) { mutableStateOf(initialAlbum) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(initialAlbum.id, attempt) {
        loading = true; error = null
        try {
            val loaded = withContext(Dispatchers.IO) {
                PlatformCatalogRepository(context).playlistDetail(initialAlbum)
            }
            album = if (loaded.isSourceAlbum) loaded
            else loaded.copy(providerData = loaded.providerData + ("templateEntityKind" to "album"))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.asUserMessage() }
        finally { loading = false }
    }
    val sort = rememberPlaylistSortSelection(initialAlbum, initialAlbum.sourceAccountId, created)
    val displayed = remember(album, sort.value) { album.copy(tracks = sortedPlaylistTracks(album.tracks, sort.value)) }
    val toolbar = rememberPlaylistToolbarOverlayState()
    val localTools = rememberPlaylistFloatingToolsOverlayState()
    val tools = LocalEntityFrame.current?.floatingTools ?: localTools
    val backdrop = rememberGraphicsLayer()
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val favorites = LocalMusicFavorites.current
    // 专辑页收藏按钮与歌单页共用：音源需同时支持收藏歌单，并声明收藏专辑分区。
    val collectionControls = LocalAlbumCollectionControls.current
    val sourceEntry = com.musicone.sourceintegration.SourcePackageController.get(context).running(initialAlbum.source.id)?.entry
    val accountId = album.sourceAccountId ?: sourceEntry?.authentication?.currentAccount()?.account?.id
    val collectable = collectionControls != null && albumCollectionOpen(sourceEntry?.collections) &&
        sourceEntry?.favorites?.supportsCollections == true && album.canCollectWith(sourceEntry.favorites, accountId)
    val saved = collectionControls?.let { isCollectionSaved(it.library, album, sourceEntry?.favorites, accountId) } == true
    val updating = collectionControls?.library?.updatingCollections?.contains(album.id) == true
    val motion = LocalPlaylistMotion.current
    val activation = motion?.let { rememberPlaylistContentActivation(initialAlbum.id, it, EntityContentEarlyProgress) }
    val tracksEntrance = rememberEntityDataEntrance(album.tracks.isNotEmpty())
    MainSourcePlaylistSongMenuHost(album, created, bottomInset, {}, onChanged, favorites.toggle) {
        val frame = LocalEntityFrame.current
        val menu = LocalMainSourcePlaylistSongMenu.current
        SideEffect { frame?.backAction = {
            when {
                menu?.expanded == true -> menu.back()
                tools.search?.expanded == true -> tools.search?.close()
                else -> toolbar.back()
            }
        } }
        Box(Modifier.fillMaxSize().onGloballyPositioned { bounds = it.boundsInRoot() }) {
            Box(Modifier.fillMaxSize().playerQualityBackdropSnapshot(backdrop, LocalMainSourcePlaylistSongMenu.current?.expanded == true)) {
                CompositionLocalProvider(LocalPlaylistContentEntrance provides { activation?.entrance?.value ?: 1f }) {
                RecommendationScreen(displayed, state, bottomInset, loading, error, saved, updating,
                    collectionControls?.library?.collectionMessage, collectable,
                    sort.value, sort.select, onBack, { collectionControls?.toggle(album) }, { onPlay(displayed.tracks, null) },
                    { onShuffle(album) }, { onPlay(displayed.tracks, it) }, favorites.toggle, toolbar, tools,
                    contentMounted = activation?.mounted != false, dataEntrance = { tracksEntrance.value })
                }
            }
            PlaylistToolbar(
                layer = backdrop,
                bounds = bounds,
                onBack = toolbar::back,
                showCollection = toolbar.showCollection,
                saved = toolbar.saved,
                updating = toolbar.updating,
                onToggleSaved = toolbar::toggleSaved,
                modifier = Modifier.playerStableStatusBarsPadding().align(Alignment.TopCenter),
            )
            if (error != null) TextButton(onClick = { attempt++ }, Modifier.align(Alignment.Center)) { Text("重新加载专辑") }
        }
    }
}
