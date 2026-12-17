package com.musicone.sourceintegration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import com.musicone.LocalPhonePlayerFlightRotation
import com.musicone.LocalPlayerSurfaceFlightFrame
import com.musicone.PageMotion
import com.musicone.PhonePlayerFlightGeometry
import com.musicone.PhonePlayerFlightRotation
import com.musicone.PlayerSurfaceFlightFrame
import com.musicone.phonePlayerFlightGeometry
import com.musicone.phonePlayerFlightRotate
import com.musicone.playerSurfaceFlightState
import kotlin.math.abs

/**
 * 自建页横屏开合的飞行状态：几何全部交给内置页同一套函数计算，这里只负责换算坐标。
 * 内置页的实例会随页面阶段复位，自建页单独持有一份。平板没有旋转画布，flight 为空。
 */
internal class SourcePlayerFlight(val motion: PageMotion, val rotation: Int,
    val flight: PhonePlayerFlightRotation?, val surface: State<PlayerSurfaceFlightFrame?>) {
    /** 转回竖屏的途中收起时，画面仍是斜的，同样按旋转轨迹飞行。 */
    val rotated get() = flight != null && (rotation != 0 || flight.handoffActive)

    /** 联动元素在物理窗口里的当前位置；竖屏与平板沿用直线飞行，返回 null。 */
    fun element(key: String, source: Rect, origin: Offset, size: Size): PhonePlayerFlightGeometry? =
        if (!rotated) null else phonePlayerFlightGeometry(motion, flight, rotation, key, source,
            sourcePlayerPhysicalBounds(origin, size, rotation), surface.value)

    /** 接管时元素相对静止布局的缩放，圆角要跟着一起换算。 */
    fun liveScale(key: String, size: Size): Float = flight?.targetPose(key)?.let {
        minOf(it.size.width / size.width.coerceAtLeast(.001f), it.size.height / size.height.coerceAtLeast(.001f))
    } ?: 1f

    /** 展开轮廓在宿主窗口里的位置，供画在页面之外的内容裁剪。 */
    fun physicalOutline(): PhonePlayerFlightGeometry? = if (!rotated) null else surface.value?.geometry?.let {
        it.copy(bounds = it.bounds.translate(-motion.hostBounds.left, -motion.hostBounds.top))
    }

    /** 展开轮廓换算到页面坐标；page 为页面自身尺寸。 */
    fun outline(page: Size): PhonePlayerFlightGeometry? =
        if (!rotated) null else surface.value?.let { sourcePlayerOutlineInPage(it.geometry, motion.hostBounds, page, rotation) }
}

@Composable
internal fun rememberSourcePlayerFlight(motion: PageMotion, rotation: Int, phone: Boolean): SourcePlayerFlight {
    val scope = rememberCoroutineScope()
    val flight = remember(scope, phone) { if (phone) PhonePlayerFlightRotation(scope) else null }
    return remember(motion, rotation, flight) {
        SourcePlayerFlight(motion, rotation, flight, playerSurfaceFlightState(motion, flight, rotation))
    }
}

/** 宿主画的玻璃与播放条附件直接复用内置页组件，几何从这里读取；包页面内容不提供，避免改变已有组件。 */
@Composable
internal fun SourcePlayerFlightScope(flight: SourcePlayerFlight, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPhonePlayerFlightRotation provides flight.flight,
        LocalPlayerSurfaceFlightFrame provides flight.surface, content = content)
}

/** 元素自身左上角的物理位置加页面方向，得到它在物理窗口里的外框。 */
internal fun sourcePlayerPhysicalBounds(origin: Offset, size: Size, rotation: Int): Rect = when (rotation) {
    90 -> Rect(origin.x - size.height, origin.y, origin.x, origin.y + size.width)
    -90 -> Rect(origin.x, origin.y - size.width, origin.x + size.height, origin.y)
    else -> Rect(origin, size)
}

internal fun sourcePlayerOutlineInPage(outline: PhonePlayerFlightGeometry, host: Rect, page: Size,
    rotation: Int): PhonePlayerFlightGeometry {
    val center = Offset(page.width / 2f, page.height / 2f) +
        phonePlayerFlightRotate(outline.bounds.center - host.center, Offset.Zero, -rotation.toFloat())
    return PhonePlayerFlightGeometry(Rect(center - Offset(outline.bounds.width / 2f, outline.bounds.height / 2f),
        outline.bounds.size), outline.rotation - rotation)
}

/**
 * 元素左上角在物理窗口（含宿主偏移）里的位置。音源包页面有独立的根，坐标里没有外层画布的旋转，需要补上；
 * 数据播放器直接画在宿主页面里，坐标已经带着旋转，不能再转一次。
 */
internal fun sourcePlayerPhysicalOrigin(coordinates: LayoutCoordinates, rootOffset: Offset, rotation: Int): Offset {
    var root = coordinates
    while (true) root = root.parentLayoutCoordinates ?: break
    val point = root.localPositionOf(coordinates, Offset.Zero)
    val axis = root.localPositionOf(coordinates, Offset(coordinates.size.width.coerceAtLeast(1).toFloat(), 0f)) - point
    return if (rotation == 0 || !sourcePlayerRootIsUpright(axis)) rootOffset + point
        else sourcePlayerSharedTargetOrigin(point, rootOffset, root.size, rotation)
}

/** 元素横轴仍水平，说明这个根没有记录外层旋转。 */
internal fun sourcePlayerRootIsUpright(axis: Offset): Boolean = abs(axis.y) <= abs(axis.x) * .01f && axis.x > 0f
