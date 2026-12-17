package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class MscsWarmImage(val ref: String, val width: Int, val height: Int)

/** 当前布局会画到的自带图片，以及估出来的显示大小；同一张图按最大的一处算。 */
internal fun mscsWarmImages(elements: List<MscsElementSpec>, backgrounds: List<MscsBackgroundSpec>,
    width: Float, height: Float, density: Float): List<MscsWarmImage> {
    val found = LinkedHashMap<String, MscsWarmImage>()
    fun add(ref: String?, w: Float, h: Float) {
        if (ref == null || ref == MSCS_COVER_ASSET) return
        val old = found[ref]
        found[ref] = MscsWarmImage(ref, maxOf(w.roundToInt(), old?.width ?: 1), maxOf(h.roundToInt(), old?.height ?: 1))
    }
    fun visit(spec: MscsElementSpec, parentWidth: Float, parentHeight: Float) {
        val extras = spec.extras ?: return
        val ownWidth = spec.widthDp?.times(density) ?: spec.widthFraction?.times(parentWidth)
        val ownHeight = spec.heightDp?.times(density) ?: spec.heightFraction?.times(parentHeight)
        val w = ownWidth ?: spec.aspect?.let { ownHeight?.times(it) }
        val h = ownHeight ?: spec.aspect?.let { ownWidth?.div(it) }
        // 只写了一边时按方形估，两边都没写就当铺满；估大了只是图更清楚。
        val boxWidth = w ?: h ?: parentWidth
        val boxHeight = h ?: w ?: parentHeight
        add(extras.asset, boxWidth, boxHeight)
        add(extras.mask, boxWidth, boxHeight)
        extras.icons?.let { icons -> listOf(icons.normal, icons.active, icons.shuffle, icons.repeatOne).forEach {
            add(it, w ?: h ?: (48f * density), h ?: w ?: (48f * density)) } }
        add(extras.thumb, extras.thumbDp * density, extras.thumbDp * density)
        extras.children.forEach { visit(it, boxWidth, boxHeight) }
    }
    backgrounds.forEach { add(it.asset, width, height) }
    elements.forEach { visit(it, width, height) }
    return found.values.toList()
}

/** 选中播放器以后就在后台解好当前布局的图片，不等页面展开、量出尺寸再解。 */
@Composable
internal fun MscsAssetWarmup(scene: MscsScene, pack: MscsPackage, form: String) {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    if (window.width <= 0 || window.height <= 0) return
    val images = remember(scene.elements, scene.backgrounds, window, density, form) {
        // 手机横屏由页面自己转，窗口仍是竖的。
        val turned = form.startsWith("phoneLandscape")
        val width = if (turned) maxOf(window.width, window.height) else window.width
        val height = if (turned) minOf(window.width, window.height) else window.height
        mscsWarmImages(scene.elements.map { it.spec }, scene.backgrounds, width.toFloat(), height.toFloat(), density)
    }
    LaunchedEffect(scene.runtime, scene.images, images) {
        val assets = scene.runtime?.assets
        images.forEach { image ->
            if (assets != null) assets.warm(image.ref, image.width, image.height)
            else withContext(Dispatchers.Default) { ensureActive(); scene.images.image(image.ref, pack.assets[image.ref]) }
        }
    }
}
