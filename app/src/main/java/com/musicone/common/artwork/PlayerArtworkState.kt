package com.musicone

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

// 只用封面相关字段当切换 key，歌词、播放地址或音质更新时不会重新触发封面渐变。
internal data class ArtworkIdentity(val url: String?, val start: Long, val end: Long, val mark: String)

internal fun MusicTrack.artworkIdentity() = ArtworkIdentity(artworkUrl, artworkStart, artworkEnd, artworkMark)

internal data class PlayerArtworkFrame(val identity: ArtworkIdentity, val bitmap: Bitmap?)

@Composable
internal fun rememberPlayerArtwork(track: MusicTrack): State<PlayerArtworkFrame> {
    val identity = track.artworkIdentity()
    val state = remember { mutableStateOf(PlayerArtworkFrame(identity, ArtworkRepository.peek(identity.url))) }
    // 目标封面已在内存缓存里时当帧同步，避免报错回退或隐藏切歌后的首帧仍残留旧封面。
    val cachedBitmap = if (state.value.identity != identity) ArtworkRepository.peek(identity.url) else null
    if (cachedBitmap != null) state.value = PlayerArtworkFrame(identity, cachedBitmap)
    var resumeSignal by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeSignal++ }
    LaunchedEffect(identity) {
        // 每次实际切换立即准备封面，旧封面在准备期间保持可见。
        val bitmap = ArtworkRepository.peek(identity.url) ?: ArtworkRepository.load(identity.url)
        ArtworkColorFieldRepository.prepare(identity, bitmap)
        if (bitmap == null && state.value.bitmap != null && identity.url == null) {
            // 切歌后如果新歌暂时没封面，按音源配置短暂停留旧封面等详情补全，元数据一到就立刻取消等待。
            delay((track.source.playerPresentation?.missingArtworkHoldMs ?: 0L).coerceAtLeast(0L))
        }
        // 加载期间保留上一张真实封面；目标确认无封面后才使用占位图。
        coroutineContext.ensureActive()
        state.value = PlayerArtworkFrame(identity, bitmap)
    }
    LaunchedEffect(resumeSignal, identity) {
        // 后台受系统限网导致封面加载失败时，回前台补拉一次；已有图时不做任何事。
        if (resumeSignal == 0 || identity.url.isNullOrBlank()) return@LaunchedEffect
        val current = state.value
        if (current.identity == identity && current.bitmap != null) return@LaunchedEffect
        val bitmap = ArtworkRepository.peek(identity.url) ?: ArtworkRepository.load(identity.url) ?: return@LaunchedEffect
        ArtworkColorFieldRepository.prepare(identity, bitmap)
        coroutineContext.ensureActive()
        state.value = PlayerArtworkFrame(identity, bitmap)
    }
    return state
}

internal fun adjacentArtworkUrls(current: MusicTrack?, queue: List<MusicTrack>): List<String> {
    if (current == null) return emptyList()
    val index = queue.indexOfFirst { it.id == current.id && it.source == current.source }
    val neighbors = if (index < 0) emptyList() else listOf(
        queue[(index + 1) % queue.size], queue[(index - 1 + queue.size) % queue.size],
    )
    return (listOf(current) + neighbors).mapNotNull { it.artworkUrl?.takeIf(String::isNotBlank) }.distinct()
}

internal fun CoroutineScope.prefetchPlayerArtwork(state: StateFlow<MusicOneUiState>) = launch {
    state.map { adjacentArtworkTracks(it.currentTrack, it.queue) }.distinctUntilChanged().collectLatest { tracks ->
        coroutineScope {
            tracks.firstOrNull()?.let { track -> launch {
                val bitmap = ArtworkRepository.load(track.artworkUrl)
                ArtworkColorFieldRepository.prepare(track.artworkIdentity(), bitmap)
            } }
            // 先保证当前这首的封面加载，前后邻曲等切歌渐变播完再解码，避免切歌掉帧。
            delay(PLAYER_ARTWORK_NEIGHBOR_PREFETCH_DELAY_MS)
            tracks.drop(1).forEach { track -> launch {
                val bitmap = ArtworkRepository.load(track.artworkUrl)
                ArtworkColorFieldRepository.prepare(track.artworkIdentity(), bitmap)
            } }
        }
    }
}

private fun adjacentArtworkTracks(current: MusicTrack?, queue: List<MusicTrack>): List<MusicTrack> {
    if (current == null) return emptyList()
    val index = queue.indexOfFirst { it.id == current.id && it.source == current.source }
    val neighbors = if (index < 0) emptyList() else listOf(
        queue[(index + 1) % queue.size], queue[(index - 1 + queue.size) % queue.size],
    )
    return (listOf(current) + neighbors).distinctBy { it.artworkUrl }
}

private const val PLAYER_ARTWORK_NEIGHBOR_PREFETCH_DELAY_MS = 1_000L
