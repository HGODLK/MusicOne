package com.musicone.sourceintegration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.musicone.LyricLoadState
import com.musicone.MusicOneUiState
import com.musicone.MusicPlaybackRuntime
import com.musicone.MusicTrack
import com.musicone.playerpage.PlayerLyrics
import com.musicone.playerpage.PlayerLyricsState
import com.musicone.sourceLyricTiming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private class SourcePlayerLyricsInput(val track: MusicTrack?, val loadState: LyricLoadState)

/**
 * 给页面元素用的整首歌词，全部在后台转换；切歌预览时就把下一首转好。
 * 还没转完的短暂间隙按加载中给出，不会把上一首的歌词当成新歌的。
 */
@Composable
internal fun rememberSourcePlayerLyrics(playback: MusicPlaybackRuntime, state: State<MusicOneUiState>): State<PlayerLyrics> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val converted = remember(playback) { mutableStateOf<PlayerLyrics?>(null) }
    LaunchedEffect(playback, lifecycle) {
        val cache = SourcePlayerDataCache()
        val current = playback.state.map { SourcePlayerLyricsInput(it.currentTrack, it.lyricLoadState) }
            .distinctUntilChanged { a, b -> a.track === b.track && a.loadState == b.loadState }
        val preview = playback.rapidTrackSwitch.presentation.map { it?.track }.distinctUntilChanged { a, b -> a === b }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(current, preview) { now, next -> now to next }.collectLatest { (now, next) ->
                converted.value = withContext(Dispatchers.Default) {
                    cache.lyrics(now.track, now.loadState) { song ->
                        sourceLyricTiming(song, runCatching { cache.sourceTrack(song) }.getOrNull())
                    }
                }
                if (next != null) withContext(Dispatchers.Default) { cache.prepare(next) }
            }
        }
    }
    return remember(converted, state) { derivedStateOf {
        val id = state.value.currentTrack?.id
        if (id == null) NoLyrics else converted.value?.takeIf { it.trackId == id }
            ?: PlayerLyrics(id, PlayerLyricsState.LOADING, emptyList())
    } }
}

private val NoLyrics = PlayerLyrics("", PlayerLyricsState.UNAVAILABLE, emptyList())
