package com.musicone.playerstyle
import com.musicone.playerpage.*

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/** 包生命周期内缓存已解码背景图，旋转切换形态时同一资源不重复解码造成闪白。 */
internal class MscsRenderImageCache {
    private class Entry(val source: ByteArray, val image: ImageBitmap?)

    private val entries = HashMap<String, Entry>()

    /** 后台预热与页面共用，同一张图只解一次。 */
    @Synchronized
    fun image(asset: String?, bytes: ByteArray?): ImageBitmap? {
        if (bytes == null) return null
        val key = asset?.takeIf { it.isNotBlank() }
            ?: "bytes:${bytes.size}:${System.identityHashCode(bytes)}"
        val cached = entries[key]
        if (cached != null && cached.source === bytes) return cached.image
        val decoded = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { it.prepareToDraw() }?.asImageBitmap()
        }.getOrNull()
        entries[key] = Entry(bytes, decoded)
        return decoded
    }

    @Synchronized
    fun trim() = entries.clear()
}

/**
 * 渲染布局背景：solid/gradient 直接绘制，image 从包内资源解码并等比铺满，
 * flow 优先复用宿主公开的流动封面 Backdrop，旧宿主不支持时退回布局声明色。
 */
@Composable
internal fun MscsBackground(
    spec: MscsBackgroundSpec?,
    assets: Map<String, ByteArray>,
    cache: MscsRenderImageCache,
    context: PlayerPageContext,
    modifier: Modifier = Modifier,
) {
    if (spec == null) return
    val visualModifier = modifier.mscsVisualEffect(spec.opacity, spec.blurDp)
    when (spec.type) {
        MscsBackgroundType.FLOW -> {
            val backdrop = context.backdropOrNull()
            if (backdrop != null) {
                backdrop.Backdrop(visualModifier)
            } else {
                MscsColorBackdrop(spec, visualModifier)
            }
        }
        MscsBackgroundType.SOLID, MscsBackgroundType.GRADIENT -> MscsColorBackdrop(spec, visualModifier)
        // 封面和视频背景由 MscsExtendedBackground 绘制
        MscsBackgroundType.COVER, MscsBackgroundType.VIDEO -> Unit
        MscsBackgroundType.IMAGE -> {
            val bytes = spec.asset?.let { assets[it] }
            val image = remember(spec.asset, bytes) { cache.image(spec.asset, bytes) }
            Box(visualModifier) {
                // 先铺颜色兜底，资源缺失或图片损坏时页面仍保持可读背景。
                MscsColorBackdrop(spec, Modifier.fillMaxSize())
                if (image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
    }
}

@Composable
private fun MscsColorBackdrop(spec: MscsBackgroundSpec, modifier: Modifier) {
    Box(modifier.mscsBackgroundInk(rememberMscsBackgroundInk(spec)))
}

/** 背景透明度与模糊统一走图层参数，避免每个分支重复处理。 */
private fun Modifier.mscsVisualEffect(opacity: Float, blurDp: Float): Modifier {
    var result = this
    val alpha = opacity.coerceIn(0f, 1f)
    if (alpha < 1f) {
        result = result.graphicsLayer { this.alpha = alpha }
    }
    val radius = blurDp.coerceIn(0f, MSCS_MAX_BLUR_DP.toFloat())
    if (radius > 0f && !com.musicone.ExperiencePreferences.options.disableBlur) {
        result = result.blur(radius.dp)
    }
    return result
}
