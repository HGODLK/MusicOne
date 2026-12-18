package com.musicone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal fun miniPlayerAccessoryAlpha(progress: Float): Float {
    val remaining = 1f - (progress / MINI_PLAYER_ACCESSORY_FADE_END).coerceIn(0f, 1f)
    return remaining * remaining * (3f - 2f * remaining)
}

private const val MINI_PLAYER_ACCESSORY_FADE_END = .6f

@Composable
internal fun FlyingMiniPlayerAccessories(motion: PageMotion, favorite: Boolean) {
    val handoff = LocalPlayerControlHandoff.current
    Box(Modifier.fillMaxSize()) {
        FlyingMiniPlayerAccessory(
            motion = motion,
            key = "miniFavorite",
            icon = if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            tint = if (favorite) PlayerFavoriteColor else handoff?.sourceInk(
                "favorite",
                MaterialTheme.colorScheme.onSurfaceVariant,
            ) ?: MaterialTheme.colorScheme.onSurfaceVariant,
            iconSize = 18,
        )
        FlyingMiniPlayerAccessory(
            motion = motion,
            key = "miniNext",
            icon = Icons.Default.SkipNext,
            tint = handoff?.sourceInk("next", MaterialTheme.colorScheme.onSurface)
                ?: MaterialTheme.colorScheme.onSurface,
            iconSize = 21,
        )
    }
}

@Composable
private fun FlyingMiniPlayerAccessory(
    motion: PageMotion,
    key: String,
    icon: ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    iconSize: Int,
) {
    // 与主控件一样提前挂载，运动开始时只切换绘制，避免收藏和下一首晚一帧出现。
    val bounds = motion.sourceSnapshot[key] ?: motion.sources[key] ?: return
    val density = LocalDensity.current
    val flight = LocalPhonePlayerFlightRotation.current
    val rotation = LocalPhonePlayerRotation.current
    val localBounds = Rect(
        left = bounds.bounds.left - motion.hostBounds.left,
        top = bounds.bounds.top - motion.hostBounds.top,
        right = bounds.bounds.right - motion.hostBounds.left,
        bottom = bounds.bounds.bottom - motion.hostBounds.top,
    )
    Box(
        Modifier
            .size(with(density) { localBounds.width.toDp() }, with(density) { localBounds.height.toDp() })
            .graphicsLayer {
                val source = playerSourceAnchor(motion, key)
                alpha = if (motion.moving && source != null) miniPlayerAccessoryAlpha(motion.value) else 0f
                if (source != null) {
                    if (flight != null && (rotation != 0 || flight.handoffActive)) {
                        val pose = phonePlayerFlightSource(motion, flight, rotation, key, source.bounds)
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin.Center
                        // 直接以宿主原点为基准使用浮点平移，消除原 IntOffset 底座取整带来的半像素误差。
                        translationX = pose.bounds.center.x - motion.hostBounds.left - localBounds.width / 2f
                        translationY = pose.bounds.center.y - motion.hostBounds.top - localBounds.height / 2f
                        scaleX = pose.bounds.width / bounds.bounds.width
                        scaleY = pose.bounds.height / bounds.bounds.height
                        rotationZ = pose.rotation
                    } else {
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    translationX = source.bounds.left - motion.hostBounds.left
                    translationY = source.bounds.top - motion.hostBounds.top
                    scaleX = source.bounds.width / bounds.bounds.width
                    scaleY = source.bounds.height / bounds.bounds.height
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize.dp))
    }
}
