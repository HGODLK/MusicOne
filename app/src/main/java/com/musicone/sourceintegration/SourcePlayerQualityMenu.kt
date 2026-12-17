package com.musicone.sourceintegration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import com.musicone.MusicOneUiState
import com.musicone.MusicPlaybackRuntime
import com.musicone.PageMotion
import com.musicone.PlayerQualityMenuOverlay
import com.musicone.PlayerQualityMenuState
import com.musicone.playerQualityBackdropSnapshot

/** 数据播放器的音质菜单，与经典播放页同一套玻璃菜单，横屏时跟随画面方向。 */
internal class SourcePlayerQualityMenu(val state: PlayerQualityMenuState, val backdrop: GraphicsLayer) {
    fun snapshot(): Modifier = Modifier.playerQualityBackdropSnapshot(backdrop, state.expanded)

    @Composable
    fun Overlay(player: MusicOneUiState, playback: MusicPlaybackRuntime, motion: PageMotion) = PlayerQualityMenuOverlay(
        state, player, playback::ensureQualityOptions, { playback.refreshQualityOptions(interactive = true) }, motion, backdrop)
}

@Composable
internal fun rememberSourcePlayerQualityMenu(enabled: Boolean): SourcePlayerQualityMenu? {
    if (!enabled) return null
    val layer = rememberGraphicsLayer()
    return remember(layer) { SourcePlayerQualityMenu(PlayerQualityMenuState(), layer) }
}
