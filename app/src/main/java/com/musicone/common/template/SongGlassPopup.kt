package com.musicone

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.dp

/** 歌手、专辑和主题排序共用的锚点弹窗。定位和内容由各入口提供。 */
@Composable
internal fun SongGlassPopup(
    visibility: MutableTransitionState<Boolean>,
    backdrop: GraphicsLayer,
    bounds: Rect,
    anchor: Rect,
    localBounds: Rect,
    placement: Modifier,
    onDismiss: () -> Unit,
    avoidQueueRow: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surface.copy(alpha = .72f),
    content: @Composable () -> Unit,
) {
    val origin = qualityMenuTransformOrigin(anchor.center, localBounds)
    AnimatedVisibility(visibility,
        enter = fadeIn(musicMotion(220)) + if (avoidQueueRow) EnterTransition.None else
            scaleIn(musicMotion(280), initialScale = .84f, transformOrigin = origin),
        exit = fadeOut(musicMotion(180)) + if (avoidQueueRow) ExitTransition.None else
            scaleOut(musicMotion(220), targetScale = .92f, transformOrigin = origin)) {
        PlayerHighFrameRateWhile { true }
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { onDismiss() }) {
            val shape = RoundedCornerShape(28.dp)
            MusicOneBackdropGlass(
                backdropLayer = backdrop, backdropBounds = bounds,
                modifier = placement.clip(shape).clickable(remember { MutableInteractionSource() }, null) {},
                shape = shape, blurRadius = 24.dp, containerColor = containerColor,
                fallbackColor = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.surface.copy(alpha = .2f)),
            ) { content() }
        }
    }
}
