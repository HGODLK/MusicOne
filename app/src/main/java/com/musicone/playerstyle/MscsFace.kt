package com.musicone.playerstyle
import androidx.compose.ui.platform.testTag

import com.musicone.sourceintegration.hostFlightRadius
import com.musicone.sourceintegration.LocalHostElementStretch
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.musicone.ExperiencePreferences
import com.musicone.PhonePlayerTurn
import com.musicone.motionLerp
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.sourceintegration.LocalHostElementCorner
import kotlin.math.round
import kotlin.math.roundToInt
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.staticCompositionLocalOf
import com.musicone.sourceintegration.HostLiveShape

/** 滑动封面里的一张：是不是正在播的、套上自身旋转缩放的程度，以及离开正中后还没转正的角度。 */
internal class MscsCard(val current: Boolean, val own: State<Float>, val turn: () -> Float)

/** 固定圆角到正圆之间可以停在任意一处的外形。 */
internal data class MscsCornerShape(private val cornerDp: Float, private val round: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val half = size.minDimension / 2f
        val corner = (cornerDp * density.density).coerceIn(0f, half.coerceAtLeast(0f))
        return Outline.Rounded(RoundRect(Rect(0f, 0f, size.width, size.height),
            CornerRadius(motionLerp(corner, half, round.coerceIn(0f, 1f)))))
    }

    /** 转屏途中画面被整体缩放，圆角按倍数折算，看到的始终是写定的大小。 */
    fun turningCorner(side: Float, scale: Float, density: Float): Float {
        val half = side / 2f
        return motionLerp((cornerDp * density / scale.coerceAtLeast(.01f)).coerceIn(0f, half), half, round.coerceIn(0f, 1f))
    }
}

/**
 * 转屏途中元素整体放大缩小的倍数，平时为 1。描边、阴影、圆角和封面间距按它折算，
 * 看到的粗细始终是作者写的大小，不会一转就变粗变细。
 */
internal val LocalMscsTurnScale = staticCompositionLocalOf<() -> Float> { { 1f } }

/** 点按切换状态时圆角连续变化的封面外形；只在图层与绘制阶段取值。 */
internal class MscsMovingCornerShape(private val corner: State<Float>, private val round: State<Float>) : HostLiveShape {
    override fun now() = MscsCornerShape(corner.value, round.value)
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        now().createOutline(size, layoutDirection, density)
}

/** 圆角与正圆之间随拖动连续变化的实时外形；在绘制/图层阶段读取进度。 */
internal class MscsLiveCornerShape(private val fromCorner: Float, private val toCorner: Float,
    private val fromRound: Float, private val toRound: Float, private val progress: () -> Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val p = progress().coerceIn(0f, 1f)
        val half = size.minDimension / 2f
        val corner = (motionLerp(fromCorner, toCorner, p) * density.density).coerceIn(0f, half.coerceAtLeast(0f))
        return Outline.Rounded(RoundRect(Rect(0f, 0f, size.width, size.height),
            CornerRadius(motionLerp(corner, half, motionLerp(fromRound, toRound, p).coerceIn(0f, 1f)))))
    }
}



internal fun mscsTurnScale(turn: PhonePlayerTurn?, key: String, carried: (() -> Boolean)?): Float {
    if (turn == null || !turn.isTurning || carried?.invoke() == true) return 1f
    val base = turn.layoutPose(key) ?: return 1f
    return ((turn.currentPose(key) ?: return 1f).size.width / base.size.width.coerceAtLeast(1f)).coerceIn(.05f, 20f)
}

private class MscsFlightShape(private val radius: CornerRadius) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(Rect(0f, 0f, size.width, size.height), radius))
}

/** 阴影、描边与裁剪共用的外形，与元素自己画出来的边缘一致。 */
internal fun mscsOutline(type: String, extras: MscsElementExtras, style: HostElementStyle): Shape = when {
    type == "shape" && (extras.shape == MscsShapeKind.CIRCLE || extras.shape == MscsShapeKind.RING) -> CircleShape
    style.shape != null -> style.shape
    style.circle -> CircleShape
    style.corner != null -> RoundedCornerShape(style.corner.dp)
    type == "shape" && extras.shape == MscsShapeKind.LINE -> CircleShape
    type == "artwork" -> RoundedCornerShape(16.dp)
    type in setOf("favorite", "queue", "menu", "settings", "previous", "next", "playMode", "playPause") -> CircleShape
    else -> RectangleShape
}

/**
 * 元素的一张“脸”：由外到内是旋转缩放与手势、阴影、遮罩与渐隐、描边、内容。
 * slot 用于滑动封面：每一张各自带着同样的旋转和阴影。
 */
@Composable
internal fun MscsFace(type: String, extras: MscsElementExtras, rest: MscsRest, motion: MscsMotionValues, outline: Shape,
    env: MscsEnvironment, presence: () -> Float, gestures: Modifier, slot: Modifier,
    shadow: (() -> MscsShadow?)? = extras.shadow?.let { value -> { value } },
    card: MscsCard? = null, border: State<Float>? = null, content: @Composable (Modifier) -> Unit) {
    val turns = remember { floatArrayOf(Float.NaN) }
    val still = card == null && !extras.moving && !rest.layer && !extras.stateful &&
        rest.opacity.value >= 1f && rest.blurDp.value <= 0f
    val layer = if (still) slot else slot.graphicsLayer {
        if (shadow != null) compositingStrategy = CompositingStrategy.ModulateAlpha
        val amount = presence()
        val transformAmount = mscsFaceTransformAmount(amount)
        // 旁边的封面静止摆正；刚切走的那张只剩自己没转完的角度。
        val own = card?.own?.value ?: 1f
        val mine = card?.current != false
        val angle = (if (mine) rest.rotate.value + motion.of(MscsProperty.ROTATE) else 0f) + (card?.turn?.invoke() ?: 0f)
        // 转了很多圈的封面收起时只转回最近的一圈；途中仍在转也不会突然换方向。
        if (amount >= 1f) turns[0] = Float.NaN else if (turns[0].isNaN()) turns[0] = round(angle / 360f) * 360f
        rotationZ = if (amount >= 1f) angle else (angle - turns[0]) * transformAmount
        transformOrigin = TransformOrigin(extras.pivot.x, extras.pivot.y)
        rotationX = motion.of(MscsProperty.ROTATE_X) * transformAmount * own
        rotationY = motion.of(MscsProperty.ROTATE_Y) * transformAmount * own
        val scale = motion.of(MscsProperty.SCALE)
        scaleX = motionLerp(1f, rest.scaleX.value * scale * motion.of(MscsProperty.SCALE_X), transformAmount * own)
        scaleY = motionLerp(1f, rest.scaleY.value * scale * motion.of(MscsProperty.SCALE_Y), transformAmount * own)
        translationX = motion.of(MscsProperty.X).dp.toPx() * transformAmount * own
        translationY = motion.of(MscsProperty.Y).dp.toPx() * transformAmount * own
        alpha = motionLerp(1f, rest.opacity.value * motionLerp(1f, motion.of(MscsProperty.OPACITY), own), amount).coerceIn(0f, 1f)
        val blur = rest.blurDp.value.dp.toPx() * amount
        if (blur > 0f && Build.VERSION.SDK_INT >= 31 && !ExperiencePreferences.options.disableBlur)
            renderEffect = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL).asComposeRenderEffect()
    }
    Box(layer.then(gestures), propagateMinConstraints = true) {
        shadow?.takeIf { type !in MSCS_TEXT_TYPES && type != "lyrics" }?.let {
            MscsShadowLayer(type, extras, it, outline, env, presence, Modifier.matchParentSize())
        }
        // 单行歌名、歌手放不下时由跑马灯自己柔化两端，放得下就完整显示，不按作者写的比例一直淡着。
        val line = type == "title" || type == "artist" || type == "text" && extras.maxLines == 1
        val fade = when {
            // 歌词的渐隐跟着窗口走，由 MscsLyricViewport 画。
            type == "lyrics" -> null
            line -> extras.fade?.copy(left = 0f, right = 0f)?.takeIf { it.top > 0f || it.bottom > 0f }
            else -> extras.fade
        }
        val edged = mscsEdgeModifier(fade, extras.mask, env, presence).then(mscsBorderModifier(extras, outline, border, presence))
        if (LocalMscsFixedHost.current != null) {
            Box(Modifier.matchParentSize().testTag("mscs-visual-bounds"))
        }
        content(edged)
    }
}

/** 带透明度的图片按图案本身投影；其余按外形投影。飞向播放条时很快淡掉。 */
@Composable
private fun MscsShadowLayer(type: String, extras: MscsElementExtras, shadow: () -> MscsShadow?, outline: Shape,
    env: MscsEnvironment, presence: () -> Float, modifier: Modifier) {
    // 封面转屏、开合途中的圆角与画面一致，边上不会露出缝。
    val corner = LocalHostElementCorner.current.takeIf { type == "artwork" }
    val scale = LocalMscsTurnScale.current
    val stretch = LocalHostElementStretch.current
    val fading = modifier.graphicsLayer {
        // 默认半透明离屏层只保留元素框内的像素，外侧投影会在最后一帧突然出现。
        compositingStrategy = CompositingStrategy.ModulateAlpha
        alpha = mscsShadowAlpha(presence())
    }
    if (type == "image" && extras.asset != null && extras.asset != MSCS_COVER_ASSET && outline == RectangleShape &&
        Build.VERSION.SDK_INT >= 31) {
        val shown = shadow() ?: return
        MscsImage(extras.asset, extras.fit, shown.color, env, fading.graphicsLayer {
            translationX = shown.dxDp.dp.toPx()
            translationY = shown.dyDp.dp.toPx()
            val radius = (shown.radiusDp.dp.toPx() / 1.6f).coerceAtLeast(.1f)
            renderEffect = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL).asComposeRenderEffect()
        })
    } else if (Build.VERSION.SDK_INT >= 28) Box(fading.drawBehind {
        val shown = shadow() ?: return@drawBehind
        drawMscsShadow(corner?.invoke()?.let { MscsFlightShape(hostFlightRadius(it, stretch?.invoke())) } ?: outline,
            shown, 1f / scale())
    })
    else {
        // 较低系统版本的 dropShadow 只能按组合期数值生成，保留原有分档表现。
        val shown = shadow() ?: return
        Box(fading.dropShadow((outline as? HostLiveShape)?.now() ?: outline, Shadow(radius = shown.radiusDp.dp, color = shown.color,
            offset = DpOffset(shown.dxDp.dp, shown.dyDp.dp))))
    }
}

/**
 * 用画笔自带的投影画，大小每帧变化时不用反复生成模糊图片。
 * 只画外形以外的部分，内缩一像素避免边缘露出细缝。
 */
private fun DrawScope.drawMscsShadow(outline: Shape, shadow: MscsShadow, scale: Float, bounds: Size = size) {
    if (shadow.color.alpha <= 0f || bounds.minDimension <= 2f) return
    val path = Path().apply { addOutline(outline.createOutline(bounds, layoutDirection, this@drawMscsShadow)) }
    val inside = Path().apply {
        addOutline(outline.createOutline(Size(bounds.width - 2f, bounds.height - 2f), layoutDirection, this@drawMscsShadow))
        translate(androidx.compose.ui.geometry.Offset(1f, 1f))
    }
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        setShadowLayer((shadow.radiusDp.dp.toPx() * scale).coerceAtLeast(.5f), shadow.dxDp.dp.toPx() * scale,
            shadow.dyDp.dp.toPx() * scale, shadow.color.toArgb())
    }
    drawIntoCanvas {
        val canvas = it.nativeCanvas
        val saved = canvas.save()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            canvas.clipOutPath(inside.asAndroidPath())
        } else {
            // clipOutPath 需要 API 26，Android 6、7 用等价的 DIFFERENCE 裁剪。
            @Suppress("DEPRECATION")
            canvas.clipPath(inside.asAndroidPath(), android.graphics.Region.Op.DIFFERENCE)
        }
        // 外形本体挪到画面外会连投影一起挪走，所以照画，再由内容盖住边上那一像素。
        when (val shape = outline.createOutline(bounds, layoutDirection, this@drawMscsShadow)) {
            is Outline.Rectangle -> canvas.drawRect(0f, 0f, bounds.width, bounds.height, paint)
            is Outline.Rounded -> canvas.drawRoundRect(0f, 0f, bounds.width, bounds.height,
                shape.roundRect.topLeftCornerRadius.x, shape.roundRect.topLeftCornerRadius.y, paint)
            is Outline.Generic -> canvas.drawPath(path.asAndroidPath(), paint)
        }
        canvas.restoreToCount(saved)
    }
}

@Composable
private fun mscsBorderModifier(extras: MscsElementExtras, outline: Shape, border: State<Float>?, presence: () -> Float): Modifier {
    if (extras.borderDp <= 0f && border == null) return Modifier
    val scale = LocalMscsTurnScale.current
    val target = extras.borderColor ?: Color.White
    val live = if (extras.preview != null) null else rememberMscsColor(target)
    val corner = LocalHostElementCorner.current
    val stretch = LocalHostElementStretch.current
    return Modifier.drawWithContent {
        drawContent()
        val width = (border?.value ?: extras.borderDp).dp.toPx() / scale()
        if (width <= 0f) return@drawWithContent
        val flying = corner?.invoke()
        val color = live?.value ?: target
        val shape = if (flying == null) outline.createOutline(size, layoutDirection, this)
            else Outline.Rounded(RoundRect(Rect(0f, 0f, size.width, size.height), hostFlightRadius(flying, stretch?.invoke())))
        val path = Path().apply { addOutline(shape) }
        // 描在边缘以内，不改变元素占位。
        clipPath(path) { drawPath(path, color, alpha = color.alpha * presence().coerceIn(0f, 1f), style = Stroke(width * 2f)) }
    }
}

/** 四边渐隐与图片遮罩；飞行途中逐渐恢复成完整封面。 */
@Composable
private fun mscsEdgeModifier(fade: MscsFade?, shape: String?, env: MscsEnvironment, presence: () -> Float): Modifier {
    val mask = shape?.takeIf { it != MSCS_COVER_ASSET }
    if (fade == null && mask == null) return Modifier
    var size by remember { mutableStateOf(IntSize.Zero) }
    val image = if (mask == null || size == IntSize.Zero) null else env.assets.image(mask, size.width, size.height)
    return Modifier.onSizeChanged { size = it }
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val strength = presence().coerceIn(0f, 1f)
            if (fade != null) drawFade(fade, Color.Black.copy(alpha = 1f - strength))
            if (image != null) drawMask(image, 1f - strength)
        }
}

/** 元素自身旋转、缩放与偏移在落入迷你条的最后 12% 减速段前平滑收平，避免与外层共享缩放叠出末段漂移。 */
internal fun mscsFaceTransformAmount(presence: Float): Float {
    val t = ((presence.coerceIn(0f, 1f) - .12f) / .88f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun ContentDrawScope.drawFade(fade: MscsFade, edge: Color) {
    if (fade.left > 0f) drawRect(Brush.horizontalGradient(0f to edge, fade.left to Color.Black), blendMode = BlendMode.DstIn)
    if (fade.right > 0f) drawRect(Brush.horizontalGradient(1f - fade.right to Color.Black, 1f to edge), blendMode = BlendMode.DstIn)
    if (fade.top > 0f) drawRect(Brush.verticalGradient(0f to edge, fade.top to Color.Black), blendMode = BlendMode.DstIn)
    if (fade.bottom > 0f) drawRect(Brush.verticalGradient(1f - fade.bottom to Color.Black, 1f to edge), blendMode = BlendMode.DstIn)
}

private fun ContentDrawScope.drawMask(image: ImageBitmap, floor: Float) = drawIntoCanvas { canvas ->
    val bounds = Rect(0f, 0f, size.width, size.height)
    canvas.saveLayer(bounds, Paint().apply { blendMode = BlendMode.DstIn })
    if (floor > 0f) drawRect(Color.Black.copy(alpha = floor))
    drawImage(image, srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, image.height),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
    canvas.restore()
}
