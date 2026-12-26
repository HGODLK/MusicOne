package com.musicone

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MainSourceRecentPlaySection(
    state: MainSourceRecentPlayUiState,
    signedIn: Boolean,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    edgeInset: Dp = 0.dp,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    animateHeight: Boolean = false,
) {
    val target = remember(state.snapshot) { state.snapshot.asRecentPlaylists() }
    val rowState = rememberLazyListState()
    val arrival = rememberRecentPlaylistArrival(target, rowState, visible, with(LocalDensity.current) { 14.dp.roundToPx() })
    val playlists = arrival.displayed(target)
    // 高度动画会裁剪内容，新歌单滑入期间先摘掉；此时高度本来就不变。
    val height = if (animateHeight && !arrival.active) Modifier.animateContentSize(musicSpring()) else Modifier
    val horizontalPadding = Modifier.padding(horizontal = edgeInset)
    Column(modifier.then(height).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("最近播放", fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = horizontalPadding)
        when {
            playlists.isNotEmpty() -> BoxWithConstraints(Modifier.fillMaxWidth().then(arrival.host)) {
                val contentWidth = (maxWidth - edgeInset * 2).coerceAtLeast(0.dp)
                val cardWidth = if (contentWidth >= 600.dp) 168.dp else 148.dp
                // 滑到最左边后继续右滑交给根页面回到首页。
                LazyRow(
                    Modifier.fillMaxWidth().rootPageEdgeSwipe(rowState),
                    state = rowState,
                    contentPadding = PaddingValues(horizontal = edgeInset),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(playlists, key = MusicPlaylist::id) { playlist ->
                        Column(Modifier.width(cardWidth)
                            .animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = musicMotion(400))
                            .then(arrival.card(playlist.id))) {
                            MainSourceLibraryPlaylistCard(
                                playlist = playlist,
                                artworkVersion = 0L,
                                sourceKey = "${playlist.source.id}:my-recent:${playlist.id}",
                                onClick = { onOpenPlaylist(playlist) },
                                supportText = if (playlist.tracks.isNotEmpty()) {
                                    "${playlist.count}首"
                                } else {
                                    "歌单"
                                },
                                reserveTwoTitleLines = true,
                            )
                        }
                    }
                }
            }
            !signedIn -> Box(horizontalPadding) { MainSourceInlineMessage("登录后同步最近播放") }
            state.loading && !state.settled -> Unit
            else -> Box(horizontalPadding) { MainSourceInlineMessage(state.message ?: "还没有最近播放记录") }
        }
    }
}
