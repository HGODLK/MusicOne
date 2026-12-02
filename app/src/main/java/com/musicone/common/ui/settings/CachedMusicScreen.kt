package com.musicone

import com.musicone.sourceintegration.SourcePackageController
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 页面结构始终保留，异步刷新只更新稳定键对应的内容，不重播行入场或替换为加载页。 */
@Composable
internal fun CachedMusicScreen(source: MusicSource, supplied: List<MusicPlaylist>, selectedId: String?,
    onBack: () -> Unit, onOpen: (String) -> Unit, onPlay: (MusicTrack) -> Unit, bottomInset: Dp,
    currentTrackId: String? = null, playing: Boolean = false) {
    val context = LocalContext.current
    val manager = remember { MusicCacheManager.get(context) }
    val controller = remember { SourcePackageController.get(context) }
    val installed by controller.installed.collectAsState()
    val startup by controller.startup.collectAsState()
    val state by manager.state.collectAsState()
    val playback = LocalLibraryPlaybackActions.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var sourceFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<MusicPlaylist?>(null) }
    var clearing by remember { mutableStateOf<CacheClearMode?>(null) }
    val selection = remember(selectedId) { PlaylistMultiSelection { it.cacheIdentity() } }
    val grid = rememberLazyGridState()
    val search = rememberPlaylistSearchState("cache-playlists")
    if (selectedId == null && search.expanded) BackHandler { search.close() }
    LaunchedEffect(source, supplied, installed, startup) { manager.configure(source, supplied) }
    val selected = remember(state.playlists, selectedId) { state.playlists.firstOrNull { cachePlaylistKey(it) == selectedId } }
    LaunchedEffect(selected?.tracks) { selection.update(selected?.tracks.orEmpty().distinctBy { it.cacheIdentity() }) }
    if (selection.active) BackHandler { selection.close() }
    LaunchedEffect(selectedId) { selected?.let(manager::open) }
    val playlists = remember(state.playlists, sourceFilter, installed, startup) {
        canonicalCachePlaylists(state.playlists)
            .filter { sourceFilter == null || it.source.name == sourceFilter }
            .sortedWith(compareBy<MusicPlaylist> { it.source.ordinal }.thenBy { it.id })
    }
    val primary = remember(playlists) { playlists.filter { it.isPrimaryCachePlaylist } }
    val others = remember(playlists, search.query) {
        playlists.filterNot { it.isPrimaryCachePlaylist }.matchingCachePlaylistQuery(search.query)
    }
    // 详情页复用歌单的排序选择；全部缓存歌曲不属于任何歌单，单独保存。
    val playlistSort = selected?.let { rememberPlaylistSortSelection(it, it.sourceAccountId, emptyList()) }
    val songSort = rememberHostPlaylistSort("cache:tracks")
    val selectedTracks = remember(selected?.tracks, playlistSort?.value) {
        sortedPlaylistTracks(selected?.tracks.orEmpty().distinctBy { it.cacheIdentity() }, playlistSort?.value ?: PlaylistSort.ADDED_DESC)
    }
    val cached = remember(state.cachedTracks, sourceFilter, songSort.value) {
        sortedPlaylistTracks(state.cachedTracks.filter { sourceFilter == null || it.source.name == sourceFilter }
            .sortedWith(compareBy<MusicTrack> { it.source.ordinal }.thenBy { it.id }), songSort.value)
    }
    val removeSong: (MusicTrack) -> Unit = { track ->
        deleting = MusicPlaylist("cache-track:${track.id}", track.source, track.title, "", "", 1,
            track.artworkStart, track.artworkEnd, track.artworkMark, listOf(track), track.artworkUrl)
    }
    CompositionLocalProvider(LocalPlaylistMultiSelection provides selection.takeIf { selected != null }) {
    PlaybackSettingsMenuHost(bottomInset = bottomInset) {
        // 复用收藏夹列表的稳定内容作用域，设置列表不继承根歌单的收起进度。
        SourceLibraryContentScope {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
                    val columns = mainSourceLibraryColumns(maxWidth)
                    val wide = maxWidth >= 840.dp
                    val gutter = if (maxWidth >= 600.dp) 32.dp else 20.dp
                    LazyVerticalGrid(GridCells.Fixed(columns), state = grid, modifier = Modifier.widthIn(max = 1120.dp).fillMaxSize(),
                        contentPadding = PaddingValues(start = gutter, end = gutter, top = 20.dp, bottom = bottomInset + 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        item("header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                            SettingsHeader(selected?.title ?: if (selectedId == null) "缓存管理" else "缓存歌单", onBack = {
                                if (selection.active) selection.close() else onBack()
                            })
                        }
                        if (selectedId == null) {
                            if (wide) item("settings-wide", span = { GridItemSpan(maxLineSpan) }, contentType = "settings") {
                                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                    Box(Modifier.weight(1f)) { CacheUsageSettings(state) { clearing = it } }
                                    Box(Modifier.weight(1f)) { CacheCapacitySettings(state, manager::stageCapacity) }
                                }
                            } else {
                                item("usage", span = { GridItemSpan(maxLineSpan) }, contentType = "settings") {
                                    CacheUsageSettings(state) { clearing = it }
                                }
                                item("capacity", span = { GridItemSpan(maxLineSpan) }, contentType = "settings") {
                                    CacheCapacitySettings(state, manager::stageCapacity)
                                }
                            }
                            item("tabs", span = { GridItemSpan(maxLineSpan) }, contentType = "controls") {
                                LibrarySectionTabs(tab, listOf("按歌单", "缓存歌曲")) { tab = it; search.close() }
                            }
                            item("source-filter", span = { GridItemSpan(maxLineSpan) }, contentType = "controls") {
                                // 行高固定为按钮高度，切换页签时排序按钮出现不会顶动下方内容。
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    PlaybackSettingsMenuButton(MusicSource.entries.firstOrNull { it.name == sourceFilter }?.label ?: "全部音源", "筛选音源",
                                        listOf(PlaybackSettingsMenuOption("全部音源", sourceFilter == null) { sourceFilter = null }) +
                                            MusicSource.entries.map { provider -> PlaybackSettingsMenuOption(provider.label, sourceFilter == provider.name) { sourceFilter = provider.name } })
                                    if (tab == 1) MainSourcePlaylistSortButton(songSort.value, songSort.select)
                                }
                            }
                            if (tab == 0) {
                                if (primary.isNotEmpty()) item("group:primary", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                                    Text("一级歌单", modifier = cacheContentMotion(), style = MaterialTheme.typography.titleLarge)
                                }
                                items(primary, key = { "playlist:${cachePlaylistKey(it)}" }, contentType = { "playlist" }) { playlist ->
                                    LaunchedEffect(cachePlaylistKey(playlist), state.directoryRevision) { manager.preview(playlist) }
                                    Box(cacheContentMotion()) {
                                        CachePlaylistCard(playlist, state, { onOpen(cachePlaylistKey(playlist)) },
                                            { manager.play(playlist) { playback.playlist(it.sortedForPlayback(context, it.sourceAccountId)) } })
                                    }
                                }
                                // 标题和同行搜索框跟随页面滚动，不吸顶。
                                item("group:other", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                                    Box(cacheContentMotion()) { CachePlaylistSearchHeader(search) }
                                }
                                items(others, key = { "playlist:${cachePlaylistKey(it)}" }, contentType = { "playlist" }) { playlist ->
                                    LaunchedEffect(cachePlaylistKey(playlist), state.directoryRevision) { manager.preview(playlist) }
                                    Box(cacheContentMotion()) {
                                        CachePlaylistCard(playlist, state, { onOpen(cachePlaylistKey(playlist)) },
                                            { manager.play(playlist) { playback.playlist(it.sortedForPlayback(context, it.sourceAccountId)) } })
                                    }
                                }
                                if (others.isEmpty() && search.query.isNotBlank()) item("no-playlist-match", span = { GridItemSpan(maxLineSpan) }) {
                                    Text("未找到匹配的歌单", modifier = cacheContentMotion())
                                }
                                if (playlists.isEmpty()) item("empty-playlists", span = { GridItemSpan(maxLineSpan) }) {
                                    Text(if (!state.initialized) "" else
                                        "暂无歌单，启用对应音源或创建本地歌单后可在这里管理。", modifier = cacheContentMotion())
                                }
                            } else {
                                items(cached, key = { "song:${it.cacheIdentity()}" }, span = { GridItemSpan(maxLineSpan) }, contentType = { "song" }) { track ->
                                    Box(cacheContentMotion()) {
                                        CacheSongRow(track, state, onPlay, manager::cacheTrack, removeSong, currentTrackId, playing)
                                    }
                                }
                                if (cached.isEmpty()) item("empty-cache", span = { GridItemSpan(maxLineSpan) }) {
                                    Text(if (state.initialized) "暂无缓存歌曲" else "", modifier = cacheContentMotion())
                                }
                            }
                        } else if (selected != null) {
                            item("playlist-summary", span = { GridItemSpan(maxLineSpan) }, contentType = "summary") {
                                val complete = selected.tracks.count { state.statuses[it.cacheIdentity()]?.startsWith("已缓存") == true }
                                val protected = selected.tracks.count { it.cacheIdentity() in state.protected }
                                LibrarySettingsGroup {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("$complete / ${maxOf(selected.count, selected.tracks.size)} 首已缓存 · $protected 首受保护", Modifier.weight(1f))
                                        playlistSort?.let { MainSourcePlaylistSortButton(it.value, it.select) }
                                    }
                                    CachePlaylistControls(selected, state, manager) { deleting = it }
                                    CachePlaylistSelectionToolbar(selected, manager, selection)
                                }
                            }
                            items(selectedTracks, key = { "song:${it.cacheIdentity()}" },
                                span = { GridItemSpan(maxLineSpan) }, contentType = { "song" }) { track ->
                                CacheSongRow(track, state, onPlay, manager::cacheTrack, removeSong, currentTrackId, playing)
                            }
                        }
                        state.busyTrack?.let { title -> item("task", span = { GridItemSpan(maxLineSpan) }, contentType = "message") {
                            Text("正在缓存：$title", style = MaterialTheme.typography.bodySmall)
                        } }
                        state.message?.let { message -> item("message", span = { GridItemSpan(maxLineSpan) }, contentType = "message") {
                            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } }
                    }
                }
            }
        }
    }
    }
    CacheClearConfirmation(clearing, { clearing = null }, manager::clear)
    deleting?.let { playlist ->
        UiScaledAlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除${playlist.title}的缓存？") },
            text = { Text("只删除共用音频缓存，不删除歌单、收藏或本地音乐原文件。同曲在其他歌单中也会变为未缓存。") },
            confirmButton = { TextButton(onClick = { deleting = null; manager.remove(playlist) }) { Text("删除缓存") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}

/** 同一网格内衔接页签、筛选和搜索结果，不创建争用滚动状态的第二份列表。 */
private fun LazyGridItemScope.cacheContentMotion(): Modifier = Modifier.animateItem(
    fadeInSpec = musicMotion(220), placementSpec = musicMotion(280), fadeOutSpec = musicMotion(160),
)
