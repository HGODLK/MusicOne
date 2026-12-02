package com.musicone

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PlayerCoverStage(track: MusicTrack, playing: Boolean, motion: PageMotion, modifier: Modifier, anchorsEnabled: Boolean = true) {
    val scale by rememberPlayerCoverScale(playing, motion)
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // 封面边长取左栏宽度的 2/3（以三星 Tab S8 Ultra 的比例为准），并受可用高度约束；不再写死 dp 上限，大屏随之放大。
        val side = minOf(maxWidth * 2f / 3f, (maxHeight - 24.dp).coerceAtLeast(1.dp))
        val markSize = minOf(120f, side.value * .34f)
        Box(Modifier.size(side).graphicsLayer { scaleX = scale; scaleY = scale }) {
            PlayerArtwork(track, motion,
                Modifier.fillMaxSize().motionAnchor(if (anchorsEnabled) motion else null, "cover", true, corner = 12f * scale, markSize = markSize * scale, markX = 1f, markY = -1f, boundsScale = scale, contentScale = scale),
                markSize.sp, RoundedCornerShape(12.dp))
        }
    }
}

@Composable
internal fun PlayerSongInformation(track: MusicTrack, favorite: Boolean, motion: PageMotion,
    modifier: Modifier = Modifier,
    anchorsEnabled: Boolean = true, actionTrack: MusicTrack = track, lyricsOpened: Boolean = false, onFavorite: () -> Unit) {
    val textMarquee = playerTextMarqueeEnabled(motion.phase, motion.targetContentHandoff)
    val ink = LocalContentColor.current
    // 歌名左缘和红心右缘都以进度条为准，和手机竖屏一致。
    Row(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).playerRelatedInformation(actionTrack, !lyricsOpened && motion.phase == MotionPhase.SHOWN)) {
            TrackTitle(track,
                modifier = Modifier
                    .motionAnchor(if (anchorsEnabled) motion else null, "title", true, hideDuringMotion = false, textSizeSp = 22f)
                    .playerTextHandoffCapture(motion, "title", track)
                    .onlineLyricOffset(actionTrack, lyricsOpened && motion.phase == MotionPhase.SHOWN),
                style = MusicOneTextStyles.playerTitle, color = ink,
                marquee = true, marqueeRunning = textMarquee,
                badgeOnDark = ink.luminance() > .5f, showBadges = false, primaryTitleOnly = true)
            val artistText = playerPrimaryArtists(track.artists)
            val artistDirection = if (isRtlStrongText(artistText)) androidx.compose.ui.unit.LayoutDirection.Rtl
                else androidx.compose.ui.platform.LocalLayoutDirection.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides artistDirection) {
                Text(musicOneUiAnnotatedString(artistText),
                    style = MusicOneTextStyles.playerArtist.copy(textDirection = contentTextDirection(artistText)),
                    color = ink.copy(alpha = .62f), maxLines = 1,
                    modifier = Modifier
                        .motionAnchor(if (anchorsEnabled) motion else null, "subtitle", true, hideDuringMotion = false, textSizeSp = 16f)
                        .playerTextHandoffCapture(motion, "subtitle", track)
                        .playerRelatedInformation(actionTrack, lyricsOpened && motion.phase == MotionPhase.SHOWN)
                        .basicMarquee(iterations = if (textMarquee) Int.MAX_VALUE else 0))
            }
        }
        PlayerFavoriteButton(actionTrack, favorite, onFavorite,
            // 位移放在淡入图层外侧：透明度小于 1 时离屏缓冲按图层大小裁剪，放里面会切掉红心右缘。
            Modifier.offset(x = PLAYER_FAVORITE_PROGRESS_SHIFT).playerDetailReveal(motion))
    }
}
