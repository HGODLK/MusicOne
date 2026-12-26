package com.musicone

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign

internal enum class LyricRowAlign(val text: TextAlign, val horizontal: Alignment.Horizontal) {
    LEFT(TextAlign.Left, Alignment.Start),
    CENTER(TextAlign.Center, Alignment.CenterHorizontally),
    RIGHT(TextAlign.Right, Alignment.End);

    /** 缩放原点落在文字对齐的那一侧，edge 是正文到图层边缘的距离占比。 */
    fun pivotFraction(edge: Float): Float = when (this) {
        LEFT -> edge
        CENTER -> .5f
        RIGHT -> 1f - edge
    }
}

/** 逐字动效可驱动的词段图层属性，直接写词段 GraphicsLayer，零重录零重组。 */
internal enum class LyricWordProperty(val field: String) {
    X("x"), Y("y"), SCALE("scale"), SCALE_X("scaleX"), SCALE_Y("scaleY"), ROTATE("rotate"), OPACITY("opacity"),
    /** 辉光半径（dp）。 */
    GLOW("glow");
    companion object { fun of(name: String?) = entries.firstOrNull { it.field == name } }
}

/** 逐字动效数据源：active 为唱到中段最强的 0→1→0，progress 为 0→1 进度，duration 为这个词唱多少毫秒。 */
internal enum class LyricWordSignal(val field: String) {
    ACTIVE("@word.active"), PROGRESS("@word.progress"), DURATION("@word.duration"),
    ELAPSED("@word.elapsed"), REMAINING("@word.remaining");
    companion object { fun of(name: String?) = entries.firstOrNull { it.field == name } }
}

/** 词段属性绑定：由播放页包自由声明逐字位移、缩放、旋转或不透明度。 */
@Immutable
internal data class LyricWordBind(
    val property: LyricWordProperty,
    val source: LyricWordSignal,
    val curve: LyricBindCurve,
)

/** 数据播放器对歌词外观的覆盖；字段为空时沿用经典样式，经典播放页不提供本对象。 */
@Immutable
internal data class LyricStyleOverride(
    val fontSize: Float? = null,
    /** 行高倍数，相对字号。 */
    val lineHeight: Float? = null,
    val spacingDp: Float? = null,
    val fontWeight: Int? = null,
    val align: LyricRowAlign? = null,
    /** 还没唱到的颜色；当前高亮色由 LocalContentColor 决定。 */
    val unplayedColor: Color? = null,
    val translation: Boolean? = null,
    val fontFamily: FontFamily? = null,
    /** 正在唱的那句停在歌词区域里的位置，0 为顶部、1 为底部。 */
    val position: Float? = null,
    /** 当前句相对其余句的放大倍数。 */
    val activeScale: Float? = null,
    /** 只显示当前句前后这么多句；0 为全部。 */
    val lines: Int = 0,
    /** 离当前句越远越模糊。 */
    val farBlur: Boolean = false,
    val translationSp: Float? = null,
    val translationColor: Color? = null,
    /** 离当前句最远的句子保留的不透明度；为空时按经典的远近淡化。 */
    val farOpacity: Float? = null,
    /** 正在唱的那一句字重；为空时沿用 fontWeight。 */
    val activeFontWeight: Int? = null,
    /** 已经唱过的颜色；为空时与当前高亮色一致。 */
    val playedColor: Color? = null,
    /** 通用逐字属性绑定列表，由播放页包声明，宿主只负责将逐字进度直接映射到词段图层。 */
    val words: LyricWordEffects = LyricWordEffects.None,
    /** 自动换句时逐行的延迟与弹簧；为空时沿用经典滚动。 */
    val lineMotion: LyricLineMotionStyle? = null,
) {
    /** 只显示几句时，多出来的那句留给下文。 */
    fun shows(distance: Int): Boolean = lines <= 0 || distance in -((lines - 1) / 2)..lines / 2
}

/** 没写字重时用的默认值：默认播放页为 Bold，播放器主题保持 Medium，不跟着默认页变。 */
internal val LocalLyricDefaultWeight = staticCompositionLocalOf { MusicOneTextStyles.lyricActive.fontWeight ?: FontWeight.Bold }

internal val LocalLyricStyleOverride = staticCompositionLocalOf<LyricStyleOverride?> { null }

/** 歌词默认行距。 */
internal const val LYRIC_ROW_SPACING_DP = 18f

/** 指定字号时仍叠加用户在设置里选的歌词大小，翻译只跟随一半变化，避免小字过大或过小。 */
internal fun LyricTypography.styled(style: LyricStyleOverride?,
    userSize: LyricFontSize = ExperiencePreferences.options.lyricFontSize): LyricTypography {
    if (style == null || style.fontSize == null && style.lineHeight == null && style.translationSp == null &&
        style.activeScale == null) return this
    val base = style.fontSize?.let { it * userSize.scale } ?: activeSp
    val secondary = style.translationSp?.let { it * userSize.secondaryScale / translationSp } ?: (1f + (base / activeSp - 1f) / 2f)
    // 整列按放大后的字号排版，其余句再缩回去，当前句变大时不会重新折行。
    val active = base * (style.activeScale ?: 1f)
    val factor = active / activeSp
    return copy(
        activeSp = active,
        activeLineSp = style.lineHeight?.let { active * it } ?: (activeLineSp * factor),
        translationSp = translationSp * secondary,
        translationLineSp = translationLineSp * secondary,
        upcomingSp = upcomingSp * factor,
    )
}

/** 样式指定了停靠位置时按整句中心对齐，没指定时沿用经典的三分之一处。 */
internal fun lyricStyledAnchorDp(heightDp: Float, rowHeightDp: Float, style: LyricStyleOverride?, default: () -> Float): Float =
    style?.position?.let { (heightDp * it - rowHeightDp / 2f).coerceIn(0f, (heightDp - rowHeightDp).coerceAtLeast(0f)) } ?: default()

/** 用户选了仅原文时不强制显示翻译；样式只能进一步隐藏翻译。 */
internal fun lyricStyledLines(lines: List<TimedLyric>, content: LyricDisplayContent,
    translation: Boolean?): List<TimedLyric> {
    val shown = lyricDisplayLines(lines, content)
    return if (translation != false) shown
        else shown.map { if (it.translation == null) it else it.copy(translation = null) }
}

/** 从右向左的歌词保持右对齐，只有明确居中时才改。 */
internal fun lyricRowAlign(rightToLeft: Boolean, requested: LyricRowAlign?): LyricRowAlign = when {
    requested == LyricRowAlign.CENTER -> LyricRowAlign.CENTER
    rightToLeft -> LyricRowAlign.RIGHT
    else -> requested ?: LyricRowAlign.LEFT
}

/** 把经典的远近淡化压缩到指定下限以内：当前句不变，越远越淡的次序也不变。 */
internal fun lyricRaisedOpacity(opacity: Float, floor: Float?): Float = if (floor == null) opacity
    else floor + (1f - floor) * ((opacity - LYRIC_FAR_OPACITY) / (1f - LYRIC_FAR_OPACITY)).coerceIn(0f, 1f)

/**
 * 整行此刻的颜色：未唱 → 当前高亮 → 唱过。progress 是唱到这句的进度，past 是离开这句的进度。
 * 返回空表示与文字底色一致，不需要着色；停稳后颜色仍与底色不同时必须一直着色。
 */
internal fun lyricLineTint(ink: Color, unplayed: Color?, played: Color?, progress: Float, past: Float): Color? {
    val leaving = if (played == null) 0f else past.coerceIn(0f, 1f)
    if (leaving >= 1f) return played?.takeIf { it != ink }
    val sung = progress.coerceIn(0f, 1f)
    val color = if (unplayed == null || sung >= 1f) ink else lerp(unplayed, ink, sung)
    return (if (played != null && leaving > 0f) lerp(color, played, leaving) else color).takeIf { it != ink }
}

/** 整行颜色在图层属性上过渡，不重录文字；words 正在逐字着色时整行不再着色。 */
internal fun Modifier.lyricLineTint(ink: Color, unplayed: Color?, played: Color?, progress: () -> Float,
    past: () -> Float, suspended: () -> Boolean = { false }): Modifier =
    if (unplayed == null && played == null) this else graphicsLayer {
        transformOrigin = TransformOrigin.Center
        colorFilter = if (suspended()) null
            else lyricLineTint(ink, unplayed, played, progress(), past())?.let { ColorFilter.tint(it) }
    }
