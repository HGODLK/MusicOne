package com.musicone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** 音效页正在被手指拖动的滑块数：曲线据此决定直接跟手，还是从当前形状过渡到新值；拖动期间配置暂不落盘。 */
internal object AudioEffectDragging {
    var count by mutableIntStateOf(0)
        private set
    val active: Boolean get() = count > 0
    fun begin() {
        count++
        AudioEffectStore.deferPersist = true
    }
    fun end() {
        count = (count - 1).coerceAtLeast(0)
        if (count == 0) AudioEffectStore.deferPersist = false
    }
}

/** 拖动中把数值提交给音效配置的最短间隔：动画优先，实际生效允许滞后，避免每个触摸事件都整页重组。 */
private const val AudioEffectDragApplyMillis = 40L

/**
 * 滑块显示位置：拖动中直接画在手指位置（只在绘制阶段读取，不经过配置和重组，不加缓动），
 * 数值按间隔节流提交；松手从手指位置按 240ms 落到取整后的数值。
 * 套用预设、归零、导入、换设备等非拖动改值时，从当前位置按 240ms 过渡到新值；打断时保留当前位置继续。
 */
@Stable
internal class AudioEffectSliderMotion(initial: Float, private val scope: CoroutineScope) {
    private val fraction = Animatable(initial)
    private var dragFraction by mutableStateOf<Float?>(null)
    private var pending: Double? = null
    private var settleTo = initial
    private var applier: ((Double) -> Unit)? = null
    private var applyJob: Job? = null
    private var settleJob: Job? = null

    /** 当前应绘制的位置，供 Canvas 在绘制阶段读取。 */
    val displayed: Float get() = dragFraction ?: fraction.value

    /** 手指移动：位置立即跟手，数值节流提交（首个数值立即提交）；[valueFraction] 是取整后数值的位置，松手落到这里。 */
    fun drag(display: Float, value: Double, valueFraction: Float, apply: (Double) -> Unit) {
        if (dragFraction == null) {
            settleJob?.cancel()
            AudioEffectDragging.begin()
        }
        dragFraction = display
        settleTo = valueFraction
        pending = value
        applier = apply
        if (applyJob?.isActive != true) applyJob = scope.launch {
            while (true) {
                val next = pending ?: break
                pending = null
                applier?.invoke(next)
                delay(AudioEffectDragApplyMillis)
            }
        }
    }

    /** 松手或取消：补交最后的数值，再从手指位置落到取整后的位置。 */
    fun endDrag() {
        val from = dragFraction ?: return
        applyJob?.cancel()
        applyJob = null
        pending?.let { applier?.invoke(it) }
        pending = null
        AudioEffectDragging.end()
        settleJob = scope.launch {
            fraction.snapTo(from)
            dragFraction = null
            fraction.animateTo(settleTo, musicMotion(240))
        }
    }

    /** 非拖动改值的过渡；拖动中以手指为准，松手后由 [endDrag] 收尾。 */
    suspend fun moveTo(target: Float) {
        if (dragFraction != null) return
        settleJob?.join()
        fraction.animateTo(target, musicMotion(240))
    }

    fun dispose() {
        if (dragFraction == null) return
        applyJob?.cancel()
        pending?.let { applier?.invoke(it) }
        pending = null
        dragFraction = null
        AudioEffectDragging.end()
    }
}

@Composable
internal fun rememberAudioEffectSliderMotion(target: Float): AudioEffectSliderMotion {
    val scope = rememberCoroutineScope()
    val motion = remember { AudioEffectSliderMotion(target, scope) }
    LaunchedEffect(motion, target) { motion.moveTo(target) }
    DisposableEffect(motion) { onDispose { motion.dispose() } }
    return motion
}

/**
 * 频响曲线的显示形状：左右两条始终存在（未分频平衡时两条相同），非拖动改值时从当前形状过渡到新形状，
 * 拖动滑块时直接跟手。
 */
@Stable
internal class AudioEffectCurveMotion(initial: List<FloatArray>) {
    private var from: List<FloatArray> = initial
    private var to by mutableStateOf(initial)
    private val progress = Animatable(1f)

    fun value(curve: Int, index: Int): Float {
        val p = progress.value
        val end = to[curve][index]
        return if (p >= 1f) end else from[curve][index] + (end - from[curve][index]) * p
    }

    suspend fun moveTo(target: List<FloatArray>, follow: Boolean) {
        if (target === to) return
        // 从当前显示形状起步，打断中途的过渡也不会跳回旧值。
        from = List(target.size) { curve -> FloatArray(target[curve].size) { value(curve, it) } }
        to = target
        if (follow) progress.snapTo(1f)
        else {
            progress.snapTo(0f)
            progress.animateTo(1f, musicMotion(240))
        }
    }
}

/**
 * 图形均衡／参数均衡的左右切换，复用首页根页签的方式（[pageTitleMotion]）：
 * 一个页码位置量按 360ms 推进，各页按与位置的距离横移并淡入淡出；高度在两页之间按同一进度过渡，
 * 下方内容平滑移动。反向点击从当前位置继续，不重设进度。
 */
@Composable
internal fun AudioEffectModePager(selected: Int, pageCount: Int, modifier: Modifier = Modifier,
    page: @Composable (Int) -> Unit) {
    val position = remember { Animatable(selected.toFloat()) }
    LaunchedEffect(selected) { position.animateTo(selected.toFloat(), musicMotion(360)) }
    val travel = with(LocalDensity.current) { 32.dp.toPx() }
    val visible by remember(pageCount) {
        derivedStateOf { (0 until pageCount).filter { abs(it - position.value) < 1f } }
    }
    val pages = visible
    Layout(
        content = {
            pages.forEach { index ->
                key(index) {
                    Box(Modifier.graphicsLayer {
                        val motion = pageTitleMotion(index, position.value)
                        translationX = motion.offsetFraction * travel
                        alpha = motion.alpha
                    }) { page(index) }
                }
            }
        },
        // 只裁上下：过渡中较高的一页不压到下方内容，横移仍可越出两侧边距。
        modifier = modifier.drawWithContent {
            clipRect(left = -size.width, right = size.width * 2, top = 0f, bottom = size.height) {
                this@drawWithContent.drawContent()
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val current = position.value
        val height = placeables.indices.sumOf { i ->
            placeables[i].height * (1.0 - abs(pages[i] - current)).coerceIn(0.0, 1.0)
        }.roundToInt()
        layout(constraints.maxWidth, height) { placeables.forEach { it.place(0, 0) } }
    }
}

private class AnimatedItemEntry<T>(val key: Any, var item: T, var index: Int, val state: MutableTransitionState<Boolean>)

/** 列表项增删的显示状态：被删的项留在原位置做收起动画，结束后再移除。 */
private class AnimatedItemsHolder<T> {
    private var entries: List<AnimatedItemEntry<T>> = emptyList()
    private var initialized = false
    var revision by mutableIntStateOf(0)
        private set

    fun merge(items: List<T>, keyOf: (T) -> Any): List<AnimatedItemEntry<T>> {
        val old = entries.associateBy { it.key }
        val result = items.mapIndexed { index, item ->
            val k = keyOf(item)
            old[k]?.also { it.item = item; it.index = index; it.state.targetState = true }
                // 首次组合的项直接显示，之后新增的项展开进入。
                ?: AnimatedItemEntry(k, item, index, MutableTransitionState(!initialized).apply { targetState = true })
        }.toMutableList()
        val kept = result.mapTo(HashSet()) { it.key }
        entries.forEachIndexed { index, entry ->
            if (entry.key !in kept) {
                entry.state.targetState = false
                result.add(index.coerceAtMost(result.size), entry)
            }
        }
        initialized = true
        entries = result
        return result
    }

    fun drop(key: Any) {
        entries = entries.filterNot { it.key == key && !it.state.targetState }
        revision++
    }
}

/** 增删时展开／收起的列表（复用设置项的 [SettingsRevealEnter]／[SettingsRevealExit]），被删项保留最后内容收起。 */
@Composable
internal fun <T> AudioEffectAnimatedItems(items: List<T>, keyOf: (T) -> Any, content: @Composable (item: T, index: Int) -> Unit) {
    val holder = remember { AnimatedItemsHolder<T>() }
    holder.revision
    holder.merge(items, keyOf).forEach { entry ->
        key(entry.key) {
            AnimatedVisibility(entry.state, enter = SettingsRevealEnter, exit = SettingsRevealExit) {
                content(entry.item, entry.index)
            }
            if (!entry.state.targetState) LaunchedEffect(entry) {
                snapshotFlow { entry.state.isIdle && !entry.state.currentState }.first { it }
                holder.drop(entry.key)
            }
        }
    }
}
