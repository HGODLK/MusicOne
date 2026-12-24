package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.motionLerp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import com.musicone.sourceintegration.HOST_PLAY_TURN_KEY
import com.musicone.sourceintegration.sourceAnchorKey
import com.musicone.PHONE_PLAYER_TURN_STIFFNESS
import com.musicone.PhonePlayerTurn
import com.musicone.musicSpring
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 元素在某个朝向的画布里的最终位置，离场元素按它停在原处淡出。 */
internal data class MscsPlacement(val left: Float, val top: Float, val width: Int, val height: Int,
    val frameWidth: Float, val frameHeight: Float, val rotation: Int)

/** 单个节点当前的外观；只给元素组合读取，画布测量仍读冻结的 element。 */
internal class MscsNodeLive(initial: MscsRenderElement) {
    private var state = mutableStateOf(initial)
    var element: MscsRenderElement
        get() = state.value
        set(value) { state.value = value }
    fun adopt(other: MscsNodeLive) { state = other.state }
}

/** 画布中的一个节点；departure 非空表示新布局里已经没有它，正在淡出。 */
internal data class MscsStageNode(val key: String, val element: MscsRenderElement,
    val departure: MscsPlacement? = null) {
    /** 当前外观不参与节点相等比较，只换外观时画布列表不变。 */
    internal val live = MscsNodeLive(element)
    val current: MscsRenderElement get() = live.element
    /** 离场节点沿用原节点的外观状态，淡出途中不会跳回旧样式。 */
    internal fun departed(place: MscsPlacement): MscsStageNode =
        copy(departure = place).also { it.live.adopt(live) }
    /** 转向登记用的键；独立播放键与播控行里的播放键共用一个。 */
    val turnKey get() = if (element.shared == PlayerSharedElement.PLAY_PAUSE) HOST_PLAY_TURN_KEY else "mscs:$key"
}

/**
 * 给新布局的元素分配组合键：先认相同 id，再让同类型中剩下的元素依次接续，都没有才是新元素。
 * 键相同的元素保留状态，并在转屏时飞到新位置。
 */
internal fun mscsPairedKeys(previous: List<MscsStageNode>, next: List<MscsRenderElement>,
    byType: Boolean = true): List<String> {
    val unused = previous.toMutableList()
    val keys = arrayOfNulls<String>(next.size)
    fun claim(index: Int, match: (MscsStageNode) -> Boolean) {
        if (keys[index] != null) return
        val found = unused.firstOrNull(match) ?: return
        unused.remove(found)
        keys[index] = found.key
    }
    next.forEachIndexed { index, item ->
        val nextSpec = item.spec
        claim(index) {
            val old = it.element.spec
            old.type == nextSpec.type && if (nextSpec.sharedId != null) old.sharedId == nextSpec.sharedId
                else old.sharedId == null && old.id == nextSpec.id
        }
    }
    if (byType) next.forEachIndexed { index, item ->
        // 正在离场的元素只允许自己回来，不给别的元素接续；装饰元素同类型不代表是同一个东西。
        if (item.spec.sharedId == null && (item.spec.type !in MSCS_EXTENDED_TYPES || item.spec.type == "queueList"))
            claim(index) { it.departure == null && it.element.spec.sharedId == null && it.element.spec.type == item.spec.type }
    }
    val taken = (previous.map { it.key } + keys.filterNotNull()).toHashSet()
    mscsElementKeys(next).forEachIndexed { index, base ->
        if (keys[index] == null) {
            var candidate = base
            var suffix = 1
            while (!taken.add(candidate)) candidate = "$base#${suffix++}"
            keys[index] = candidate
        }
    }
    return keys.map(::requireNotNull)
}

/** 播控行会自己画播放键时，离场的独立播放键由它接续，不再另外淡出。 */
internal fun mscsPlayContinues(elements: List<MscsRenderElement>): Boolean =
    elements.any { it.spec.type == "controls" || it.spec.type == "playPause" }

/** 把旧朝向画布中的位置换算到当前画布，返回左上角；两个画布共用物理窗口中心。 */
internal fun mscsDepartedOrigin(placement: MscsPlacement, rotation: Int, frameWidth: Float,
    frameHeight: Float): Pair<Float, Float> {
    val x = placement.left + placement.width / 2f - placement.frameWidth / 2f
    val y = placement.top + placement.height / 2f - placement.frameHeight / 2f
    val radians = (placement.rotation - rotation) * Math.PI / 180.0
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    return frameWidth / 2f + x * c - y * s - placement.width / 2f to
        frameHeight / 2f + x * s + y * c - placement.height / 2f
}

/**
 * 拖动两端的目标尺寸与实际排版尺寸；progress 只在放置、图层与绘制阶段读取。
 * [uniform] 保持封面原有的单轴等比缩放；[rounded] 按旧算法把中间尺寸取整。
 */
internal class MscsHandSize(
    private val fromWidth: Float,
    private val fromHeight: Float,
    private val toWidth: Float,
    private val toHeight: Float,
    private val layoutWidth: Float,
    private val layoutHeight: Float,
    private val uniform: Boolean,
    private val rounded: Boolean,
    private val residual: (() -> Rect)? = null,
) {
    val side: Float = minOf(layoutWidth, layoutHeight)
    fun widthAt(progress: Float): Float {
        val raw = motionLerp(fromWidth, toWidth, progress) + (residual?.invoke()?.width ?: 0f)
        return if (rounded) raw.roundToInt().toFloat() else raw
    }
    fun heightAt(progress: Float): Float {
        val raw = motionLerp(fromHeight, toHeight, progress) + (residual?.invoke()?.height ?: 0f)
        return if (rounded) raw.roundToInt().toFloat() else raw
    }
    fun scale(progress: Float): Float = (widthAt(progress) / layoutWidth.coerceAtLeast(1f)).coerceIn(.02f, 50f)
    fun scaleX(progress: Float): Float = (widthAt(progress) / layoutWidth.coerceAtLeast(1f)).coerceIn(.02f, 50f)
    fun scaleY(progress: Float): Float = if (uniform) scaleX(progress)
    else (heightAt(progress) / layoutHeight.coerceAtLeast(1f)).coerceIn(.02f, 50f)
    fun least(progress: Float): Float = minOf(scaleX(progress), scaleY(progress))
}

/** 判断一次布局变化是不是同一份布局内的状态切换。 */
internal data class MscsStageEpoch(val layout: Any?, val active: Set<String>, val preview: Boolean = false,
    val menuArtwork: Boolean = false, val snapMenuArtwork: Boolean = false)

/** 离场元素插回原来的上下层位置，淡出时不会突然钻到别的元素底下。 */
internal fun mscsLayeredNodes(previous: List<MscsStageNode>, arriving: List<MscsStageNode>,
    departing: List<MscsStageNode>): List<MscsStageNode> {
    val result = arriving.toMutableList()
    val leaving = departing.associateBy { it.key }
    previous.forEachIndexed { index, node ->
        val departed = leaving[node.key] ?: return@forEachIndexed
        val below = if (index == 0) -1 else result.indexOfFirst { it.key == previous[index - 1].key }
        result.add(below + 1, departed)
    }
    return result
}

/** 元素自己没有变化、但跟着变化的参照元素一起走时，沿用参照元素的过渡时间。 */
internal fun mscsStageTimings(previous: List<MscsStageNode>, arriving: List<MscsStageNode>): Map<String, MscsTiming?> {
    val before = previous.filter { it.departure == null }.associateBy({ it.key }, { it.current.spec })
    val changed = HashMap<String, MscsTiming?>()
    arriving.forEach { node ->
        val extras = node.element.spec.extras
        val condition = mscsChangedCondition(before[node.key]?.extras, extras) ?: return@forEach
        // 状态不再成立时先看作者有没有单独写离开的过渡。
        val leave = if (extras == null || condition in extras.activeStates) null else extras.leaves[condition]
        changed[node.key] = leave ?: extras?.timings?.get(condition)
    }
    val byId = arriving.associateBy { it.element.spec.id }
    val stacked = arriving.filter { it.element.spec.flow != null }.groupBy { it.element.spec.flow!!.stack }
    /** stack 里某个元素变了大小，其余元素是被它推着走的，用同一套过渡；写了过渡的优先。 */
    fun pushed(stack: String): MscsStageNode? {
        val inside = ArrayList<MscsStageNode>()
        fun visit(id: String) { stacked[id]?.forEach { inside += it; if (it.element.spec.stack != null) visit(it.element.spec.id) } }
        visit(stack)
        val moved = inside.filter { it.key in changed }
        return moved.firstOrNull { changed[it.key] != null } ?: moved.firstOrNull()
    }
    return arriving.mapNotNull { node ->
        var current: MscsStageNode? = node
        val visited = HashSet<String>()
        while (current != null && visited.add(current.key)) {
            if (current.key in changed) return@mapNotNull node.key to changed[current.key]
            val spec = current.element.spec
            if (spec.stack != null) pushed(spec.id)?.let { return@mapNotNull node.key to changed[it.key] }
            current = (spec.flow?.stack ?: spec.relativeTo)?.let(byId::get)
        }
        null
    }.toMap()
}

/** 显隐过渡：控制它的状态刚开始成立用进入那套，不再成立用离开那套；离场元素留着的是切换前的状态。 */
internal fun mscsPresenceTiming(extras: MscsElementExtras?, departing: Boolean): MscsTiming? {
    val condition = extras?.presenceWhen ?: return extras?.presence
    val entering = (condition in extras.activeStates) != departing
    return if (entering) extras.presence else extras.leaves[condition] ?: extras.presence
}

/** 数据播放器转屏时的元素去留：共有元素交给逐元素转向，只在一边有的淡入淡出。 */
@Stable
internal class MscsTurnStage(private val scope: CoroutineScope, val turn: PhonePlayerTurn?) {
    private class Presence(initial: Float) { val alpha = Animatable(initial); var job: Job? = null }

    var nodes by mutableStateOf<List<MscsStageNode>>(emptyList())
        private set
    private val presences = mutableStateMapOf<String, Presence>()
    private val placements = HashMap<String, MscsPlacement>()
    private var elements: List<MscsRenderElement>? = null
    private var rotation = 0
    private var epoch: MscsStageEpoch? = null
    val epochNow get() = epoch
    private val morphs = HashMap<String, MscsMorph>()
    private var timings: Map<String, MscsTiming?> = emptyMap()
    /** 本轮转屏里角度/缩放等跨布局变化的键：即使新布局没写这些字段也要保留转屏图层。 */
    private var turningLayers = emptySet<String>()
    /** 每次状态切换加一；测量时据此区分“换位置”和“内容自己变了大小”。 */
    var generation = 0
        private set
    /** 仅当进入拖动预览时伴随非拖动状态变化（如 idle 退出）或存在未走完动画残差时递增，用于平滑接管。 */
    var handoffGeneration = 0
        private set
    /** 当前拖动预览是否需要接管起手前残差；普通静止手势为 false，绝不发射多余弹簧。 */
    var handoffActive = false
        private set

    fun morph(key: String): MscsMorph = morphs.getOrPut(key) { MscsMorph(scope) }
    fun morphOrNull(key: String): MscsMorph? = morphs[key]
    private val handSizes = HashMap<String, MscsHandSize>()

    /** 拖动途中封面只排一次版，画面由图层缩放；圆角、描边按这里的倍数折算回来。 */
    fun hand(key: String): MscsHandSize? = handSizes[key]
    fun hold(key: String, size: MscsHandSize?) { if (size == null) handSizes.remove(key) else handSizes[key] = size }
    private val lyricExtents = HashMap<String, MscsLyricExtent>()
    fun lyricExtent(key: String): MscsLyricExtent = lyricExtents.getOrPut(key) { MscsLyricExtent() }
    fun timing(key: String): MscsTiming? = timings[key]
    fun turningTransform(key: String): Boolean = key in turningLayers

    /** 静止元素不为淡入淡出多建图层；布局阶段只看这个，不跟随逐帧透明度。 */
    fun fading(key: String): Boolean = key in presences

    fun alpha(key: String): Float? = presences[key]?.alpha?.value

    fun record(key: String, placement: MscsPlacement) { placements[key] = placement }

    fun retireLyrics(node: MscsStageNode) {
        if (node.departure == null || nodes.none { it === node }) return
        nodes = nodes.filterNot { it === node }
        placements.remove(node.key)
        morphs.remove(node.key)?.settle()
    }

    /** 收起接管时，由联动元素找到它的登记键；没有封面时借用任一元素的角度决定整页轮廓。 */
    fun turnKey(key: String): String? {
        val current = nodes.filter { it.departure == null }
        return current.firstOrNull { it.element.shared?.sourceAnchorKey() == key }?.turnKey
            ?: if (key == "cover") current.firstOrNull { turn?.currentPose(it.turnKey) != null }?.turnKey else null
    }

    /** 在组合中调用：必须赶在旧布局被替换前记下各元素此刻的姿态。 */
    fun sync(next: List<MscsRenderElement>, nextRotation: Int, nextEpoch: MscsStageEpoch? = null,
        /** 页面看不见时为真：换方向、换状态都直接到位，打开时不会看到没走完的动画。 */
        instant: Boolean = false) =
        // 弹簧起步时读到的逐帧状态不能算成页面的订阅，否则整页会逐帧重组。
        Snapshot.withoutReadObservation { update(next, nextRotation, nextEpoch, instant) }

    /** 按状态变化条件更新每个元素的过渡时间；竖屏开关歌词沿用经典那组弹簧。 */
    private fun updateTimings(previous: List<MscsStageNode>, arriving: List<MscsStageNode>,
        before: MscsStageEpoch?, nextEpoch: MscsStageEpoch?) {
        timings = mscsStageTimings(previous, arriving)
        val opens = nextEpoch != null && MSCS_LYRICS_STATE in nextEpoch.active
        if (turn != null && rotation == 0 && before != null && nextEpoch != null &&
            opens != (MSCS_LYRICS_STATE in before.active))
            timings = arriving.associate { node ->
                val stiffness = if (node.element.spec.type != "lyrics") STACKED_BODY else if (opens) STACKED_OPEN else STACKED_CLOSE
                val own = timings[node.key]
                node.key to when {
                    own == null -> mscsSpringTiming(stiffness)
                    // 只写了阻尼时，硬度仍用竖屏歌词开合的这一组。
                    own.spring != null && own.spring.stiffness == null -> own.copy(spring = own.spring.copy(stiffness = stiffness))
                    else -> own
                }
            }
    }

    private fun update(next: List<MscsRenderElement>, nextRotation: Int, nextEpoch: MscsStageEpoch?, instant: Boolean) {
        val first = elements == null || instant && (next !== elements || nextRotation != rotation ||
            presences.isNotEmpty() || turn?.isTurning == true)
        if (first && elements != null) {
            presences.values.toList().forEach { it.job?.cancel() }
            presences.clear()
            morphs.values.forEach { it.settle() }
            handoffActive = false
            nodes = nodes.filter { it.departure == null }
        }
        val before = epoch
        epoch = nextEpoch
        if (!first && next === elements && nextRotation == rotation) return
        // 开合交接与其他状态变化恰好同帧时，也不能从另一页的旧封面框发起弹簧。
        if (before?.snapMenuArtwork != nextEpoch?.snapMenuArtwork &&
            (before?.snapMenuArtwork == true || nextEpoch?.snapMenuArtwork == true)) {
            nodes.firstOrNull { it.element.spec.type == "artwork" && it.element.shared != null }
                ?.let { morphs[it.key]?.settle() }
        }
        val turning = !first && turn != null && nextRotation != rotation
        val switching = !first && !turning && nextEpoch != null && before != null &&
            !before.preview && !nextEpoch.preview && before.layout == nextEpoch.layout &&
            (before.active != nextEpoch.active || before.menuArtwork != nextEpoch.menuArtwork)
        // 仅在“进入拖动预览”且伴随其他状态变化（如 idle 退出）或已有动画残差时开启接管，绝不递增 generation 干扰普通手势。
        val enteringPreview = !first && !turning && nextEpoch != null && before != null &&
            before.layout == nextEpoch.layout && !before.preview && nextEpoch.preview
        val leavingPreview = !first && !turning && nextEpoch != null && before != null &&
            before.layout == nextEpoch.layout && before.preview && !nextEpoch.preview
        // 转屏由逐元素转向接手，平板换形态直接到位，都不能带着上一次没走完的位移。
        if (turning || before?.layout != nextEpoch?.layout) {
            morphs.values.forEach { it.settle() }
            handoffActive = false
        }
        if (leavingPreview) {
            morphs.values.forEach { it.settleResidual() }
            handoffActive = false
        }
        if (enteringPreview) {
            val needsHandoff = before.active != nextEpoch.active || morphs.values.any { it.isRunning }
            handoffActive = needsHandoff
            if (needsHandoff) handoffGeneration++
        } else if (nextEpoch?.preview != true) {
            handoffActive = false
        }
        if (turn != null) {
            if (turning) {
                if (!turn.isTurning) turn.refreshEndpoints(rotation)
                turn.begin(nextRotation)
            } else if (first) turn.reset(nextRotation)
        }
        val previous = nodes
        val keys = mscsPairedKeys(previous, next, byType = !switching && !(instant && before?.layout == nextEpoch?.layout) && (turning || before?.preview != true && nextEpoch?.preview != true))
        if (turning) {
            val beforeByKey = previous.associateBy({ it.key }, { it.current.spec })
            turningLayers = next.mapIndexedNotNull { index, element ->
                val key = keys[index]
                val old = beforeByKey[key] ?: return@mapIndexedNotNull null
                key.takeIf { mscsTurnNeedsLayer(old, element.spec) }
            }.toSet()
        } else if (turn == null || !turn.isTurning) turningLayers = emptySet()
        // 只换外观时只更新节点里的外观状态，画布列表和 generation 都不动，避免整块重测。
        if (switching && mscsAppearanceOnlySwitch(previous, next)) {
            val arriving = next.mapIndexed { index, element -> MscsStageNode(keys[index], element) }
            updateTimings(previous, arriving, before, nextEpoch)
            val active = previous.filter { it.departure == null }
            active.forEachIndexed { index, node ->
                val element = next[index]
                if (node.current != element) node.live.element = element
            }
            elements = next
            rotation = nextRotation
            return
        }
        if (switching) {
            generation++
            val timingArriving = next.mapIndexed { index, element -> MscsStageNode(keys[index], element) }
            updateTimings(previous, timingArriving, before, nextEpoch)
        }
        val previousActive = if (switching) previous.filter { it.departure == null }.associateBy { it.key } else emptyMap()
        val arriving = next.mapIndexed { index, element ->
            val old = previousActive[keys[index]]
            // 混合切换中几何没变的元素沿用原节点，只有几何变化的元素换节点；外观变化仍走节点内的过渡。
            if (switching && old != null && old.element.shared == element.shared &&
                mscsAppearanceOnlyChange(old.element.spec, element.spec)) {
                if (old.current != element) old.live.element = element
                old
            } else MscsStageNode(keys[index], element)
        }
        val kept = keys.toHashSet()
        val playContinues = mscsPlayContinues(next)
        val departing = previous.filter { it.key !in kept }.mapNotNull { node ->
            when {
                node.departure != null -> node
                !turning && !switching || node.element.spec.type == "playPause" && playContinues -> null
                else -> placements[node.key]?.let { node.departed(it) }
            }
        }
        val present = previous.filter { it.departure == null }.mapTo(HashSet()) { it.key }
        fun presence(node: MscsStageNode): AnimationSpec<Float>? =
            if (switching) mscsTransition(mscsPresenceTiming(node.current.spec.extras, node.departure != null), .005f) else null
        // 正在淡出的元素又回来时，从当前透明度接着变实。
        fun nativeLyrics(node: MscsStageNode) = node.current.spec.let { it.type == "lyrics" && it.extras?.nativeEntrance() == true }
        arriving.filter { !nativeLyrics(it) && it.key !in present && (turning || switching || it.key in presences) }
            .forEach { fade(it.key, 1f, presences[it.key]?.alpha?.value ?: 0f, presence(it)) }
        departing.forEach { node -> if (!nativeLyrics(node) && previous.first { it.key == node.key }.departure == null)
            fade(node.key, 0f, presences[node.key]?.alpha?.value ?: 1f, presence(node)) }
        // 转屏时先铺离场元素，新布局始终在上面接收点击；状态切换保持原来的上下层。
        nodes = if (switching) mscsLayeredNodes(previous, arriving, departing) else departing + arriving
        // 新旧列表相等时 Compose 会留用旧节点，它的外观可能还停在上一次切换，这里补齐。
        val latest = arriving.associateBy { it.key }
        nodes.forEach { node ->
            val element = latest[node.key]?.takeIf { node.departure == null }?.current ?: return@forEach
            if (node.current != element) node.live.element = element
        }
        val alive = nodes.mapTo(HashSet()) { it.key }
        morphs.keys.retainAll(alive)
        lyricExtents.keys.retainAll(alive)
        handSizes.keys.retainAll(alive)
        presences.keys.filter { it !in alive }.forEach { presences.remove(it)?.job?.cancel() }
        placements.keys.retainAll(alive)
        elements = next
        rotation = nextRotation
    }

    private fun fade(key: String, target: Float, initial: Float, spec: AnimationSpec<Float>? = null) {
        val presence = presences.getOrPut(key) { Presence(initial) }
        presence.job?.cancel()
        presence.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // 离场比飞行更快让位，入场与飞行同一弹簧。
            presence.alpha.animateTo(target, spec ?: musicSpring(
                if (target == 0f) PHONE_PLAYER_TURN_STIFFNESS * 3f else PHONE_PLAYER_TURN_STIFFNESS, .005f))
            if (presences[key] !== presence) return@launch
            presences.remove(key)
            if (target == 0f) nodes = nodes.filterNot { it.key == key && it.departure != null }
        }
    }
}
