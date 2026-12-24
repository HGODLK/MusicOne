package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp

@Composable
internal fun EntityPageHost(navigation: EntityNavigation, state: MusicOneUiState, player: MusicPlaybackRuntime,
    bottomInset: Dp, createdPlaylists: List<MusicPlaylist>, onChanged: (MusicPlaylist) -> Unit) {
    navigation.pages.forEachIndexed { index, frame -> key(frame.key) {
        val top = index == navigation.pages.lastIndex
        val pull = remember(frame.key) { PlaylistPullState() }
        val pageLayer = rememberGraphicsLayer()
        frame.artistAvatar?.let { PrepareArtistAvatar(it) }
        SideEffect { frame.pageLayer = pageLayer }
        LaunchedEffect(frame.motion.phase) { if (frame.motion.phase == MotionPhase.SHOWN) pull.active = false }
        CompositionLocalProvider(LocalEntityFrame provides frame, LocalEntityActive provides top,
            LocalPlaylistPull provides pull,
            LocalPlaylistMotion provides frame.motion, LocalPlaylistCardTransition provides null,
            LocalPlaylistContentEntrance provides { 1f }) {
            // 底层页面保活并记住滚动位置，不额外盖全屏透明拦截层。
            Box(Modifier.fillMaxSize().onGloballyPositioned { frame.motion.updateHost(it.boundsInRoot()) }.graphicsLayer {
                alpha = if (frame.motion.phase == MotionPhase.HIDDEN || frame.motion.phase == MotionPhase.PREPARING) 0f
                    else 1f
            }.drawWithContent {
                // 只有完全展开后才录制本页给下一级页面当背景采样，避免转场期间自己采自己形成死循环。
                if (frame.motion.phase == MotionPhase.SHOWN) {
                    pageLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(pageLayer)
                } else drawContent()
            }) {
                val returningMenu = frame.sourceMenu?.takeIf { it.liveBackdrop && !frame.motion.wantsOpen }?.surfaceLayer
                ExpandingPageSurface(frame.origin, { frame.motion.value },
                    if (returningMenu == null) frame.menuImage else null, translateContent = false,
                    sourceContent = returningMenu?.let { layer -> { EntityReturnMenuSurface(layer) } },
                    sourceDrift = EntitySourceDrift,
                    backgroundContent = { EntityPageGlass(frame) }) {
                    when (val target = frame.target) {
                        is EntityTarget.Artist -> ArtistScreen(target.singer, state, bottomInset, createdPlaylists,
                            { if (navigation.pages.lastOrNull() === frame) navigation.back() }, { tracks, selected ->
                                if (selected != null) player.playTrackNext(selected) else playEntityTracks(player, tracks)
                            }, onChanged)
                        is EntityTarget.Album -> EntityAlbumScreen(target.playlist, state, bottomInset, createdPlaylists,
                            { if (navigation.pages.lastOrNull() === frame) navigation.back() }, { tracks, selected ->
                                if (selected != null) player.playTrackNext(selected) else playEntityTracks(player, tracks)
                            }, onChanged, onShuffle = { player.playPlaylist(it, shuffle = true) })
                    }
                }
                frame.sourceMenu?.artistArtworkState?.let { artwork ->
                    RetainedMenuArtistArtworkOverlay(artwork, frame)
                }
                when (val target = frame.target) {
                    is EntityTarget.Artist -> FlyingPlaylistArtwork(frame.motion, target.singer.artwork,
                        frame.artistAvatar?.startColor ?: 0xFFCEDCD7, frame.artistAvatar?.endColor ?: 0xFF779187,
                        target.singer.name.take(1), followPull = false, centeredMark = true,
                        artistAvatar = frame.artistAvatar,
                        sourceRotation = frame.menuArtwork.firstOrNull { it.key == frame.sourceKey }?.rotation?.toFloat() ?: 0f)
                    is EntityTarget.Album -> {
                        FlyingPlaylistArtwork(frame.motion, target.playlist.artworkUrl,
                            target.playlist.artworkStart, target.playlist.artworkEnd, target.playlist.artworkMark,
                            followPull = false)
                    }
                }
            }
        }
    } }
}

private fun playEntityTracks(player: MusicPlaybackRuntime, tracks: List<MusicTrack>) {
    if (tracks.isEmpty()) return
    val first = tracks.first()
    player.playPlaylist(MusicPlaylist("entity-playback", first.source, first.artists, "", "", tracks.size,
        first.artworkStart, first.artworkEnd, first.artworkMark, tracks))
}

internal data class EntityBackdropSource(val layer: GraphicsLayer, val bounds: Rect)

/** 悬浮毛玻璃优先采样最顶上已展开的实体页，还在转场动画里时先继续采底下的来源页。 */
internal fun EntityNavigation.currentPageBackdrop(rootLayer: GraphicsLayer, rootBounds: Rect): EntityBackdropSource {
    val frame = pages.lastOrNull { it.motion.phase == MotionPhase.SHOWN && it.pageLayer != null &&
        it.motion.hostBounds.width > 0f && it.motion.hostBounds.height > 0f }
    val layer = frame?.pageLayer
    return if (frame != null && layer != null) EntityBackdropSource(layer, frame.motion.hostBounds)
        else EntityBackdropSource(rootLayer, rootBounds)
}
