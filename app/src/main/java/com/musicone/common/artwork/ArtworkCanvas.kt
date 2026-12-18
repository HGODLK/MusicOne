package com.musicone

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** 计算按 Crop 铺满目标宽高比时，从原图中居中裁切的像素区域。 */
internal fun coverBitmapSourceRect(
    bitmapWidth: Int,
    bitmapHeight: Int,
    destinationRatio: Float,
): Pair<IntOffset, IntSize> {
    val sourceRatio = bitmapWidth.toFloat() / bitmapHeight
    val sourceWidth: Int
    val sourceHeight: Int
    if (sourceRatio > destinationRatio) {
        sourceHeight = bitmapHeight
        sourceWidth = (sourceHeight * destinationRatio).roundToInt().coerceIn(1, bitmapWidth)
    } else {
        sourceWidth = bitmapWidth
        sourceHeight = (sourceWidth / destinationRatio).roundToInt().coerceIn(1, bitmapHeight)
    }
    val offset = IntOffset((bitmapWidth - sourceWidth) / 2, (bitmapHeight - sourceHeight) / 2)
    return offset to IntSize(sourceWidth, sourceHeight)
}

internal fun DrawScope.drawCoverBitmap(
    bitmap: ImageBitmap,
    bounds: Rect,
    alpha: Float = 1f,
    destinationAspectRatio: Float? = null,
) {
    if (bounds.width <= 0f || bounds.height <= 0f || bitmap.width <= 0 || bitmap.height <= 0) return
    val destinationRatio = destinationAspectRatio?.takeIf { it > 0f } ?: (bounds.width / bounds.height)
    val (srcOffset, srcSize) = coverBitmapSourceRect(bitmap.width, bitmap.height, destinationRatio)
    // 使用浮点平移与缩放代替整数取整目标矩形，消除返回末段亚像素移动时的 1px 跳动。
    withTransform({
        translate(bounds.left, bounds.top)
        scale(bounds.width / srcSize.width.toFloat(), bounds.height / srcSize.height.toFloat(), Offset.Zero)
    }) {
        drawImage(
            image = bitmap,
            srcOffset = srcOffset,
            srcSize = srcSize,
            dstOffset = IntOffset.Zero,
            dstSize = srcSize,
            filterQuality = FilterQuality.High,
            alpha = alpha,
        )
    }
}
