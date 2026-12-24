package com.musicone.playerstyle
import com.musicone.playerpage.*

import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.musicone.ExperiencePreferences
import com.musicone.PlayerFavoriteColor
import com.musicone.sourceintegration.HostElementIcons
import com.musicone.sourceintegration.HostIconSlot
import com.musicone.sourceintegration.LocalHostElementSelfClip
import com.musicone.sourceintegration.LocalHostElementStyle
import kotlin.math.roundToInt

internal fun MscsFit.scale() = when (this) {
    MscsFit.COVER -> ContentScale.Crop
    MscsFit.CONTAIN -> ContentScale.Fit
    MscsFit.FILL -> ContentScale.FillBounds
}

/** 包内图片、用户选的图片，或用 @cover 引用当前封面；tint 把图案整体染成一种颜色。 */
@Composable
internal fun MscsImage(ref: String?, fit: MscsFit, tint: Color?, env: MscsEnvironment, modifier: Modifier) {
    val style = LocalHostElementStyle.current
    if (ref == null) { Box(modifier); return }
    if (ref == MSCS_COVER_ASSET) {
        // 与封面元素同一套加载和切歌淡变，只是默认不带圆角。
        CompositionLocalProvider(LocalHostElementStyle provides style.copy(corner = style.corner ?: 0f),
            LocalHostElementSelfClip provides false) {
            (env.context as PlayerPageComponentsAccess).components.Element("artwork", modifier)
        }
        return
    }
    val natural = env.assets.imageSize(ref)
    val shape = style.shape ?: if (style.circle) CircleShape else style.corner?.let { RoundedCornerShape(it.dp) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val filter = tint?.let { ColorFilter.tint(it) }
    Box(modifier.naturalAspect(natural).onSizeChanged { size = it }.then(if (shape == null) Modifier else Modifier.clip(shape))) {
        if (size == IntSize.Zero) return@Box
        val animated by produceState<AnimatedImageDrawable?>(null, ref, size) { value = env.assets.animated(ref, size.width, size.height) }
        val drawable = animated
        if (drawable != null && Build.VERSION.SDK_INT >= 28) MscsAnimatedImage(drawable, fit, filter, env)
        else env.assets.image(ref, size.width, size.height)?.let {
            Image(it, null, Modifier.fillMaxSize(), contentScale = fit.scale(), colorFilter = filter)
        }
    }
}

/** 只写了一边尺寸时按图片比例补出另一边。 */
private fun Modifier.naturalAspect(natural: Pair<Int, Int>?): Modifier = layout { measurable, limits ->
    val ratio = natural?.let { it.first.toFloat() / it.second.coerceAtLeast(1) } ?: 1f
    val width = when {
        limits.hasFixedWidth -> limits.maxWidth
        limits.hasFixedHeight -> (limits.maxHeight * ratio).roundToInt()
        else -> natural?.first ?: 0
    }.coerceIn(limits.minWidth, limits.maxWidth)
    val height = if (limits.hasFixedHeight) limits.maxHeight
        else (width / ratio).roundToInt().coerceIn(limits.minHeight, limits.maxHeight)
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.place(0, 0) }
}

/** 页面收起或开了“减少动态效果”时停在当前帧。 */
@RequiresApi(28)
@Composable
private fun MscsAnimatedImage(drawable: AnimatedImageDrawable, fit: MscsFit, filter: ColorFilter?, env: MscsEnvironment) {
    var frame by remember(drawable) { mutableIntStateOf(0) }
    val pageVisible by remember(env) { androidx.compose.runtime.derivedStateOf { env.visible } }
    val running = pageVisible && !ExperiencePreferences.options.reduceMotion
    DisposableEffect(drawable, running) {
        val handler = Handler(Looper.getMainLooper())
        drawable.callback = object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) { frame++ }
            override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) { handler.postAtTime(what, who, at) }
            override fun unscheduleDrawable(who: Drawable, what: Runnable) = handler.removeCallbacks(what, who)
        }
        if (running) drawable.start() else drawable.stop()
        onDispose { drawable.stop(); drawable.callback = null; handler.removeCallbacksAndMessages(drawable) }
    }
    Canvas(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape)) {
        frame
        val source = Size(drawable.intrinsicWidth.toFloat().coerceAtLeast(1f), drawable.intrinsicHeight.toFloat().coerceAtLeast(1f))
        val scale = fit.scale().computeScaleFactor(source, size)
        val width = source.width * scale.scaleX
        val height = source.height * scale.scaleY
        val left = ((size.width - width) / 2f).roundToInt()
        val top = ((size.height - height) / 2f).roundToInt()
        drawIntoCanvas { canvas ->
            drawable.setBounds(left, top, left + width.roundToInt(), top + height.roundToInt())
            drawable.colorFilter = filter?.let { mscsNativeFilter(it) }
            drawable.draw(canvas.nativeCanvas)
        }
    }
}

private fun mscsNativeFilter(filter: ColorFilter): android.graphics.ColorFilter =
    with(androidx.compose.ui.graphics.Paint().apply { colorFilter = filter }) { requireNotNull(asFrameworkPaint().colorFilter) }

/** 按钮图案：没提供已收藏图案时用常态图案换成强调色；播放模式缺哪种就由宿主画哪种。 */
internal class MscsElementIcons(private val extras: MscsElementExtras, private val env: MscsEnvironment,
    private val motion: MscsMotionValues, private val thumbAlpha: androidx.compose.runtime.State<Float>?) : HostElementIcons {
    override val thumbSize: Dp get() = extras.thumbDp.dp

    override fun of(slot: HostIconSlot): (@Composable (Modifier) -> Unit)? {
        val icons = extras.icons
        return when (slot) {
            HostIconSlot.NORMAL -> draw(icons?.normal, extras.tint)
            HostIconSlot.ACTIVE -> draw(icons?.active, extras.tint.takeIf { icons?.normal == null })
                ?: icons?.normal?.let { ref -> { modifier -> Draw(ref, LocalHostElementStyle.current.activeColor ?: PlayerFavoriteColor, modifier) } }
            HostIconSlot.SHUFFLE -> draw(icons?.shuffle, extras.tint)
            HostIconSlot.REPEAT_ONE -> draw(icons?.repeatOne, extras.tint)
            HostIconSlot.THUMB -> draw(extras.thumb, extras.tint)?.let { icon ->
                if (motion.empty && !extras.stateful && extras.thumbOpacity == 1f) icon else { modifier ->
                    icon(modifier.graphicsLayer {
                        alpha = ((thumbAlpha?.value ?: 1f) * motion.of(MscsProperty.THUMB_ALPHA)).coerceIn(0f, 1f)
                        translationX = motion.of(MscsProperty.THUMB_X).dp.toPx()
                        translationY = motion.of(MscsProperty.THUMB_Y).dp.toPx()
                        scaleX = motion.of(MscsProperty.THUMB_SCALE)
                        scaleY = scaleX
                    })
                }
            }
        }
    }

    private fun draw(ref: String?, tint: Color?): (@Composable (Modifier) -> Unit)? =
        if (ref == null) null else ({ modifier -> Draw(ref, tint, modifier) })

    /** 图案本身不套按钮的圆角和底板。 */
    @Composable
    private fun Draw(ref: String, tint: Color?, modifier: Modifier) {
        CompositionLocalProvider(LocalHostElementStyle provides com.musicone.sourceintegration.HostElementStyle.None) {
            MscsImage(ref, MscsFit.CONTAIN, tint, env, modifier)
        }
    }
}
