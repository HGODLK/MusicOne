package com.musicone.playerstyle
import com.musicone.playerpage.*

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.musicone.ExperiencePreferences
import com.musicone.PlayerWarmupTrack
import com.musicone.ReadyArtworkCrossfade
import com.musicone.rememberPlayerArtwork
import com.musicone.rememberPlayerVisualTrack
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.sourceintegration.LocalHostElementStyle
import com.musicone.sourceintegration.collectPlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 背景的一层：多色渐变、封面、包内或用户图片、流动背景，可带缩放旋转和动画。 */
@Composable
internal fun MscsExtendedBackground(spec: MscsBackgroundSpec, env: MscsEnvironment, modifier: Modifier) {
    val extras = requireNotNull(spec.extras)
    val taps = remember { mutableIntStateOf(0) }
    val motion = rememberMscsMotion(extras, env, taps)
    val layer = if (!extras.transformed && !extras.moves && spec.opacity >= 1f) modifier else modifier.clipToBounds().graphicsLayer {
        rotationZ = extras.rotate + motion.of(MscsProperty.ROTATE)
        val scale = motion.of(MscsProperty.SCALE)
        scaleX = extras.scaleX * scale * motion.of(MscsProperty.SCALE_X)
        scaleY = extras.scaleY * scale * motion.of(MscsProperty.SCALE_Y)
        translationX = motion.of(MscsProperty.X).dp.toPx()
        translationY = motion.of(MscsProperty.Y).dp.toPx()
        alpha = (spec.opacity * motion.of(MscsProperty.OPACITY)).coerceIn(0f, 1f)
    }
    Box(layer) {
        if (extras.gradient == null && spec.type != MscsBackgroundType.FLOW && spec.color != null)
            Box(Modifier.fillMaxSize().mscsBackgroundInk(rememberMscsBackgroundInk(spec)))
        when (spec.type) {
            MscsBackgroundType.FLOW -> env.context.backdropOrNull()?.Backdrop(Modifier.fillMaxSize().softened(spec.blurDp))
            MscsBackgroundType.COVER -> MscsCoverBackdrop(spec.blurDp, env)
            MscsBackgroundType.VIDEO -> MscsVideo(spec.asset, MscsFit.COVER, env, Modifier.fillMaxSize().softened(spec.blurDp))
            MscsBackgroundType.IMAGE -> if (spec.asset == MSCS_COVER_ASSET) MscsCoverBackdrop(spec.blurDp, env)
                else CompositionLocalProvider(LocalHostElementStyle provides HostElementStyle.None) {
                    MscsImage(spec.asset, MscsFit.COVER, null, env, Modifier.fillMaxSize().softened(spec.blurDp))
                }
            MscsBackgroundType.SOLID, MscsBackgroundType.GRADIENT -> Unit
        }
        // 渐变放在最上面，图片背景也能顺手压暗一侧。
        extras.gradient?.let { gradient -> Box(Modifier.fillMaxSize().softened(spec.blurDp.takeIf { spec.type == MscsBackgroundType.GRADIENT } ?: 0f)
            .drawBehind { drawMscsGradient(gradient) }) }
    }
}

private fun Modifier.softened(blurDp: Float): Modifier =
    if (blurDp <= 0f || ExperiencePreferences.options.disableBlur) this else blur(blurDp.dp)

/** 只认放大倍数：方形封面横竖屏放大倍数相同，转屏直接用糊好的那张，不会先露出占位渐变。 */
private data class BlurredCoverKey(val artwork: Any, val width: Int, val height: Int, val blurPx: Int, val scale: Int)

/** 糊好的小图每张不到 256 KB，留着最近几张；重新打开播放页和切回上一首时直接用，不再现算。 */
private val blurredCovers = android.util.LruCache<BlurredCoverKey, ImageBitmap>(6)

/** 整屏模糊封面：在后台把缩小的封面糊好再放大，播放时不占用逐帧模糊，旧系统上效果也一样。 */
@Composable
private fun MscsCoverBackdrop(blurDp: Float, env: MscsEnvironment) {
    val track by env.playback.collectPlaybackState { it.currentTrack }
    // 与封面滑动同时换，不等正式换歌；否则渐变会和起播装载撞在一起。
    val visualTrack by rememberPlayerVisualTrack(track ?: PlayerWarmupTrack, env.playback.rapidTrackSwitch, env.playback.state)
    val frame by rememberPlayerArtwork(visualTrack)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    ReadyArtworkCrossfade(frame, 700, Modifier.fillMaxSize().onSizeChanged { size = it }, modulateAlpha = true, autoMixDriven = true) { current ->
        val bitmap = current.bitmap
        val fallback = listOf(Color(current.identity.start), Color(current.identity.end))
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(fallback))) {
            if (bitmap == null || size == IntSize.Zero) return@Box
            val key = BlurredCoverKey(current.identity, bitmap.width, bitmap.height, (blurDp * density).roundToInt(),
                (maxOf(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height) * 100f).roundToInt())
            val shown by produceState(if (blurDp <= 0f) bitmap.asImageBitmap() else blurredCovers[key], key, bitmap) {
                value = if (blurDp <= 0f) bitmap.asImageBitmap() else blurredCovers[key]
                    ?: withContext(Dispatchers.Default) { runCatching { blurredMscsCover(bitmap, blurDp * density, size) }.getOrNull() }
                        ?.also { blurredCovers.put(key, it) }
            }
            shown?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High) }
        }
    }
}

/** 模糊越大缩得越小，最后的半径始终只有几个像素。 */
private fun blurredMscsCover(source: Bitmap, blurPx: Float, size: IntSize): ImageBitmap {
    // 封面按长边铺满屏幕，模糊半径要换算到封面自己的像素。
    val perPixel = maxOf(size.width.toFloat() / source.width, size.height.toFloat() / source.height).coerceAtLeast(.01f)
    val radius = blurPx / perPixel
    val shrink = (radius / 4f).coerceAtLeast(1f)
    val width = (source.width / shrink).roundToInt().coerceIn(8, 256)
    val height = (source.height / shrink).roundToInt().coerceIn(8, 256)
    val readable = if (source.config == Bitmap.Config.ARGB_8888) source else source.copy(Bitmap.Config.ARGB_8888, false)
    val small = Bitmap.createScaledBitmap(readable, width, height, true)
    val pixels = IntArray(width * height)
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    blurMscsPixels(pixels, width, height, (radius * width / source.width).roundToInt().coerceIn(1, 24))
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** 三遍均值模糊，效果接近高斯；边缘用最外侧的像素补齐，不会变暗。 */
internal fun blurMscsPixels(pixels: IntArray, width: Int, height: Int, radius: Int) {
    val scratch = IntArray(pixels.size)
    repeat(3) {
        blurLines(pixels, scratch, width, height, radius)
        blurLines(scratch, pixels, height, width, radius)
    }
}

/** 横向模糊一遍并转置写出，连做两次就是横竖各一遍。 */
private fun blurLines(source: IntArray, target: IntArray, width: Int, height: Int, radius: Int) {
    val window = radius * 2 + 1
    for (y in 0 until height) {
        val row = y * width
        var r = 0; var g = 0; var b = 0
        for (offset in -radius..radius) {
            val color = source[row + offset.coerceIn(0, width - 1)]
            r += color shr 16 and 255; g += color shr 8 and 255; b += color and 255
        }
        for (x in 0 until width) {
            target[x * height + y] = (255 shl 24) or (r / window shl 16) or (g / window shl 8) or (b / window)
            val leaving = source[row + (x - radius).coerceIn(0, width - 1)]
            val entering = source[row + (x + radius + 1).coerceIn(0, width - 1)]
            r += (entering shr 16 and 255) - (leaving shr 16 and 255)
            g += (entering shr 8 and 255) - (leaving shr 8 and 255)
            b += (entering and 255) - (leaving and 255)
        }
    }
}
