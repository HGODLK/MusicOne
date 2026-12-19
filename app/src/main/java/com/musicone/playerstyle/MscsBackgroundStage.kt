package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import com.musicone.PHONE_PLAYER_TURN_STIFFNESS
import com.musicone.musicSpring
import com.musicone.phoneCustomPlayerChildSize

/** 决定两个背景能否当成同一层：纯色与流动背景没有朝向，渐变和图片转向后要换一层。 */
internal data class MscsBackgroundIdentity(val type: MscsBackgroundType?, val asset: String?, val rotation: Int)

internal fun mscsBaseColor(declared: Color?) = (declared ?: Color.Black).copy(alpha = 1f)

internal fun mscsBackgroundIdentity(spec: MscsBackgroundSpec?, rotation: Int) = MscsBackgroundIdentity(
    spec?.type, spec?.asset?.takeIf { spec.type == MscsBackgroundType.IMAGE || spec.type == MscsBackgroundType.VIDEO },
    if (spec?.type == MscsBackgroundType.GRADIENT || spec?.type == MscsBackgroundType.IMAGE ||
        spec?.type == MscsBackgroundType.VIDEO || spec?.type == MscsBackgroundType.COVER) rotation else 0)

/** 完全盖住下层时，下层不必跟着变淡，渐变途中不会透出底下的页面。 */
internal fun MscsBackgroundSpec?.coversPage(): Boolean = this != null && opacity >= 1f && when (type) {
    MscsBackgroundType.FLOW -> true
    MscsBackgroundType.SOLID -> color?.alpha == 1f
    MscsBackgroundType.GRADIENT -> color?.alpha == 1f && (endColor ?: color).alpha == 1f
    // 封面背景自带铺满的底色，转屏时不会透出下面的层；带透明的图片仍要作者写明底色。
    MscsBackgroundType.COVER -> covers()
    MscsBackgroundType.VIDEO -> color?.alpha == 1f
    MscsBackgroundType.IMAGE -> color?.alpha == 1f || asset == MSCS_COVER_ASSET && covers()
}

/** 缩小或斜过来以后盖不满整页。 */
private fun MscsBackgroundSpec.covers(): Boolean = color?.alpha == 1f || extras == null ||
    extras.rotate == 0f && extras.scaleX >= 1f && extras.scaleY >= 1f

private class MscsBackgroundLayer(val identity: MscsBackgroundIdentity, var spec: MscsBackgroundSpec?, initial: Float) {
    val alpha = Animatable(initial)
}

/** 转屏时新背景在旧背景上淡入，连续翻转也从当前画面接着变；同一层内只平滑过渡颜色。 */
@Composable
internal fun MscsBackgroundStage(spec: MscsBackgroundSpec?, rotation: Int, assets: Map<String, ByteArray>,
    cache: MscsRenderImageCache, context: PlayerPageContext, modifier: Modifier, env: MscsEnvironment? = null) {
    val identity = mscsBackgroundIdentity(spec, rotation)
    val layers = remember { mutableStateListOf<MscsBackgroundLayer>() }
    val current = remember(identity) {
        MscsBackgroundLayer(identity, spec, if (layers.isEmpty()) 1f else 0f).also { layers += it }
    }
    current.spec = spec
    LaunchedEffect(current) {
        if (layers.size > 1 && context.transition.progress > 0f) current.alpha.animateTo(1f, musicSpring(PHONE_PLAYER_TURN_STIFFNESS, .002f))
        else current.alpha.snapTo(1f)
        layers.removeRange(0, layers.indexOf(current).coerceAtLeast(0))
    }
    // 半透明的层按权重相加，途中总浓度不变；直接叠着淡入淡出时，中间会透出底色闪一下。
    val adding = layers.size > 1 && layers.any { it.spec != null && !it.spec.coversPage() }
    Box(if (adding) modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen } else modifier) {
        layers.forEachIndexed { index, layer ->
            key(layer) {
                val above = layers.getOrNull(index + 1)
                MscsPhysicalFrame(layer.identity.rotation, rotation, Modifier.graphicsLayer {
                    if (adding && index > 0 && !layer.spec.coversPage()) blendMode = BlendMode.Plus
                    val own = if (index == 0 && above == null) 1f else layer.alpha.value
                    alpha = if (above == null || above.spec.coversPage()) own else own * (1f - above.alpha.value)
                }) {
                    val shown = if (layer === current) spec else layer.spec
                    if (shown?.extras != null && env != null) MscsExtendedBackground(shown, env, Modifier.fillMaxSize())
                    else MscsBackground(shown, assets, cache, context, Modifier.fillMaxSize())
                }
            }
        }
    }
}

/** 一层背景此刻的底色，供绘制阶段读取；没有声明颜色时为空。 */
internal class MscsBackgroundInk(private val start: State<Color>?, private val end: State<Color>?) {
    fun DrawScope.paint() {
        val first = start?.value ?: return
        val last = end?.value
        if (last == null) drawRect(first) else drawRect(Brush.verticalGradient(listOf(first, last)))
    }
}

@Composable
internal fun rememberMscsBackgroundInk(spec: MscsBackgroundSpec): MscsBackgroundInk {
    val start = spec.color?.let { rememberMscsColor(it) }
    val end = spec.endColor?.let { rememberMscsColor(it) }
    return remember(start, end) { MscsBackgroundInk(start, end) }
}

internal fun Modifier.mscsBackgroundInk(ink: MscsBackgroundInk): Modifier = drawBehind { with(ink) { paint() } }

/** 在已经转向的画布里，按另一个朝向铺满同一个物理窗口。 */
@Composable
private fun MscsPhysicalFrame(frameRotation: Int, hostRotation: Int, modifier: Modifier,
    content: @Composable () -> Unit) {
    Layout(content = { Box(Modifier.fillMaxSize()) { content() } }, modifier = modifier.fillMaxSize()) { children, limits ->
        val swapped = (frameRotation != 0) != (hostRotation != 0)
        val size = phoneCustomPlayerChildSize(limits.maxWidth, limits.maxHeight, if (swapped) 90 else 0)
        val child = children.single().measure(Constraints.fixed(size.width, size.height))
        layout(limits.maxWidth, limits.maxHeight) {
            child.placeWithLayer((limits.maxWidth - child.width) / 2, (limits.maxHeight - child.height) / 2) {
                rotationZ = (frameRotation - hostRotation).toFloat()
            }
        }
    }
}
