package com.musicone.sourceintegration

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musicone.LocalPhonePlayerRotation
import com.musicone.LyricRowAlign
import com.musicone.LyricStyleOverride
import com.musicone.MusicTrack
import com.musicone.PageMotion
import com.musicone.PhoneTurnElement
import com.musicone.PlayerLayoutMode
import com.musicone.PlayerQualityMenuState
import com.musicone.lyricReadingAnchorDp
import com.musicone.lyricStyledAnchorDp
import com.musicone.lyricTypographyForWidth
import com.musicone.styled

internal enum class HostElementAlign(val fraction: Float) { LEFT(0f), CENTER(.5f), RIGHT(1f) }

/** 数据播放器给宿主元素的外观；全部为空即经典样式。播放键只读取颜色。 */
@Immutable
internal data class HostElementStyle(
    val fontSize: Float? = null,
    val fontWeight: Int? = null,
    val lineHeight: Float? = null,
    val letterSpacing: Float? = null,
    val vertical: Boolean = false,
    val align: HostElementAlign? = null,
    val color: Color? = null,
    val activeColor: Color? = null,
    val iconSize: Float? = null,
    val background: Color? = null,
    val corner: Float? = null,
    val circle: Boolean = false,
    val thickness: Float? = null,
    val trackColor: Color? = null,
    val lyrics: LyricStyleOverride? = null,
    val fontFamily: FontFamily? = null,
    val textShadow: Shadow? = null,
    val marquee: Boolean = true,
    /** 封面与底板的外形；为空时按 circle 与 corner 决定。 */
    val shape: Shape? = null,
    val icons: HostElementIcons? = null,
    /** 换色途中进度条此刻的颜色，在绘制时读取；为空时用上面的固定颜色。 */
    val liveColor: State<Color>? = null,
    val liveTrackColor: State<Color>? = null,
    /** 写了 states 的进度条在上报状态切换时平滑过渡的粗细与滑块大小（dp）。 */
    val liveThickness: State<Float>? = null,
    val liveThumbSize: State<Float>? = null,
    /** 进度拖到两端继续拉时轨道轻微弹性拉伸，松手回弹；默认关闭。 */
    val overscroll: com.musicone.PlayerOverscrollStyle? = null,
) {
    companion object { val None = HostElementStyle() }
}

/** 圆角正在变化的外形：在图层或绘制阶段用 [now] 取此刻的样子，不必逐帧重组。 */
internal interface HostLiveShape : Shape {
    fun now(): Shape
}

internal enum class HostIconSlot { NORMAL, ACTIVE, SHUFFLE, REPEAT_ONE, THUMB }

/** 数据播放器自带的按钮图案；没有提供某个状态的图案时返回空，由宿主画原来的图标。 */
internal interface HostElementIcons {
    val thumbSize: Dp
    fun of(slot: HostIconSlot): (@Composable (Modifier) -> Unit)?
}

/** 元素显示的不是正在播放的歌时（如队列里的一行），由外层指明是哪一首。 */
@Immutable
internal data class HostElementTrack(val track: MusicTrack, val position: Int, val thumbnail: Boolean = false)
internal val LocalHostElementTrack = staticCompositionLocalOf<HostElementTrack?> { null }

/** 音质菜单由页面宿主统一弹出，横屏时跟随画面方向；为空时音质按钮自己弹出下拉菜单。 */
internal val LocalSourcePlayerQualityMenu = staticCompositionLocalOf<PlayerQualityMenuState?> { null }

internal val LocalHostElementStyle = staticCompositionLocalOf { HostElementStyle.None }
/** 参与逐元素转屏的键；音源自建页不提供，组件保持原样。 */
internal val LocalHostElementTurnKey = staticCompositionLocalOf<String?> { null }
/** 数据播放器把宿主开合进度交给进度条，入场与经典一致。 */
internal val LocalHostElementMotion = staticCompositionLocalOf<PageMotion?> { null }

/** 各元素里的播放键共用一个键，独立播放键与播控行里的播放键能互相接续。 */
internal const val HOST_PLAY_TURN_KEY = "mscs/play"

@Composable
internal fun HostTurnElement(part: String?, uniformScale: Boolean = true, scaleContent: Boolean = true,
    pivotForSize: ((Size) -> Offset)? = null, physicalLock: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val key = LocalHostElementTurnKey.current
    if (key == null) androidx.compose.foundation.layout.Box(propagateMinConstraints = true, content = content)
    else PhoneTurnElement(if (part == null || part == HOST_PLAY_TURN_KEY) part ?: key else "$key/$part",
        physicalRotation = LocalPhonePlayerRotation.current, pivotForSize = pivotForSize,
        nativeDrawing = if (part == null || part == HOST_PLAY_TURN_KEY) LocalHostElementCarried.current else null,
        scaleContent = scaleContent, uniformScale = uniformScale, physicalLock = physicalLock, content = content)
}

/** 按钮颜色与底板；播放键只套用颜色。 */
@Composable
internal fun HostButtonInk(style: HostElementStyle, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides (style.color ?: LocalContentColor.current), content = content)
}

internal fun Modifier.hostButtonPlate(style: HostElementStyle): Modifier = style.background?.let {
    background(it, style.shape ?: style.corner?.let { corner -> RoundedCornerShape(corner.dp) } ?: CircleShape)
} ?: this

/** 优先画播放器自带的图案，没有时画宿主图标。 */
@Composable
internal fun HostIcon(style: HostElementStyle, modifier: Modifier, slot: HostIconSlot = HostIconSlot.NORMAL,
    fallback: @Composable (Modifier) -> Unit) {
    val own = style.icons?.of(slot)
    if (own != null) own(modifier) else fallback(modifier)
}

internal fun HostElementStyle.icon(default: Dp): Dp = iconSize?.dp ?: default

/** 正在唱的那句在歌词区域里的位置，作为转屏飞行的轴心。 */
internal fun hostLyricsPivot(size: Size, density: Density, mode: PlayerLayoutMode, style: LyricStyleOverride?): Offset {
    val height = size.height.coerceAtLeast(1f)
    val row = lyricTypographyForWidth(mode, size.width / density.density).styled(style).estimatedRowHeightDp
    val heightDp = height / density.density
    val focus = (lyricStyledAnchorDp(heightDp, row, style) { lyricReadingAnchorDp(heightDp, null, density, row) } + row / 2f) * density.density
    return Offset((style?.align ?: LyricRowAlign.LEFT).pivotFraction(0f), (focus / height).coerceIn(0f, 1f))
}

/** 行高优先采用作者显式倍率，否则按原样式比例跟随字号。 */
internal fun TextStyle.styled(style: HostElementStyle): TextStyle {
    val resolvedFontSize = style.fontSize?.sp ?: fontSize
    val resolvedLineHeight = when {
        style.lineHeight != null -> (resolvedFontSize.value * style.lineHeight).sp
        style.fontSize != null -> (style.fontSize * lineHeight.value / fontSize.value).sp
        else -> lineHeight
    }
    return copy(
        fontSize = resolvedFontSize,
        lineHeight = resolvedLineHeight,
        letterSpacing = style.letterSpacing?.sp ?: letterSpacing,
        fontWeight = style.fontWeight?.let(::FontWeight) ?: fontWeight,
        fontFamily = style.fontFamily ?: fontFamily,
        shadow = style.textShadow ?: shadow,
    )
}

/**
 * 开合期间控件保持原色，只在按下那一刻判断能否操作；不可操作时吞掉整次手势，
 * 已经开始的下拉等手势不受影响。
 */
internal fun Modifier.hostInputGate(interactive: Boolean): Modifier = composed {
    val latest by rememberUpdatedState(interactive)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (latest) return@awaitEachGesture
            down.consume()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
