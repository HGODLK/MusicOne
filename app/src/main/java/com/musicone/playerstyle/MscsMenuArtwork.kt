package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import com.musicone.playerpage.PlayerSharedElement
import com.musicone.sourceintegration.LocalHostElementStyle
import kotlin.math.roundToInt

internal val LocalMenuCover = compositionLocalOf<MscsElementSpec?> { null }

/** 把共享封面放到页面声明的 artworkSlot；落位完全由作品给出。 */
internal fun MscsElementSpec.menuPreview(viewportId: String, slot: MscsPaneRect) =
    copy(anchor = MscsAnchor.CENTER, relativeTo = viewportId,
        x = slot.x, y = slot.y, dxDp = 0f, dyDp = 0f, widthFraction = slot.width, heightFraction = slot.height,
        widthDp = null, heightDp = null, limits = null, aspect = 1f,
        extras = extras?.copy(gestures = emptyMap()))

/** 翻页预览只画图片，不注册第二个飞行目标。尺寸和开合目标使用同一套计算。 */
@Composable
internal fun MscsPageArtwork(env: MscsEnvironment, slot: MscsPaneRect) {
    val base = LocalMenuCover.current ?: return
    val cover = remember(base, slot) { base.menuPreview(base.relativeTo.orEmpty(), slot) }
    Layout(content = {
        CompositionLocalProvider(LocalHostElementStyle provides cover.style) {
            MscsImage(MSCS_COVER_ASSET, MscsFit.COVER, null, env, Modifier)
        }
    }) { children, bounds ->
        val w = bounds.maxWidth
        val h = bounds.maxHeight
        val size = mscsOwnSize(cover, w.toFloat(), h.toFloat(), w, h, density)
        val image = children.single().measure(Constraints.fixed(requireNotNull(size.width), requireNotNull(size.height)))
        layout(w, h) {
            image.place((w * cover.x - image.width / 2f).roundToInt(), (h * cover.y - image.height / 2f).roundToInt())
        }
    }
}

internal fun mscsPageCover(elements: List<MscsRenderElement>): MscsElementSpec? {
    val viewport = elements.firstOrNull { it.spec.extras?.viewport?.snapArtwork == true } ?: return null
    val cover = elements.firstOrNull { it.shared == PlayerSharedElement.ARTWORK } ?: return null
    if (cover.spec.relativeTo != viewport.spec.relativeTo || cover.spec.flow != null) return null
    return cover.spec
}

/** 把正在播放的封面移到视口的预览栏，保留开合动画使用的元素身份。 */
internal fun mscsMenuElements(elements: List<MscsRenderElement>, page: String?, interactive: Boolean = false): List<MscsRenderElement> {
    if (page == null) return elements
    val viewport = elements.firstOrNull {
        it.spec.extras?.viewport?.pages?.get(page)?.sharedArtwork == true
    } ?: return elements
    val slot = viewport.spec.extras?.viewport?.pages?.get(page)?.artworkSlot ?: return elements
    // 操作期间播放页封面留在菜单下方，开合期间才将共享节点放到右栏。
    if (interactive && viewport.spec.extras?.viewport?.snapArtwork == true) return elements
    val cover = elements.firstOrNull { it.shared == PlayerSharedElement.ARTWORK } ?: return elements
    val spec = cover.spec
    // 只允许同级自由布局，避免把父节点移入自己的子树。
    if (spec.relativeTo != viewport.spec.relativeTo || spec.flow != null) return elements
    val preview = spec.menuPreview(viewport.spec.id, slot)
    return elements.toMutableList().apply {
        remove(cover)
        add(indexOf(viewport) + 1, cover.copy(spec = preview))
    }
}
