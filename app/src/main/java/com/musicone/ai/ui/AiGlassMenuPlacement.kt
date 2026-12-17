package com.musicone

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize

/**
 * 扣除状态栏、返回键、导航栏、输入法和迷你播放器后的菜单可用区域。
 * 顶部返回键与菜单的 12dp 边距合计让开顶栏，避免超长菜单压住返回键或伸进状态栏。
 */
internal fun aiGlassMenuSafeBounds(
    width: Float,
    height: Float,
    safeLeft: Float,
    safeTop: Float,
    safeRight: Float,
    safeBottom: Float,
    backClearance: Float,
    playerBottom: Float,
): Rect {
    val left = safeLeft.coerceAtLeast(0f)
    val right = (width - safeRight.coerceAtLeast(0f)).coerceAtLeast(left + 1f)
    val top = (safeTop.coerceAtLeast(0f) + backClearance.coerceAtLeast(0f)).coerceAtMost(height)
    val bottom = (height - maxOf(safeBottom.coerceAtLeast(0f), playerBottom.coerceAtLeast(0f))).coerceAtLeast(top + 1f)
    return Rect(left, top, right, bottom)
}

/**
 * AI 玻璃菜单的锚定位置：优先贴在触发按钮下方，下方放不下就翻到按钮上方。
 * 按钮比菜单窄时右对齐按钮右边缘，比菜单宽（整行按钮）时按按钮中心居中，最后收进安全边距。
 */
internal fun aiGlassMenuOffset(anchor: Rect, host: Rect, size: IntSize, gap: Float, margin: Float): Offset {
    val width = size.width.toFloat()
    val height = size.height.toFloat()
    val minX = host.left + margin
    val maxX = (host.right - width - margin).coerceAtLeast(minX)
    val minY = host.top + margin
    val maxY = (host.bottom - height - margin).coerceAtLeast(minY)
    val preferredX = if (anchor.width >= width) anchor.center.x - width / 2f else anchor.right - width
    val below = anchor.bottom + gap
    val preferredY = if (below + height <= host.bottom - margin) below else anchor.top - gap - height
    return Offset(preferredX.coerceIn(minX, maxX), preferredY.coerceIn(minY, maxY))
}
