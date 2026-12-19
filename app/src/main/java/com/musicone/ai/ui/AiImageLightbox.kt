package com.musicone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch

/**
 * 全屏查看大图浮层：从点击缩略图的实际位置平滑展开到全屏居中，关闭时动画缩回原位；
 * 支持双指缩放、平移、双击复位与返回键关闭，并尊重减少动态效果设置。
 */
@Composable
internal fun AiImageLightbox(request: AiImagePreviewRequest?, onDismiss: () -> Unit) {
    var retained by remember { mutableStateOf<AiImagePreviewRequest?>(null) }
    var mounted by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(request) {
        if (request != null) {
            retained = request
            closing = false
            mounted = true
            progress.snapTo(0f)
            if (ExperiencePreferences.options.reduceMotion) progress.snapTo(1f)
            else progress.animateTo(1f, musicMotion(280))
        } else if (mounted) {
            closing = true
            if (ExperiencePreferences.options.reduceMotion) progress.snapTo(0f)
            else progress.animateTo(0f, musicMotion(220))
            mounted = false
            closing = false
            retained = null
        }
    }

    if (!mounted) return
    val active = request ?: retained ?: return
    val id = active.imageId
    val startDismiss: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                if (ExperiencePreferences.options.reduceMotion) progress.snapTo(0f)
                else progress.animateTo(0f, musicMotion(220))
                mounted = false
                closing = false
                retained = null
                onDismiss()
            }
        }
    }

    BackHandler(enabled = !closing, onBack = startDismiss)

    androidx.compose.ui.window.Dialog(onDismissRequest = startDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
    if (id.isMioVideo()) {
        MioVideoPreview(id,startDismiss)
        return@Dialog
    }
    val fullBitmap = rememberAiWorkspaceBitmap(id, AI_UPLOAD_MAX_LONG_SIDE)
    val thumbBitmap = remember(id) { cachedAiWorkspaceThumbnail(id) }
    val displayBitmap = fullBitmap ?: thumbBitmap
    val knownAspect = displayBitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) }
        ?: rememberAiWorkspaceImageAspect(id)
        ?: cachedAiWorkspaceAspect(id)
        ?: 1f

    var scale by remember(id) { mutableFloatStateOf(1f) }
    var offset by remember(id) { mutableStateOf(Offset.Zero) }
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()

    val fraction = progress.value.coerceIn(0f, 1f)

    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { hostBounds = it.boundsInRoot() }
            .background(Color.Black.copy(alpha = .92f * fraction))
            .pointerInput(id) {
                detectTapGestures(
                    onTap = {
                        if (scale > 1.01f) { scale = 1f; offset = Offset.Zero }
                        else startDismiss()
                    },
                    onDoubleTap = {
                        if (scale > 1.01f) { scale = 1f; offset = Offset.Zero }
                        else scale = 2.5f
                    },
                )
            }
            .pointerInput(id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (fraction < .98f) return@detectTransformGestures
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    offset = if (nextScale <= 1.01f) Offset.Zero else offset + pan
                }
            },
    ) {
        if (displayBitmap != null && hostBounds.width > 0f && hostBounds.height > 0f) {
            val padEdgePx = with(density) { 16.dp.toPx() }
            val padLeft = with(density) { safePadding.calculateLeftPadding(layoutDirection).toPx() } + padEdgePx
            val padRight = with(density) { safePadding.calculateRightPadding(layoutDirection).toPx() } + padEdgePx
            val padTop = with(density) { safePadding.calculateTopPadding().toPx() } + padEdgePx
            val padBottom = with(density) { safePadding.calculateBottomPadding().toPx() } + padEdgePx
            val endRect = aiLightboxFittedRect(
                hostBounds.width, hostBounds.height, padLeft, padTop, padRight, padBottom, knownAspect,
            )
            val localSource = active.sourceBounds
                ?.takeIf { it.width > 1f && it.height > 1f }
                ?.translate(-hostBounds.left, -hostBounds.top)
            val currentRect = if (localSource != null) {
                Rect(
                    left = lerp(localSource.left, endRect.left, fraction),
                    top = lerp(localSource.top, endRect.top, fraction),
                    right = lerp(localSource.right, endRect.right, fraction),
                    bottom = lerp(localSource.bottom, endRect.bottom, fraction),
                )
            } else {
                val fallbackScale = lerp(.90f, 1f, fraction)
                val w = endRect.width * fallbackScale
                val h = endRect.height * fallbackScale
                Rect(
                    left = endRect.center.x - w / 2f,
                    top = endRect.center.y - h / 2f,
                    right = endRect.center.x + w / 2f,
                    bottom = endRect.center.y + h / 2f,
                )
            }
            val currentCornerPx = with(density) { lerp(active.cornerRadiusDp, 0f, fraction).coerceAtLeast(0f).dp.toPx() }
            // 收起时若用户放大过，跟随收起进度平滑回正缩放和平移，避免收回到缩略图时位置错偏。
            val effectiveScale = lerp(1f, scale, fraction)
            val effectiveOffsetX = lerp(0f, offset.x, fraction)
            val effectiveOffsetY = lerp(0f, offset.y, fraction)
            val clipPath = remember { Path() }
            val imageAlpha = if (localSource != null) 1f else fraction
            // 改用全屏 Canvas 浮点裁剪与绘制，消除每帧重测布局与 IntOffset 取整造成的末段 1px 阶梯跳动。
            Canvas(Modifier.fillMaxSize()) {
                if (imageAlpha <= 0f || currentRect.width <= 0f || currentRect.height <= 0f) return@Canvas
                clipPath.reset()
                clipPath.addRoundRect(RoundRect(currentRect, CornerRadius(currentCornerPx)))
                withTransform({
                    translate(effectiveOffsetX, effectiveOffsetY)
                    if (effectiveScale != 1f) scale(effectiveScale, effectiveScale, currentRect.center)
                }) {
                    clipPath(clipPath) {
                        drawCoverBitmap(displayBitmap, currentRect, alpha = imageAlpha)
                    }
                }
            }
        } else if (displayBitmap == null) {
            Icon(
                Icons.Rounded.BrokenImage,
                contentDescription = "图片不可用",
                tint = Color.White.copy(alpha = .7f * fraction),
                modifier = Modifier.align(Alignment.Center).size(48.dp),
            )
        }
        Surface(
            modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(16.dp)
                .graphicsLayer { alpha = fraction },
            shape = CircleShape,
            color = Color.Black.copy(alpha = .56f),
        ) {
            IconButton(onClick = startDismiss) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回 Mio", tint = Color.White)
            }
        }
    }
    }
}
