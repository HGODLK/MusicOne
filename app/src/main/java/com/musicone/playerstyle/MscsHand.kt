package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import com.musicone.motionLerp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 拖动开合期间画布只按两端固定约束测量，进度只在放置、图层和绘制阶段读取。
 * 需要随目标框重排内容的元素在内部小 Layout 里读取目标尺寸重测自己，不波及画布。
 */

/** 单行文字可见窗口：与旧算法逐帧按屏幕宽度和字号插值后再取整完全一致。 */
internal fun mscsLineHandWindow(aWidth: Float, bWidth: Float, fromRatio: Float, toRatio: Float,
    progress: Float, natural: Int): Int {
    val visible = if (aWidth == bWidth) aWidth else motionLerp(aWidth, bWidth, progress)
    val scale = when {
        fromRatio == toRatio -> fromRatio
        else -> motionLerp(fromRatio, toRatio, progress)
    }
    val local = if (scale > 0f) visible / scale else visible
    return mscsLineWindow(local, natural)
}

/** 单行文字两端里较宽的窗口，测量阶段只按它取一次固定约束；窗口宽度随进度单调变化，最大值必在端点。 */
internal fun mscsLineMeasureWindow(aWidth: Float, bWidth: Float, fromRatio: Float, toRatio: Float, natural: Int): Int {
    val first = mscsLineWindow(if (fromRatio > 0f) aWidth / fromRatio else aWidth, natural)
    val second = mscsLineWindow(if (toRatio > 0f) bWidth / toRatio else bWidth, natural)
    return maxOf(first, second)
}

/** 分组子元素按目标分组框重新求解后的位置与尺寸；固定 dp 的子元素尺寸不变，比例尺寸按目标框取整。 */
internal data class MscsChildLayout(val left: Float, val top: Float, val width: Float, val height: Float)

internal fun mscsGroupChildLayouts(specs: List<MscsElementSpec>, measured: List<Size>, targetWidth: Float,
    targetHeight: Float, density: Float): List<MscsChildLayout> {
    val base = MscsRect(0f, 0f, targetWidth, targetHeight)
    val result = arrayOfNulls<MscsChildLayout>(specs.size)
    val byId = HashMap<String, Int>()
    specs.forEachIndexed { index, spec -> if (spec.id !in byId) byId[spec.id] = index }
    for (pos in mscsDependencyOrder(specs)) {
        val spec = specs[pos]
        val fallback = measured.getOrElse(pos) { Size.Zero }
        val own = mscsOwnSize(spec, targetWidth, targetHeight, targetWidth.roundToInt(), targetHeight.roundToInt(), density)
        val w = own.width?.toFloat() ?: fallback.width
        val h = own.height?.toFloat() ?: fallback.height
        val parent = spec.relativeTo?.let(byId::get)
        val ref = parent?.let(result::get)?.let { MscsRect(it.left, it.top, it.left + it.width, it.top + it.height) } ?: base
        val slot = mscsElementRect(spec, MscsSize(w, h), ref, density)
        result[pos] = MscsChildLayout(slot.left, slot.top, w, h)
    }
    return result.map { it ?: MscsChildLayout(0f, 0f, 0f, 0f) }
}

/** 与旧算法一致的尺寸变化：两端尺寸插值（可含接管残差）后取整。 */
internal fun mscsHandDrawSize(fromWidth: Float, fromHeight: Float, toWidth: Float, toHeight: Float,
    progress: Float, residualWidth: Float = 0f, residualHeight: Float = 0f): Size = Size(
    (motionLerp(fromWidth, toWidth, progress) + residualWidth).roundToInt().coerceAtLeast(0).toFloat(),
    (motionLerp(fromHeight, toHeight, progress) + residualHeight).roundToInt().coerceAtLeast(0).toFloat())

/** 元素在拖动阶段的几何处理方式。 */
internal enum class MscsHandKind { NONE, ARTWORK, UNIFORM, SELF, GROUP }

/** 内部测量盒的用途：自己按目标尺寸重测内容，或给非等比分组重排子元素。 */
internal enum class MscsHandBoxMode { NONE, SELF, GROUP }

/** 拖动中某个元素当前该取的两端尺寸、固定测量尺寸与接管残差。 */
@Stable
internal class MscsHandBox {
    var mode by mutableStateOf(MscsHandBoxMode.NONE)
        private set
    var preview by mutableStateOf<MscsPreview?>(null)
        private set
    private var version by mutableIntStateOf(0)
    private var fromWidth = 0f
    private var fromHeight = 0f
    private var toWidth = 0f
    private var toHeight = 0f
    private var residual: (() -> Rect)? = null
    val active get() = mode != MscsHandBoxMode.NONE

    /** 画布测量时调用：不登记读取，避免测量自己读写同一状态后每帧被叫醒重测。 */
    fun reset() = Snapshot.withoutReadObservation {
        if (mode == MscsHandBoxMode.NONE && preview == null) return@withoutReadObservation
        mode = MscsHandBoxMode.NONE
        preview = null
        residual = null
        fromWidth = 0f
        fromHeight = 0f
        toWidth = 0f
        toHeight = 0f
        version++
    }

    fun set(preview: MscsPreview, from: Size, to: Size, mode: MscsHandBoxMode,
        residual: (() -> Rect)? = null) = Snapshot.withoutReadObservation {
        // 两端没变就沿用，不惊动正在读取的元素；残差总取自同一节点，只看有没有。
        if (this.mode == mode && this.preview === preview && fromWidth == from.width && fromHeight == from.height &&
            toWidth == to.width && toHeight == to.height && (this.residual == null) == (residual == null))
            return@withoutReadObservation
        fromWidth = from.width
        fromHeight = from.height
        toWidth = to.width
        toHeight = to.height
        this.residual = residual
        this.preview = preview
        this.mode = mode
        version++
    }

    /**
     * 目标尺寸（含未衰减完的接管残差）；只在放置、图层、绘制或元素自身的测量阶段调用。
     * 读取 mode/preview/version 状态，保证 derivedStateOf 首次读取早于 set 时也能在配置后失效重算。
     */
    fun targetSize(): Size {
        val currentMode = mode
        val currentPreview = preview
        if (currentMode == MscsHandBoxMode.NONE || currentPreview == null) return Size.Zero
        val mark = version
        if (mark < 0) return Size.Zero
        val r = residual?.invoke() ?: Rect.Zero
        return mscsHandDrawSize(fromWidth, fromHeight, toWidth, toHeight, currentPreview.motion, r.width, r.height)
    }
}

/** 每组节点一份持有器，键与节点组合键一致。 */
internal val LocalMscsHandBox = staticCompositionLocalOf<MscsHandBox?> { null }

/** 单行文字当前可见窗口（文字本地像素）；-1 表示不在拖动预览里。 */
internal val LocalMscsLineWindow = staticCompositionLocalOf<androidx.compose.runtime.State<Int>?> { null }

/** 分组子元素都是固定 dp 尺寸且两端不变时，分组只移动位置，不缩放内容。 */
internal fun mscsGroupChildrenFixed(spec: MscsElementSpec): Boolean {
    val children = spec.extras?.children ?: return false
    return children.isNotEmpty() && children.all { child ->
        // stack 排出来的位置随分组大小变，要整组重新测量。
        if (child.stack != null || child.flow != null) return@all false
        // 固定比例的大小受分组框限制，框一变就可能跟着变。
        if (child.aspect != null || child.widthFraction != null || child.heightFraction != null ||
            child.widthDp == null || child.heightDp == null) return@all false
        if (child.type in setOf("artwork", "lyrics", "shape", "progress", "volume", "group", "title", "artist", "text")) return@all false
        val preview = child.extras?.preview ?: return@all false
        val a = preview.off ?: return@all false
        val b = preview.on ?: return@all false
        a.widthDp == b.widthDp && a.heightDp == b.heightDp &&
            a.widthFraction == b.widthFraction && a.heightFraction == b.heightFraction
    }
}

/** 按两端尺寸决定元素的拖动处理方式；只有内容真正随框等比缩放的才走图层缩放。 */
internal fun mscsDeferredKind(spec: MscsElementSpec, a: Rect, b: Rect, handoffActive: Boolean = false): MscsHandKind {
    if (a.width == b.width && a.height == b.height && !handoffActive) return MscsHandKind.NONE
    val sameAspect = a.height > 0f && b.height > 0f && abs(a.width / a.height - b.width / b.height) < .01f
    return when (spec.type) {
        "artwork" -> {
            val large = if (a.width >= b.width) a else b
            if (sameAspect && a.height > 0f && b.height > 0f && large.width >= 1f && large.height >= 1f)
                MscsHandKind.ARTWORK else MscsHandKind.SELF
        }
        "group" -> if (mscsGroupChildrenFixed(spec) && spec.style.background == null && spec.style.shape == null &&
            !spec.style.circle && (spec.style.corner ?: 0f) <= 0f && spec.extras?.gestures.isNullOrEmpty() &&
            spec.extras?.drag == null) MscsHandKind.GROUP else MscsHandKind.SELF
        "progress", "volume" -> {
            val ring = spec.extras?.ring != null
            val vertical = spec.extras?.verticalProgress != null
            if ((ring || vertical) && spec.style.icons == null && spec.extras?.thumb == null && sameAspect &&
                spec.extras?.mask == null) MscsHandKind.UNIFORM else MscsHandKind.SELF
        }
        "image" -> if (sameAspect && spec.extras?.shadow == null && (spec.style.corner ?: 0f) <= 0f &&
            spec.style.shape == null && spec.extras?.borderDp == 0f && spec.extras?.mask == null)
            MscsHandKind.UNIFORM else MscsHandKind.SELF
        else -> MscsHandKind.SELF
    }
}

/**
 * 元素内部的小测量盒：外层画布给固定约束，这里按目标尺寸测量内容，只重测自己子树。
 * 非拖动或其它处理方式时原样透传约束，静止布局与旧路径完全一致。
 */
@Composable
internal fun MscsSelfMeasureBox(box: MscsHandBox?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val child = measurables.single()
        if (box != null && box.mode == MscsHandBoxMode.SELF) {
            val target = box.targetSize()
            val w = target.width.roundToInt().coerceAtLeast(0)
            val h = target.height.roundToInt().coerceAtLeast(0)
            val placeable = child.measure(Constraints.fixed(w, h))
            val outW = if (constraints.hasFixedWidth) constraints.maxWidth else constraints.constrainWidth(placeable.width)
            val outH = if (constraints.hasFixedHeight) constraints.maxHeight else constraints.constrainHeight(placeable.height)
            layout(outW, outH) { placeable.place(0, 0) }
        } else {
            val placeable = child.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
    }
}

/** 预览元素对缓存键：布局、两端场景、状态、设置与拖动方向身份相同才复用。 */
internal class MscsIdentity(val value: Any) {
    override fun equals(other: Any?): Boolean = other is MscsIdentity && other.value === value
    override fun hashCode(): Int = System.identityHashCode(value)
}

internal data class MscsPreviewCacheKey(
    val layout: MscsIdentity,
    val resolved: MscsIdentity,
    val paired: MscsIdentity,
    val states: Set<String>,
    val values: MscsIdentity,
    val form: String,
    val state: String,
    val original: Boolean,
)

/** 只留最近一份预览元素对；输入变化或换布局时立即失效。 */
internal class MscsPreviewPairCache {
    private data class Entry(val key: MscsPreviewCacheKey, val elements: List<MscsRenderElement>)
    private var entry: Entry? = null
    var hits = 0
        private set
    var misses = 0
        private set

    fun elements(key: MscsPreviewCacheKey, build: () -> List<MscsRenderElement>): List<MscsRenderElement> {
        val cached = entry
        if (cached != null && cached.key == key) {
            hits++
            return cached.elements
        }
        misses++
        val fresh = build()
        entry = Entry(key, fresh)
        return fresh
    }

    fun clear() { entry = null }
}
