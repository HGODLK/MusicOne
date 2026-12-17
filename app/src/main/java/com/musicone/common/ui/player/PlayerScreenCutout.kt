package com.musicone

import android.graphics.RectF
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/** 屏幕挖孔在窗口里的位置（像素）；没有挖孔时为空。由 [PlayerScreenCornerEffect] 随窗口同步。 */
internal object PlayerScreenCutout {
    var bounds by mutableStateOf<Rect?>(null)
        private set

    fun update(view: View) {
        bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { windowCutout(view) }.getOrNull() else null
    }
}

@RequiresApi(Build.VERSION_CODES.P)
private fun windowCutout(view: View): Rect? {
    val cutout = view.rootWindowInsets?.displayCutout ?: return null
    val areas = cutout.boundingRects.map { Rect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
    val root = view.rootView
    val path = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null else cutout.cutoutPath?.let {
        RectF().apply { it.computeBounds(this, true) }.run { Rect(left, top, right, bottom) } }
    return screenCutout(areas, path, Size(root.width.toFloat(), root.height.toFloat()))
}

/**
 * 系统给的矩形通常从屏幕边缘一直算到挖孔下沿；只有一个挖孔且能拿到真实轮廓时改用轮廓，圆心才准。
 * 横贯屏幕的曲面边缘不是挖孔。
 */
internal fun screenCutout(areas: List<Rect>, path: Rect?, window: Size): Rect? {
    val holes = areas.filter { !it.isEmpty && it.width < window.width * .7f && it.height < window.height * .7f }
    val hole = holes.maxByOrNull { it.width * it.height } ?: return null
    val exact = path?.takeIf { holes.size == 1 && !it.isEmpty && it.left >= hole.left - 1f && it.right <= hole.right + 1f &&
        it.top >= hole.top - 1f && it.bottom <= hole.bottom + 1f }
    return exact ?: hole
}

/** 窗口坐标换到播放页画布；手机横屏的画布绕窗口中心转了 [rotation] 度。 */
internal fun pageCutout(window: Rect, rotation: Int, page: Size): Rect {
    if (rotation == 0) return window
    val center = Offset(page.width / 2f, page.height / 2f)
    // 画布转过九十度，窗口的宽高与画布相反。
    fun map(point: Offset): Offset {
        val x = point.x - page.height / 2f
        val y = point.y - page.width / 2f
        return if (rotation > 0) Offset(center.x + y, center.y - x) else Offset(center.x - y, center.y + x)
    }
    val a = map(window.topLeft)
    val b = map(window.bottomRight)
    return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
}
