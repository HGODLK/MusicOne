package com.musicone.playerstyle

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.musicone.LyricLineMotionStyle
import com.musicone.LyricWordBindings

/** 基础元素之外的元素类型。 */
internal val MSCS_EXTENDED_TYPES = setOf("video", "image", "shape", "text", "group", "queueList", "viewport",
    "quality", "audioInfo", "previous", "next", "playMode", "clock", "volume", MSCS_STACK)
internal val MSCS_EXTENDED_BACKGROUNDS = setOf("cover", "video")
internal val MSCS_EXTENDED_SETTINGS = setOf("color", "image")

/** 宿主提供的状态；lyrics 可由作者的操作切换，其余跟随播放。 */
internal val MSCS_HOST_STATES = listOf("playing", "paused", "favorite", "idle", "lyrics")

/** 后来补上的宿主状态：应用深色、正在拖进度、这首歌有歌词、挖孔、调音量、显示偏好与自然过渡。清单自己声明了同名开关时以清单为准。 */
internal val MSCS_HOST_FLAGS = listOf("dark", "seeking", "synced", "cutout", "volumeChanging") + MSCS_HOST_PREFS.keys + MSCS_AUTOMIX_FLAGS

/** 手势字段名与含义一一对应。 */
internal enum class MscsGesture(val field: String) {
    TAP("tap"), DOUBLE_TAP("doubleTap"), LONG_PRESS("longPress"), SWIPE_LEFT("swipeLeft"), SWIPE_RIGHT("swipeRight"),
    SWIPE_UP("swipeUp"), SWIPE_DOWN("swipeDown")
}

/** 不带参数的操作。 */
internal val MSCS_PLAIN_ACTIONS = setOf("none", "menu", "lyricOffset", "playPause", "previous", "next", "favorite",
    "queue", "playMode", "quality", "settings", "dismiss", "selection:next", "selection:previous",
    "selection:play", "volume:up", "volume:down", "haptic:tick", "haptic:light", "haptic:select",
    "haptic:confirm", "haptic:edge")
/** 冒号后面跟状态名的操作。 */
internal val MSCS_STATE_ACTIONS = setOf("toggle", "on", "off")

internal data class MscsAction(val name: String, val state: String? = null, val seekMs: Long = 0L)

internal enum class MscsProperty(val field: String, val rest: Float) {
    ROTATE("rotate", 0f), SCALE("scale", 1f), SCALE_X("scaleX", 1f), SCALE_Y("scaleY", 1f),
    X("x", 0f), Y("y", 0f), OPACITY("opacity", 1f),
    THUMB_ALPHA("thumbOpacity", 1f), THUMB_X("thumbX", 0f), THUMB_Y("thumbY", 0f),
    THUMB_SCALE("thumbScale", 1f), RAIL_ALPHA("trackOpacity", 1f), PLAYED_ALPHA("playedOpacity", 1f),
    ROTATE_X("rotateX", 0f), ROTATE_Y("rotateY", 0f);
    companion object { fun of(name: String?) = entries.firstOrNull { it.field == name } }
}

internal enum class MscsCurve(val field: String) {
    SMOOTH("smooth"), LINEAR("linear"), EASE_IN("easeIn"), EASE_OUT("easeOut"), EASE_IN_OUT("easeInOut"),
    OVERSHOOT("overshoot"), SPRING("spring");
    companion object { fun of(name: String?) = entries.firstOrNull { it.field == name } }
}

/** 动画的一次性触发时机；其余 when 取值都是状态，成立期间播放。 */
internal val MSCS_MOTION_EVENTS = setOf("track", "tap", "shown", "lyric")
internal val MSCS_STOP_MODES = setOf("hold", "reset")

/** 弹簧的硬度与阻尼；没写的一项沿用宿主在那个场合的取值。 */
internal data class MscsSpring(val stiffness: Float?, val damping: Float?)

internal data class MscsTiming(val durationMs: Int, val delayMs: Int, val curve: MscsCurve,
    /** 写了硬度或阻尼时用真实弹簧，时长和曲线不再起作用。 */
    val spring: MscsSpring? = null, val bezier: List<Float>? = null) {
    val easing = bezier?.let { androidx.compose.animation.core.CubicBezierEasing(it[0], it[1], it[2], it[3]) }
        ?: curve.easing()
}

internal data class MscsKeyframe(val at: Float, val value: Float)

/** 换歌以后怎么重新动起来：等新歌出声再过 [delayMs]，用 [rampMs] 从静止加到原速。 */
internal data class MscsTrackStart(val delayMs: Int, val rampMs: Int)
internal val MSCS_TRACK_START_FIELDS = listOf("trackDelay", "trackRamp")
/** 换歌那一刻布局、取色和封面都在更新，跟着播放转的元素由宿主错开，作者不必知道这件事。 */
internal val MSCS_DEFAULT_TRACK_START = MscsTrackStart(150, 300)

/** 没写时只兜底跟着播放一直转圈的动画；其余循环照旧不停。写了就按作者的，都写 0 是换歌也不停。 */
internal fun mscsTrackStart(trigger: String, property: MscsProperty, looping: Boolean, alternate: Boolean,
    delayMs: Int?, rampMs: Int?): MscsTrackStart? = when {
    !looping -> null
    delayMs != null || rampMs != null -> MscsTrackStart(delayMs ?: 0, rampMs ?: 0).takeIf { it.delayMs > 0 || it.rampMs > 0 }
    property == MscsProperty.ROTATE && !alternate && "playing" in trigger.split('+').map(String::trim) -> MSCS_DEFAULT_TRACK_START
    else -> null
}

internal data class MscsMotionSpec(val trigger: String, val property: MscsProperty, val keyframes: List<MscsKeyframe>,
    val timing: MscsTiming,
    /** 0 表示一直循环。 */
    val repeat: Int, val alternate: Boolean, val resetOnStop: Boolean,
    /** 停在半路以后，这个条件成立时再回到原样，例如从圆形唱片变回方形封面。 */
    val resetWhen: String? = null,
    /** 为空时换歌不停，一直循环着；见 [mscsTrackStart]。 */
    val trackStart: MscsTrackStart? = null,
    /** 为 true 时自然过渡切歌不重新触发换歌等待/缓启，直接续转。 */
    val automixContinue: Boolean = false) {
    val spins get() = property == MscsProperty.ROTATE && repeat == 0
}

/** 把宿主实时数据接到属性上。 */
internal data class MscsBindSpec(val property: MscsProperty, val source: String, val from: Float, val to: Float,
    val expression: MscsExpression? = null, val curve: com.musicone.LyricBindCurve? = null)

internal enum class MscsFit { COVER, CONTAIN, FILL }
internal enum class MscsShapeKind { RECT, CIRCLE, LINE, RING }
internal enum class MscsGradientKind { LINEAR, RADIAL, SWEEP }

internal data class MscsGradient(val kind: MscsGradientKind, val colors: List<Color>, val stops: List<Float>?, val angle: Float)

/** 元素四边按比例渐隐。 */
internal data class MscsFade(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal data class MscsShadow(val radiusDp: Float, val color: Color, val dxDp: Float, val dyDp: Float)

internal data class MscsIcons(val normal: String?, val active: String?, val shuffle: String?, val repeatOne: String?)

/** 封面一侧最多露出几张。 */
internal const val MSCS_MAX_COVER_NEIGHBORS = 5

internal enum class MscsTrackTransition { FADE, SLIDE, FLIP, SCALE, NONE }

internal data class MscsCoverSpec(val transition: MscsTrackTransition, /** 没写时由宿主的切歌动效决定。 */ val transitionMs: Int?, val swipe: Boolean,
    val neighborScale: Float, val neighborOpacity: Float, val gapDp: Float,
    /** 停稳时前后各露出几张。 */
    val before: Int = 1, val after: Int = 1,
    /** 为 true 时自然过渡期间按 AutoMix 听感曲线同步推进切歌画面；手动切歌照旧。 */
    val automix: Boolean = false,
    /** 为 false 时旁边的封面只在切歌途中出现，停稳后完全不画，转屏时也不会从屏幕外带进来。 */
    val atRest: Boolean = true)

internal data class MscsRingSpec(val startAngle: Float, val sweepAngle: Float,
    /** 为 false 时只显示，点击和拖动都留给下面的元素。 */
    val touch: Boolean = true)

/** 竖向进度条：默认从下往上填充；inverted 为 true 时从上往下填充。 */
internal data class MscsVerticalProgressSpec(val touch: Boolean = true, val inverted: Boolean = false)

internal data class MscsQueueSpec(val count: Int, val fromCurrent: Boolean, val horizontal: Boolean,
    val itemWidthDp: Float?, val itemHeightDp: Float, val gapDp: Float,
    val selectable: Boolean = false, val highlight: Color? = null, val arrangement: String = "vertical",
    val all: Boolean = false, val previous: Boolean = false, val columns: Int = 2)

internal data class MscsElementExtras(
    val rotate: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val pivot: Offset = Offset(.5f, .5f),
    val shadow: MscsShadow? = null,
    val borderDp: Float = 0f,
    val borderColor: Color? = null,
    val fade: MscsFade? = null,
    val mask: String? = null,
    val font: String? = null,
    val tint: Color? = null,
    val asset: String? = null,
    val fit: MscsFit = MscsFit.COVER,
    val shape: MscsShapeKind = MscsShapeKind.RECT,
    val gradient: MscsGradient? = null,
    val text: String? = null,
    val maxLines: Int = 1,
    val marquee: Boolean = true,
    val icons: MscsIcons? = null,
    val ring: MscsRingSpec? = null,
    val verticalProgress: MscsVerticalProgressSpec? = null,
    /** 进度条／音量条是否响应触摸；`touch: false` 时只显示。 */
    val touch: Boolean = true,
    /** 分组是否按外形裁剪子元素；默认为 true，设为 false 时允许子元素溢出边界。 */
    val clip: Boolean = true,
    /** 歌词元素的通用逐字属性绑定列表。 */
    val lyricStage: com.musicone.StageStyle? = null,
    val textGlow: List<com.musicone.InkGlow> = emptyList(),
    val wordBinds: LyricWordBindings = LyricWordBindings.None,
    /** 歌词自动换句时逐行的延迟与弹簧；为空沿用经典滚动。 */
    val lineMotion: LyricLineMotionStyle? = null,
    val thumb: String? = null,
    val thumbDp: Float = 16f,
    val thumbOpacity: Float = 1f,
    val trackOpacity: Float = 1f,
    val playedOpacity: Float = 1f,
    val cover: MscsCoverSpec? = null,
    val queue: MscsQueueSpec? = null,
    val viewport: MscsViewportSpec? = null,
    val interaction: MscsInteraction? = null,
    val drawing: List<MscsPaint> = emptyList(),
    val gestures: Map<MscsGesture, List<MscsAction>> = emptyMap(),
    val drag: MscsDragSpec? = null,
    val entrance: String = "auto",
    val preview: MscsPreview? = null,
    val motions: List<MscsMotionSpec> = emptyList(),
    val binds: List<MscsBindSpec> = emptyList(),
    /** 此刻生效的状态条件，以及每个条件自己的过渡时间。 */
    val activeStates: List<String> = emptyList(),
    val timings: Map<String, MscsTiming> = emptyMap(),
    val presence: MscsTiming? = null,
    /** 离开某个状态时另写的过渡；没写就与进入相同。 */
    val leaves: Map<String, MscsTiming> = emptyMap(),
    /** 控制显隐的那个状态条件。 */
    val presenceWhen: String? = null,
    val children: List<MscsElementSpec> = emptyList(),
    /** 歌词和队列在各个状态里用过的高度；按最高的那个排好，开合时只动外面的窗口。 */
    val extents: List<MscsExtent> = emptyList(),
    /** 写了 states 才为各项外观建立过渡动画。 */
    val stateful: Boolean = false,
    /** 会旋转、缩放或带动画：转屏时整个元素一起转，不再把内部各部分拆开。 */
    val moving: Boolean = false,
    /** 固定手机物理方向：角度与尺寸按物理屏幕计算，转屏时只做物理平移。 */
    val fixedOrientation: Boolean = false,
) {
    val moves get() = motions.isNotEmpty() || binds.isNotEmpty()
    val transformed get() = rotate != 0f || scaleX != 1f || scaleY != 1f
    companion object { val None = MscsElementExtras() }
}

/** 作者声明的页面开关；lyrics 也可以在这里改默认值。 */
internal data class MscsStateDefinition(val key: String, val default: Boolean, val remember: Boolean)

/** 解析操作写法；不认识的返回 null。 */
internal fun parseMscsAction(raw: String): MscsAction? {
    val text = raw.trim()
    if (text in MSCS_NAV_ACTIONS || (text.startsWith("push:") || text.startsWith("event:")) && text.substringAfter(':').matches(MscsName))
        return MscsAction(text)
    if (text.startsWith("run:") && text.substringAfter(':').matches(MscsName)) return MscsAction(text)
    if (text in MSCS_PLAIN_ACTIONS) return MscsAction(text)
    val name = text.substringBefore(':', "")
    val argument = text.substringAfter(':', "").trim()
    return when {
        name in MSCS_STATE_ACTIONS && argument.isNotEmpty() -> MscsAction(name, state = argument)
        name == "seek" -> argument.removePrefix("+").toDoubleOrNull()?.takeIf { it.isFinite() && it != 0.0 && it in -600.0..600.0 }
            ?.let { MscsAction(name, seekMs = (it * 1000).toLong()) }
        else -> null
    }
}

/** 条件写法 `paused+lyrics`、`!favorite`：全部成立才算成立。 */
internal fun mscsConditionTerms(condition: String): List<String> = condition.split('+').map { it.trim() }

internal fun mscsConditionHolds(condition: String, active: Set<String>): Boolean = mscsConditionTerms(condition).all {
    if (it.startsWith("!")) it.substring(1) !in active else it in active
}

/** 条件越多越具体，覆盖在后；同样具体时按播放、收藏、自定义、闲置、歌词的顺序叠加。 */
internal val MSCS_CONDITION_ORDER: Comparator<String> = compareBy({ mscsConditionTerms(it).size }, { condition ->
    mscsConditionTerms(condition).maxOf { term ->
        when (term.removePrefix("!")) { "playing", "paused" -> 0; "favorite" -> 1; "idle" -> 3; "lyrics" -> 4; else -> 2 }
    }
}, { it })
