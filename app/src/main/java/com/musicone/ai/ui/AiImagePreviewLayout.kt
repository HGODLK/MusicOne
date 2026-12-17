package com.musicone

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import kotlin.math.min

/** 聊天预览图完整展示的安全长宽比区间（约 9:23.7 ~ 23.4:9），常规全面屏手机截图不裁剪，仅极端长图/超宽图裁切。 */
internal const val AI_IMAGE_MIN_ASPECT = 0.38f
internal const val AI_IMAGE_MAX_ASPECT = 2.60f

internal data class AiImagePreviewRequest(
    val imageId: String,
    val sourceBounds: Rect? = null,
    val cornerRadiusDp: Float = 14f,
)

/** 聊天图片预览分发通道，附带触发缩略图在根窗口的矩形，供大图灯箱做展开/缩回衔接动画。 */
internal val LocalAiImagePreview = staticCompositionLocalOf<((AiImagePreviewRequest) -> Unit)?> { null }

internal fun aiClampedImageAspect(rawAspect: Float?): Float {
    val valid = rawAspect?.takeIf { it.isFinite() && it > 0f } ?: 1f
    return valid.coerceIn(AI_IMAGE_MIN_ASPECT, AI_IMAGE_MAX_ASPECT)
}

/** 计算单张预览图在给定最大宽高内按安全比例完整呈现的宽高（dp）。 */
internal fun aiPreviewBoxSizeDp(
    rawAspect: Float?,
    maxWidthDp: Float,
    maxHeightDp: Float,
    minWidthDp: Float = 72f,
    minHeightDp: Float = 72f,
): Pair<Float, Float> {
    val safeMaxW = maxWidthDp.coerceAtLeast(minWidthDp)
    val safeMaxH = maxHeightDp.coerceAtLeast(minHeightDp)
    val aspect = aiClampedImageAspect(rawAspect)
    var width = safeMaxW
    var height = width / aspect
    if (height > safeMaxH) {
        height = safeMaxH
        width = height * aspect
    }
    if (width < minWidthDp) {
        width = minWidthDp.coerceAtMost(safeMaxW)
        height = (width / aspect).coerceAtMost(safeMaxH)
    }
    if (height < minHeightDp) {
        height = minHeightDp.coerceAtMost(safeMaxH)
        width = (height * aspect).coerceAtMost(safeMaxW)
    }
    return width to height
}

/** 计算多图网格单格在固定列宽下的高度（dp）：保持原图完整比例，仅在极端长宽比时钳位。 */
internal fun aiGridTileHeightDp(
    rawAspect: Float?,
    columnWidthDp: Float,
    maxHeightDp: Float,
): Float {
    val aspect = aiClampedImageAspect(rawAspect)
    val minHeight = (columnWidthDp / AI_IMAGE_MAX_ASPECT).coerceAtLeast(56f)
    return (columnWidthDp / aspect).coerceIn(minHeight, maxHeightDp.coerceAtLeast(minHeight))
}

/** 计算大图灯箱内按 ContentScale.Fit 居中铺开后的目标矩形（容器局部像素坐标）。 */
internal fun aiLightboxFittedRect(
    hostWidth: Float,
    hostHeight: Float,
    padLeft: Float,
    padTop: Float,
    padRight: Float,
    padBottom: Float,
    aspect: Float,
): Rect {
    val safeAspect = aspect.takeIf { it.isFinite() && it > 0f } ?: 1f
    val availW = (hostWidth - padLeft - padRight).coerceAtLeast(1f)
    val availH = (hostHeight - padTop - padBottom).coerceAtLeast(1f)
    val scale = min(availW / safeAspect, availH)
    val width = (safeAspect * scale).coerceAtMost(availW)
    val height = scale.coerceAtMost(availH)
    val left = padLeft + (availW - width) / 2f
    val top = padTop + (availH - height) / 2f
    return Rect(left, top, left + width, top + height)
}
