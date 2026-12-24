package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.motionLerp
import com.musicone.stageGlow
import com.musicone.LocalStageInk
import com.musicone.StageInk
import com.musicone.StageStyle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.musicone.LocalMainSourcePlaylistSongMenu
import com.musicone.LocalPhonePlayerRotation
import com.musicone.LocalPhonePlayerTurn
import com.musicone.LyricStyleOverride
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.sourceintegration.HostLiveShape
import com.musicone.sourceintegration.HostTurnElement
import com.musicone.sourceintegration.LocalHostElementCarried
import com.musicone.sourceintegration.LocalHostElementCorner
import com.musicone.sourceintegration.LocalHostElementSelfClip
import com.musicone.sourceintegration.LocalHostLyricsTurnKey
import com.musicone.sourceintegration.LocalHostElementStyle
import com.musicone.sourceintegration.LocalHostElementTurnKey
import com.musicone.sourceintegration.hostInputGate
import com.musicone.musicSpring
import com.musicone.PHONE_PLAYER_TURN_STIFFNESS
import com.musicone.ExperiencePreferences
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.snap
import androidx.compose.animation.animateColorAsState
import com.musicone.sourceintegration.HostElementAlign

/** 本身就能操作的元素；其余元素没声明手势时不接触摸，不会挡住下面的东西。 */
private val MSCS_INTERACTIVE = setOf("controls", "playPause", "progress", "volume", "lyrics", "favorite", "queue", "menu", "settings",
    "quality", "previous", "next", "playMode", "queueList")
/** 阴影落在字形上，而不是外框上。 */
internal val MSCS_TEXT_TYPES = setOf("title", "artist", "time", "text", "quality", "audioInfo")

/** 静止外观；写了 states 的元素在状态之间平滑过渡，其余直接取值。 */
internal class MscsRest(val rotate: State<Float>, val scaleX: State<Float>, val scaleY: State<Float>,
    val opacity: State<Float>, val blurDp: State<Float>, val layer: Boolean = false)

@Composable
internal fun rememberMscsValue(value: Float, extras: MscsElementExtras, timing: MscsTiming?, always: Boolean = false,
    /** 角度、位移和缩放可以为负；粗细、圆角、模糊不行。 */
    signed: Boolean = false): State<Float> {
    if (!(extras.stateful || always) || extras.preview != null) return rememberUpdatedState(value)
    val moving = animateFloatAsState(value, mscsTransition(timing, .001f), label = "数据播放器状态过渡")
    // 作者调出来的弹簧会冲过头，粗细、模糊这些量不能跟着变成负数。
    return if (signed || !timing?.spring.bouncy) moving else remember(moving) { derivedStateOf { moving.value.coerceAtLeast(0f) } }
}

/** 元素本体：在宿主的开合、转屏结构里，多一层自己的旋转缩放、外观与手势。 */
@Composable
internal fun MscsExtendedNode(node: MscsStageNode, stage: MscsTurnStage, ink: Color, env: MscsEnvironment,
    components: PlayerPageComponents, separatePlay: Boolean, nested: Boolean) {
    val element = node.current
    val hand = element.spec.extras?.preview
    // 纯字号缩放、封面圆角阴影和歌词停靠位置都在放置/绘制期读取，不订阅进度。
    val handFace = if (hand != null && hand.recomposesFace) remember(hand) { derivedStateOf { hand.faceProgress } }.value
        else Float.NaN
    val spec = remember(element.spec, handFace) { mscsPreviewFace(element.spec, handFace) }
    val extras = requireNotNull(spec.extras)
    val context = env.context
    val timing = stage.timing(node.key)
    val live = node.departure == null && extras.preview?.changesVisibility != true
    val lyrics = spec.type == "lyrics"
    val type = if (separatePlay && spec.type == "controls") "controlSides" else spec.type
    val flies = element.shared != null && !nested
    // 整个元素只有一种颜色时按目标颜色画，换色途中由图层滤镜过渡，不逐帧重组。
    val favoriteState = remember(context) { derivedStateOf { context.favorite } }
    val favorite = spec.type == "favorite" && favoriteState.value
    val only = mscsOnlyColor(spec.type, spec.style, extras, ink, favorite)
    val taps = remember { mutableIntStateOf(0) }
    val motion = rememberMscsMotion(extras, env, taps)
    val rawStyle = rememberMscsElementStyle(spec, extras, env, timing, ink, only != null, motion)
    val artwork = spec.type == "artwork"
    // 单色文字与图片染色由图层滤镜按进度连续染色，代替逐档重组。
    val fadeColor = if (hand != null && hand.fadeColor) remember(hand) { derivedStateOf { hand.fadeColorAt() } } else null
    val thicknessLive = if (hand != null && hand.thicknessLive) remember(hand, stage, node.key) { derivedStateOf {
        val desired = hand.thicknessAt() ?: 1f
        val held = stage.hand(node.key)
        (desired / (held?.least(hand.motion) ?: 1f)).coerceAtLeast(.01f)
    } } else null
    val style = remember(rawStyle, fadeColor, thicknessLive) {
        var shown = rawStyle
        if (fadeColor != null) shown = shown.copy(color = Color.White)
        if (thicknessLive != null) shown = shown.copy(liveThickness = thicknessLive)
        shown
    }
    val outline = mscsOutline(spec.type, extras, style)
    // 普通封面的缩放已经折算进布局，这里只留镜像方向；能滑动的封面只缩放正在播的那张，所以留在图层里。
    val folded = artwork && extras.cover == null
    @Composable fun value(always: Boolean = false, signed: Boolean = false, of: (MscsElementSpec) -> Float): State<Float> =
        if (hand != null && !hand.changesVisibility && hand.off != null && hand.on != null && of(hand.off) != of(hand.on))
            remember(hand) { derivedStateOf { hand.mix(signed, of) } }
        else rememberMscsValue(of(spec), extras, timing, always, signed)
    val pageRotation = LocalPhonePlayerRotation.current
    val fixed = extras.fixedOrientation
    val rotate = value(signed = true) { it.extras!!.rotate }
    val rotateState = if (fixed) remember(rotate, pageRotation) {
        derivedStateOf { mscsFixedLocalAngle(rotate.value, pageRotation) }
    } else rememberMscsTurnAngle(rotate, extras.rotate, if (nested) null else LocalPhonePlayerTurn.current, node.turnKey)
    val rest = MscsRest(rotateState,
        value(signed = true) { if (folded) sign(it.extras!!.scaleX) else it.extras!!.scaleX },
        value(signed = true) { if (folded) sign(it.extras!!.scaleY) else it.extras!!.scaleY },
        value { it.opacity }, value { it.blurDp }, stage.turningTransform(node.key))
    val shadowSource: (() -> MscsShadow?)? = when {
        hand != null && artwork -> if (hand.off?.extras?.shadow != null || hand.on?.extras?.shadow != null)
            remember<() -> MscsShadow?>(hand) { { hand.shadowAt() } } else null
        else -> rememberMscsShadow(extras, timing, artwork)
    }
    // 不同布局、不同状态的描边粗细也连续变化，只在绘制阶段读取。
    val borderPossible = extras.borderDp > 0f || (hand?.off?.extras?.borderDp ?: 0f) > 0f ||
        (hand?.on?.extras?.borderDp ?: 0f) > 0f
    val border = if (!borderPossible) null
        else if (hand != null && !hand.changesVisibility) value { it.extras!!.borderDp }
        else if (hand != null) null else rememberMscsValue(extras.borderDp, extras, timing, artwork)
    val focusTarget = spec.style.lyrics?.position ?: MSCS_LYRIC_FOCUS
    val focus = value { it.style.lyrics?.position ?: MSCS_LYRIC_FOCUS }
    // 旁边的封面露多少，转屏和切换状态时都连续变化，不在第一帧跳到新布局的值。
    val beside = if (extras.cover == null || !artwork) null else {
        fun cover(of: MscsElementSpec) = of.extras?.cover ?: extras.cover
        val scale = value(true) { cover(it).neighborScale }
        val opacity = value(true) { cover(it).neighborOpacity }
        val gap = value(true, signed = true) { cover(it).gapDp }
        remember(scale, opacity, gap) { MscsCoverLook(scale, opacity, gap) }
    }
    // 飞向播放条的途中，自己加的旋转、缩放和阴影按开合进度一起归零。
    val presence: () -> Float = remember(flies, context) {
        if (flies) ({ context.transition.progress.coerceIn(0f, 1f) }) else ({ 1f }) }
    val selfClip = artwork || flies && (extras.moving || extras.shadow != null)
    val side = (spec.style.align ?: HostElementAlign.LEFT).fraction
    val stageInk = if (lyrics && (extras.lyricStage != null || extras.textGlow.isNotEmpty()))
        remember(extras.lyricStage, extras.textGlow, env.signals) {
            StageInk(extras.lyricStage ?: StageStyle(), extras.textGlow, env.signals::value)
        } else null
    val menu = LocalMainSourcePlaylistSongMenu.current.takeIf { MscsGesture.LONG_PRESS !in extras.gestures }
    CompositionLocalProvider(
        LocalContentColor provides (if (lyrics || only != null || spec.type in MSCS_INKLESS) ink else requireNotNull(animatedMscsColor(ink))),
        LocalHostElementStyle provides style,
        LocalHostElementTurnKey provides (if (nested) null else node.turnKey),
        LocalHostElementSelfClip provides selfClip,
        LocalStageInk provides stageInk,
        LocalMscsEnvironment provides env,
        LocalMainSourcePlaylistSongMenu provides menu,
    ) {
        val gestures = mscsGestureModifier(spec.type, extras, env) { taps.intValue++ }
        val turn = if (nested) null else LocalPhonePlayerTurn.current
        val shown = rememberUpdatedState(style.shape)
        val density = LocalDensity.current.density
        val face: @Composable () -> Unit = {
            // 飞行数据由外层的共享元素提供，必须在它里面读；在外面读到的永远是空，封面落到播放条时圆角会跳。
            val flying = LocalHostElementCorner.current
            val carried = LocalHostElementCarried.current
            // 转屏与跟手途中画面整体缩放了多少；圆角、描边、阴影按它折算，看到的大小始终准确。
            val turnScale = remember(turn, node.turnKey, carried, stage, hand) { {
                mscsTurnScale(turn, node.turnKey, carried) *
                    (hand?.let { stage.hand(node.key)?.least(it.motion) } ?: 1f) } }
            val corner: (() -> Float?)? = if (!artwork) flying else remember(flying, turn, turnScale, density, hand) { {
                val held = hand?.let { stage.hand(node.key) }
                flying?.invoke() ?: if (held != null && hand != null) {
                    val p = hand.progress
                    val offStyle = hand.off?.style
                    val onStyle = hand.on?.style
                    val single = if (hand.changesVisibility) onStyle ?: offStyle else null
                    val fromCorner = (single ?: offStyle)?.corner ?: 16f
                    val toCorner = (single ?: onStyle)?.corner ?: fromCorner
                    val fromRound = if ((single ?: offStyle)?.circle == true) 1f else 0f
                    val toRound = if ((single ?: onStyle)?.circle == true) 1f else 0f
                    val half = held.side / 2f
                    val scale = turnScale().coerceAtLeast(.01f)
                    motionLerp((motionLerp(fromCorner, toCorner, p) * density / scale).coerceIn(0f, half), half,
                        motionLerp(fromRound, toRound, p))
                } else if (turn?.isTurning != true) null else turn.layoutPose(node.turnKey)?.let { base ->
                        (shown.value.let { (it as? HostLiveShape)?.now() ?: it } as? MscsCornerShape)?.turningCorner(base.size.minDimension, turnScale(), density) }
            } }
            val faceBody: @Composable () -> Unit = {
                if (beside != null) MscsCover(requireNotNull(extras.cover), beside, env, presence, gestures, motion) { current, turn, slot ->
                    // 切走的封面平滑放下自己的缩放，新来的再慢慢套上。
                    val own = animateFloatAsState(if (current) 1f else 0f,
                        if (ExperiencePreferences.options.reduceMotion) snap() else musicSpring(PHONE_PLAYER_TURN_STIFFNESS, .001f),
                        label = "当前封面")
                    MscsFace(spec.type, extras, rest, motion, outline, env, presence, Modifier, slot, shadowSource, MscsCard(current, own, turn), border) {
                        components.Element("artwork", it)
                    }
                }
                else MscsFace(spec.type, extras, rest, motion, outline, env, presence, gestures, Modifier, shadowSource, border = border) {
                    if (lyrics) MscsLyricViewport(stage.lyricExtent(node.key),
                        { if (turn?.orientationChanging == true) focusTarget else focus.value },
                        side, turn, node.turnKey, extras.fade, presence, it) { inner -> components.Element(type, inner) }
                    else MscsElementContent(type, spec,
                        if (fadeColor != null && hand?.fadesImage == true) extras.copy(tint = Color.White) else extras,
                        env, components, ink, stage, it.mscsColorFade(only, favorite).mscsPreviewTint(fadeColor))
                }
            }
            CompositionLocalProvider(LocalHostElementCorner provides corner, LocalMscsTurnScale provides turnScale,
                content = faceBody)
        }
        val content: @Composable () -> Unit = {
            val parts = spec.type in MSCS_SELF_TURNING
            // 歌词连同外面的窗口一起飞：以正在唱的那句为轴，窗口再由旧大小变到新大小。
            if (lyrics) HostTurnElement(null, scaleContent = false, pivotForSize = { Offset(side, focusTarget) }, physicalLock = fixed) {
                CompositionLocalProvider(LocalHostElementTurnKey provides null,
                    LocalHostLyricsTurnKey provides (if (nested) null else node.turnKey), content = face)
            } else
            if (parts && !extras.moving && extras.ring == null && extras.verticalProgress == null) face()
            else HostTurnElement(null, uniformScale = spec.type !in MSCS_FREE_ASPECT, physicalLock = fixed) {
                if (parts) CompositionLocalProvider(LocalHostElementTurnKey provides null, content = face) else face()
            }
        }
        val ring = extras.ring?.takeIf { spec.type == "progress" || spec.type == "volume" }
        val verticalBar = extras.verticalProgress?.takeIf { spec.type == "progress" || spec.type == "volume" }
        // 只有环带接触摸：外形要套在最外面，里层再裁也挡不住外层先把触摸接走。
        val band = if (ring == null) Modifier else Modifier.graphicsLayer { shape = MscsRingTouchShape(density); clip = true }
        val touched = Modifier.mscsTouchZone(spec.type, env.router).mscsIdleGate(env, mscsWakesOnly(spec.type, spec.opacity, extras.activeStates))
        val stillTouch = ring?.touch == false || verticalBar?.touch == false || spec.type == "volume" && !extras.touch
        val gated = if (stillTouch) Modifier else band.then(touched).then(mscsContinuous(extras.interaction.takeIf { live }, env)).then(if (extras.interaction != null || spec.type in MSCS_INTERACTIVE || extras.gestures.isNotEmpty() || extras.drag != null || extras.cover?.swipe == true)
            Modifier.hostInputGate(live) else Modifier)
        val shared = element.shared
        if (shared != null && node.departure == null && !nested)
            context.SharedElement(shared, gated.sizeIn(minWidth = 1.dp, minHeight = 1.dp), content)
        else Box(if (nested) gated else gated.mscsElementReveal(context), propagateMinConstraints = true) {
            if (lyrics && extras.nativeEntrance())
                CompositionLocalProvider(LocalMscsLyricWindow provides MscsLyricWindow(node.departure != null, extras.preview) {
                    stage.retireLyrics(node)
                }, content = content)
            else content()
        }
    }
}

/** 自己不直接用前景色、或由里面的元素各自处理的类型。 */
private val MSCS_INKLESS = setOf("artwork", "video", "image", "group", "queueList", "progress", "volume")
private val MSCS_FREE_ASPECT = setOf("artwork", "video", "image", "shape", "progress", "volume")
private fun sign(value: Float) = if (value < 0f) -1f else 1f

@Composable
private fun rememberMscsElementStyle(spec: MscsElementSpec, extras: MscsElementExtras, env: MscsEnvironment,
    timing: MscsTiming?, ink: Color, tinted: Boolean, motion: MscsMotionValues): HostElementStyle {
    val base = spec.style
    val font = env.assets.font(extras.font)
    // 列表自己的停靠位置固定，作者写的位置由外面的窗口实现，切换状态时列表不用重新对齐。
    if (spec.type == "lyrics") return (base.lyrics ?: LyricStyleOverride()).let {
        base.copy(lyrics = it.copy(position = MSCS_LYRIC_FOCUS, fontFamily = font ?: it.fontFamily,
            words = it.words.copy(bindings = extras.wordBinds), lineMotion = extras.lineMotion)) }
    val density = LocalDensity.current
    val shadow = extras.shadow?.takeIf { spec.type in MSCS_TEXT_TYPES }?.let {
        with(density) { Shadow(it.color, Offset(it.dxDp.dp.toPx(), it.dyDp.dp.toPx()), it.radiusDp.dp.toPx()) } }
    val thumbAlpha = if (extras.thumb != null) rememberMscsValue(extras.thumbOpacity, extras, timing) else null
    val icons = remember(extras.icons, extras.thumb, extras.thumbDp, extras.tint, env, motion, thumbAlpha) {
        if (extras.icons == null && extras.thumb == null) null else MscsElementIcons(extras, env, motion, thumbAlpha) }
    // 方圆之间的变化也要连续，所以写了 states 的元素用同一个可插值的外形。
    // 封面即使没写 states，转屏换布局时圆角也可能不同。
    val artwork = spec.type == "artwork"
    val shape: Shape? = if (!extras.stateful && !artwork || spec.type in MSCS_TEXT_TYPES) null else {
        val preview = extras.preview
        val off = preview?.off
        val on = preview?.on
        val liveCorner = preview != null && off != null && on != null && !preview.changesVisibility &&
            (off.style.corner != on.style.corner || off.style.circle != on.style.circle)
        if (liveCorner && off != null && on != null && preview != null) {
            fun cornerOf(spec: MscsElementSpec) = spec.style.corner ?: if (artwork) 16f else 0f
            fun roundOf(spec: MscsElementSpec) =
                if (spec.style.circle || spec.style.corner == null && spec.type in MSCS_INTERACTIVE) 1f else 0f
            MscsLiveCornerShape(cornerOf(off), cornerOf(on), roundOf(off), roundOf(on)) { preview.progress }
        } else {
            val corner = rememberMscsValue(base.corner ?: if (artwork) 16f else 0f, extras, timing, artwork)
            val round = rememberMscsValue(if (base.circle || base.corner == null && spec.type in MSCS_INTERACTIVE) 1f else 0f, extras, timing, artwork)
            if (artwork) {
                // 封面子树大，圆角变化只在图层阶段取值，不逐帧重组。
                val plain = remember(corner, round) { derivedStateOf { corner.value <= 0f && round.value <= 0f } }
                val moving = remember(corner, round) { MscsMovingCornerShape(corner, round) }
                if (plain.value) null else moving
            }
            // 没有圆角的分组不裁剪，子元素可以探出去。
            else if (corner.value <= 0f && round.value <= 0f) null else MscsCornerShape(corner.value, round.value)
        }
    }
    val direct = extras.preview != null || tinted
    if (spec.type in setOf("progress", "volume") && extras.preview == null) {
        val stateful = extras.stateful
        val thicknessTarget = base.thickness ?: if (extras.verticalProgress != null) 3f else 5f
        val thickness = rememberMscsValue(thicknessTarget, extras, timing)
        val thumbSize = rememberMscsValue(extras.thumbDp, extras, timing)
        val played = rememberMscsProgressColor(base.color ?: ink.copy(alpha = .72f), stateful, timing)
        val rail = rememberMscsProgressColor(base.trackColor ?: ink.copy(alpha = .23f), stateful, timing)
        return base.copy(
            thickness = if (stateful) thicknessTarget else base.thickness,
            liveColor = mscsPartColor(played, extras.playedOpacity, MscsProperty.PLAYED_ALPHA, motion, extras, timing),
            liveTrackColor = mscsPartColor(rail, extras.trackOpacity, MscsProperty.RAIL_ALPHA, motion, extras, timing),
            liveThickness = thickness.takeIf { stateful },
            liveThumbSize = thumbSize.takeIf { stateful },
            fontFamily = font, shape = shape, icons = icons)
    }
    return base.copy(color = if (direct) base.color else animatedMscsColor(base.color),
        activeColor = if (direct) base.activeColor else animatedMscsColor(base.activeColor),
        background = if (direct) base.background else animatedMscsColor(base.background),
        trackColor = if (direct) base.trackColor else animatedMscsColor(base.trackColor),
        iconSize = base.iconSize?.let { rememberMscsValue(it, extras, timing).value },
        fontFamily = font, textShadow = shadow, marquee = extras.marquee, shape = shape, icons = icons)
}

/** 单色元素拖动时的连续染色：图层滤镜在绘制期读取目标色，不触发重组。 */
private fun Modifier.mscsPreviewTint(color: State<Color?>?): Modifier =
    if (color == null) this else graphicsLayer {
        val current = color.value ?: return@graphicsLayer
        colorFilter = ColorFilter.tint(current)
    }

/** 各类元素的内容；宿主已有的控件仍由宿主画。 */
@Composable
private fun MscsElementContent(type: String, spec: MscsElementSpec, extras: MscsElementExtras, env: MscsEnvironment,
    components: PlayerPageComponents, ink: Color, stage: MscsTurnStage, modifier: Modifier) {
    val filled = modifier.then(mscsElementContentModifier(spec)).let {
        if (type in MSCS_TEXT_TYPES && extras.textGlow.isNotEmpty()) it.stageGlow(extras.textGlow, env.signals::value)
        else it
    }
    when {
        type == "video" -> MscsVideo(extras.asset, extras.fit, env, filled)
        type == "image" -> MscsImage(extras.asset, extras.fit, extras.tint, env, filled)
        type == "shape" && extras.drawing.isNotEmpty() -> MscsDrawing(extras.drawing, env, filled, spec.id)
        type == "shape" -> MscsShape(extras, filled)
        type == "text" -> MscsText(extras, env, filled, spec.id)
        type == "group" -> CompositionLocalProvider(LocalPhonePlayerTurn provides null) {
            MscsGroup(extras.children, ink, env, components, stage.epochNow, filled, clipContent = extras.clip) }
        type == "viewport" && extras.viewport != null -> MscsViewport(extras.viewport, env, filled)
        type == "queueList" && extras.queue != null -> MscsQueueList(extras.queue, extras.children, ink, env, components, filled)
        type == "clock" -> MscsClock(filled)
        type == "progress" && extras.ring != null -> MscsRingProgress(extras.ring, env, filled)
        type == "progress" && extras.verticalProgress != null -> MscsVerticalProgress(extras.verticalProgress, env, filled)
        type == "volume" -> MscsVolume(extras, env, filled)
        else -> components.Element(type, filled)
    }
}

/** 阴影和其余外观一起过渡；一边有一边没有时淡入淡出，不突然出现。返回的取值在绘制时读取，不逐帧重组。 */
@Composable
private fun rememberMscsShadow(extras: MscsElementExtras, timing: MscsTiming?, always: Boolean): (() -> MscsShadow?)? {
    if (!extras.stateful && !always || extras.preview != null) return extras.shadow?.let { still -> remember(still) { { still } } }
    val last = remember { arrayOfNulls<MscsShadow>(1) }
    val target = extras.shadow ?: last[0]?.let { it.copy(color = it.color.copy(alpha = 0f)) } ?: return null
    if (extras.shadow != null) last[0] = extras.shadow
    val color = animateColorAsState(target.color, mscsTransition(timing), label = "数据播放器阴影")
    val radius = rememberMscsValue(target.radiusDp, extras, timing, always)
    val dx = rememberMscsValue(target.dxDp, extras, timing, always, signed = true)
    val dy = rememberMscsValue(target.dyDp, extras, timing, always, signed = true)
    val gone = remember(color) { derivedStateOf { color.value.alpha <= 0f } }
    if (extras.shadow == null && gone.value) return null
    return remember(color, radius, dx, dy) { { MscsShadow(radius.value, color.value, dx.value, dy.value) } }
}

/** 跟手途中此刻该有的圆角；圆形与圆角矩形之间也连续变化。 */
private fun mscsHandCorner(hand: MscsPreview): MscsCornerShape {
    val off = requireNotNull(hand.off ?: hand.on).style
    val on = requireNotNull(hand.on ?: hand.off).style
    return MscsCornerShape(motionLerp(off.corner ?: 16f, on.corner ?: 16f, hand.progress),
        motionLerp(if (off.circle) 1f else 0f, if (on.circle) 1f else 0f, hand.progress))
}

@Composable
private fun mscsPartColor(color: State<Color>, opacity: Float, property: MscsProperty,
    motion: MscsMotionValues, extras: MscsElementExtras, timing: MscsTiming?): State<Color> {
    if (opacity == 1f && !extras.stateful && motion.empty) return color
    val alpha = rememberMscsValue(opacity, extras, timing)
    return remember(color, motion, alpha, property) { derivedStateOf {
        val base = color.value
        base.copy(alpha = (base.alpha * alpha.value * motion.of(property)).coerceIn(0f, 1f))
    } }
}
