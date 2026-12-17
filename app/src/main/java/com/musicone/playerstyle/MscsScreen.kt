package com.musicone.playerstyle

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.musicone.pageCutout

/** relativeTo 能直接写的屏幕参照：整块屏幕（含安全区以外）与挖孔。 */
internal const val MSCS_SCREEN = "@screen"
internal const val MSCS_CUTOUT = "@cutout"
internal val MSCS_SCREEN_REFERENCES = setOf(MSCS_SCREEN, MSCS_CUTOUT)

/** 屏幕圆角减去离屏幕边的距离，内外两道弧线才同心。 */
private val MSCS_SCREEN_CORNER = Regex("@screen(?:-(\\d+(?:\\.\\d+)?))?")

internal fun mscsScreenCornerSupported(raw: Any?) = raw is String && MSCS_SCREEN_CORNER.matches(raw.trim())

internal fun mscsScreenCorner(raw: Any?, values: Map<String, Any>): Float? {
    val match = (raw as? String)?.let { MSCS_SCREEN_CORNER.matchEntire(it.trim()) } ?: return null
    val screen = (values[MSCS_SCREEN] as? Number)?.toFloat() ?: 0f
    return (screen - (match.groupValues[1].toFloatOrNull() ?: 0f)).coerceAtLeast(0f)
}

/**
 * 元素以哪块区域为参照。没有挖孔时给出屏幕物理顶边正中的一个点，位置不会乱跳，要不要显示由 cutout 状态决定。
 */
internal fun mscsScreenReference(name: String?, cutout: Rect?, rotation: Int, page: Size): MscsRect? = when (name) {
    MSCS_SCREEN -> MscsRect(0f, 0f, page.width, page.height)
    MSCS_CUTOUT -> {
        val window = if (rotation == 0) page else Size(page.height, page.width)
        val hole = pageCutout(cutout ?: Rect(window.width / 2f, 0f, window.width / 2f, 0f), rotation, page)
        MscsRect(hole.left, hole.top, hole.right, hole.bottom)
    }
    else -> null
}

/** 手机横屏时挖孔落在左右一侧，两侧留同样的距离，整页不偏向一边；与经典横屏页一致。 */
internal fun mscsContentArea(left: Float, top: Float, right: Float, bottom: Float, rotation: Int, page: Size): MscsRect {
    val side = maxOf(left, right)
    val start = if (rotation == 0) left else side
    val end = if (rotation == 0) right else side
    return MscsRect(start, top, (page.width - end).coerceAtLeast(start), (page.height - bottom).coerceAtLeast(top))
}
