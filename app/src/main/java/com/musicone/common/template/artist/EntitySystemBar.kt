package com.musicone

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf

/** 仅决定图标明暗。背景由每一页自己绘制，转场中也不加纯色遮挡。 */
@Composable
internal fun EntitySystemBar(navigation: EntityNavigation, player: PageMotion,
    recommendation: RecommendationNavigation, settingsMotion: PageMotion,
    rootColor: Color = Color.Unspecified, rootDarkIcons: Boolean? = null,
    playerDarkIcons: Boolean = false, playerDarkNavigation: Boolean = playerDarkIcons) {
    val base = MaterialTheme.colorScheme.background
    val root = if (rootColor == Color.Unspecified) base else rootColor
    val cover = rememberPlaylistStatusColor(recommendation.playlist)
    val playlistColor = when (recommendation.backdropDarkIcons.value) {
        true -> Color.White
        false -> Color.Black
        null -> if (recommendation.detailToolbar.value?.pastCover == true) base else cover
    }
    var pageColor = lerp(root, playlistColor, recommendation.motion.value)
    navigation.pages.forEach { frame -> key(frame.key) {
        val album = (frame.target as? EntityTarget.Album)?.playlist
        val target = if (album != null) {
            val tint = rememberPlaylistStatusColor(album)
            if (frame.albumToolbar.pastCover) base else tint
        } else frame.statusBarColor ?: pageColor
        pageColor = lerp(pageColor, target, frame.motion.value)
    } }
    val color = lerp(pageColor, base, settingsMotion.value)
    // SideEffect 不会自己订阅展开进度；越过切换点时重组一次，图标才会跟着换色。
    val playerHalf by remember(player) { derivedStateOf { player.value >= .5f } }
    val playerCovers by remember(player) { derivedStateOf { player.value >= .85f } }
    val playerProgress = if (playerCovers) 1f else if (playerHalf) .5f else 0f
    val view = LocalView.current
    val activity = remember(view) {
        generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
    }
    SideEffect {
        activity?.window?.let {
            val controller = WindowCompat.getInsetsController(it, view)
            val atRoot = recommendation.motion.value < .01f &&
                navigation.pages.all { frame -> frame.motion.value < .01f } && settingsMotion.value < .01f
            val darkStatus = if (atRoot && rootDarkIcons != null && !playerCovers) {
                rootDarkIcons
            } else {
                useDarkStatusIcons(color.luminance(), playerProgress, playerDarkIcons)
            }
            val darkNavigation = if (atRoot && rootDarkIcons != null && !playerHalf) {
                rootDarkIcons
            } else {
                if (playerHalf) playerDarkNavigation
                else if (navigation.pages.isEmpty() && recommendation.motion.value > .5f && settingsMotion.value < .5f)
                    recommendation.backdropDarkIcons.value ?: (base.luminance() > .4f)
                else base.luminance() > .4f
            }
            if (controller.isAppearanceLightStatusBars != darkStatus) controller.isAppearanceLightStatusBars = darkStatus
            if (controller.isAppearanceLightNavigationBars != darkNavigation) controller.isAppearanceLightNavigationBars = darkNavigation
        }
    }
}

// 按播放页展开进度切状态栏图标颜色：播放页快拉到顶时切到它自己的图标颜色（默认浅色），准备阶段先不切。
internal fun useDarkStatusIcons(backgroundLuminance: Float, playerProgress: Float, playerDarkIcons: Boolean = false, playerDarkNavigation: Boolean = playerDarkIcons): Boolean =
    if (playerProgress < .85f) backgroundLuminance > .4f else playerDarkIcons
