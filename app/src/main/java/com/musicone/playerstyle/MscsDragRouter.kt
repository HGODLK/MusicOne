package com.musicone.playerstyle

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.musicone.gestureReleaseTimeNanos
import com.musicone.GestureReleaseVelocity
import com.musicone.verticalSlopIntent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import com.musicone.PhoneLyricsListEdge
import com.musicone.lyricsTopPullSplit
import kotlin.math.abs

internal data class MscsHit(val spec: MscsDragSpec?, val size: IntSize,
    val actions: Map<MscsGesture, List<MscsAction>> = emptyMap(), val anchor: LayoutCoordinates? = null)

internal fun mscsSwipe(delta: Offset) = if (abs(delta.x) > abs(delta.y)) {
    if (delta.x < 0f) MscsGesture.SWIPE_LEFT else MscsGesture.SWIPE_RIGHT
} else if (delta.y < 0f) MscsGesture.SWIPE_UP else MscsGesture.SWIPE_DOWN

internal fun MscsDragSpec.accepts(delta: Offset, page: MscsPageState): Boolean {
    if (vertical != (abs(delta.y) >= abs(delta.x))) return false
    val moving = page.travel
    if (moving != null) return moving.spec.state == state && (reverse || project(delta) > 0f)
    return if (page.isOn(state)) reverse && project(delta) < 0f else project(delta) > 0f
}

/** 与经典播放页同一条规则：明显偏向一边才锁定方向，斜着划先观察。 */
internal fun mscsLockedSwipe(delta: Offset, slop: Float): MscsGesture? = when {
    verticalSlopIntent(delta.x, delta.y, slop) == 1 -> if (delta.y < 0f) MscsGesture.SWIPE_UP else MscsGesture.SWIPE_DOWN
    verticalSlopIntent(delta.y, delta.x, slop) == 1 -> if (delta.x < 0f) MscsGesture.SWIPE_LEFT else MscsGesture.SWIPE_RIGHT
    else -> null
}

/** 子元素在主事件阶段先登记，页面最后选中一个方向。后续只读页面坐标，不跟着移动的元素跑。 */
internal class MscsDragRouter {
    val hits = ArrayList<MscsHit>()
    var blocked by androidx.compose.runtime.mutableStateOf(false)
    var root: MscsDragSpec? = null
    var panels = emptySet<String>()
    /** 眼前的布局有没有歌词页。 */
    var lyricsPage = true
    var edge: PhoneLyricsListEdge? = null
    /** 手指落在播控或进度条上：宿主默认的开歌词、收起都不从这里起手。 */
    var onControls = false
    var onLyrics = false
    var onProgress = false
    /** 手指落在音量条上：所有方向的整页手势都让开。 */
    var onVolume = false
    /** 能上下翻的页内队列：竖向划动归它自己。 */
    var onList = false
    /** 可以左右滑的封面：横向划动归它自己。 */
    var onPager = false
    /** 长按已经生效，这根手指不再触发拖动。 */
    var held = false
    /** 这一下把页面从闲置里叫醒。 */
    var waking = false

    fun pressed() {
        hits.clear()
        edge = null
        onControls = false
        onLyrics = false
        onProgress = false
        onVolume = false
        onList = false
        onPager = false
        held = false
    }

    /** 手指下面的东西自己要用这个方向时，整页手势让开。 */
    fun yields(vertical: Boolean, opensLyrics: Boolean): Boolean = when {
        held || onProgress || onVolume -> true
        !vertical -> onPager
        onList -> true
        // 歌词上只有“上拉打开歌词”归整页，收起由列表滚到顶以后接管。
        onLyrics -> !opensLyrics && edge == null
        else -> false
    }
}

/** 布局没有运行状态时，触摸区也要登记给下拉收起看。 */
internal val LocalMscsRouter = staticCompositionLocalOf<MscsDragRouter?> { null }

/** 拖动途中两个方向都采样，锁定方向后取对应的一份。 */
private class MscsAxisRelease(time: Long, density: Float) {
    val x = GestureReleaseVelocity(time, density, stablePlayerSettlement = true)
    val y = GestureReleaseVelocity(time, density, stablePlayerSettlement = true)
    fun moved(time: Long, delta: Offset) { x.moved(time, delta.x); y.moved(time, delta.y) }
}

/**
 * 整页拖动与滑动。子元素在按下时先登记自己，之后与经典播放页一样抢在它们前面读取手指：
 * 方向明确才接管，接管后一直跟到抬手，启动阈值不算进画面，一帧内的历史触点也用来测速。
 */
internal fun Modifier.mscsRoute(env: MscsEnvironment) = pointerInput(env) {
    val router = env.router
    val page = env.runtime.page
    awaitEachGesture {
        router.pressed()
        val down = awaitFirstDown(false, PointerEventPass.Initial)
        awaitPointerEvent(PointerEventPass.Main)
        if (router.blocked || router.held || !env.shown) return@awaitEachGesture
        val root = router.root?.takeIf { !it.hostDefault || !router.onControls }
        root?.let { router.hits += MscsHit(it, size) }
        val panel = page.topPanel(router.panels, router.lyricsPage).takeIf { root != null || !router.onControls }
        val edge = router.edge?.takeIf { panel == MSCS_LYRICS_STATE }
        if (router.hits.isEmpty() && panel == null) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var release = MscsAxisRelease(down.uptimeMillis, density)
        var travel: MscsTravel? = null
        var swipe: MscsHit? = null
        var direction: MscsGesture? = null
        var origin = down.position
        var sampled = down.position
        var sampledTime = down.uptimeMillis
        var topPull = false
        fun restart(change: PointerInputChange) {
            origin = change.position
            sampled = origin
            sampledTime = change.uptimeMillis
            tracker.resetTracking()
            tracker.addPosition(change.uptimeMillis, origin)
            release = MscsAxisRelease(change.uptimeMillis, density)
        }
        fun sample(time: Long, position: Offset) {
            tracker.addPosition(time, position)
            release.moved(time, position - sampled)
            sampled = position
            sampledTime = time
        }
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (router.blocked || router.held || !env.shown || event.changes.count { it.pressed } > 1) break
                if (direction == null && (change.isConsumed || !change.pressed)) break
                if (edge != null && direction == null) {
                    val move = change.position - origin
                    // 列表先正常滚动；到顶的这帧只作为接管起点，避免把列表滚动距离算进关闭距离。
                    // 接管以后又往上推时还给列表，再次到顶还能接着收起。
                    if (if (topPull) move.y < 0f else abs(move.y) > abs(move.x)) {
                        topPull = move.y > 0f && edge.atTop()
                        restart(change)
                        continue
                    }
                }
                val time = change.uptimeMillis
                val previous = sampled
                for (past in change.historical)
                    if (past.uptimeMillis > sampledTime && past.uptimeMillis < time) sample(past.uptimeMillis, past.position)
                var tail = change.position - sampled
                // 抬手那一帧的异常位移不算数，和经典播放页一致。
                if (!change.pressed) tail = Offset(release.x.finalDelta(time, tail.x), release.y.finalDelta(time, tail.y))
                sample(time, sampled + tail)
                val delta = sampled - origin
                var movement = sampled - previous
                if (direction == null) {
                    val axis = mscsLockedSwipe(delta, slop) ?: continue
                    val vertical = axis == MscsGesture.SWIPE_UP || axis == MscsGesture.SWIPE_DOWN
                    val hit = router.hits.firstOrNull { it.spec?.accepts(delta, page) == true || axis in it.actions }
                    val spec = hit?.spec?.takeIf { it.accepts(delta, page) }
                        ?: if (hit == null && axis == MscsGesture.SWIPE_DOWN && panel != null)
                            MscsDragSpec(panel, "up") else null
                    if (router.yields(vertical, axis == MscsGesture.SWIPE_UP && spec?.state == MSCS_LYRICS_STATE)) break
                    // 启动阈值只用来认方向，画面从这一刻的位置起步，不往前跳一下。
                    movement = if (vertical) Offset(0f, delta.y - if (delta.y > 0f) slop else -slop)
                        else Offset(delta.x - if (delta.x > 0f) slop else -slop, 0f)
                    if (spec != null) {
                        val area = hit?.size ?: size
                        val length = spec.travel(density, (if (spec.vertical) area.height else area.width).toFloat(),
                            (if (spec.vertical) size.height else size.width).toFloat())
                        travel = page.begin(spec, length, density, env.stacked && spec.state == MSCS_LYRICS_STATE)
                            .also { it.observe(spec.project(delta - movement)) }
                    } else swipe = hit ?: break
                    direction = axis
                }
                change.consume()
                val current = travel
                if (current != null) {
                    if (topPull && edge != null && current.spec.direction == "up" && current.spec.state == MSCS_LYRICS_STATE) {
                        val split = lyricsTopPullSplit(movement.y, current.progress, current.distance, edge.atTop())
                        current.move(split.progress * current.distance)
                        if (split.list != 0f) edge.scrollList(split.list)
                    } else current.move(current.spec.project(movement))
                }
                if (change.pressed) continue
                val raw = tracker.calculateVelocity()
                val vertical = direction == MscsGesture.SWIPE_UP || direction == MscsGesture.SWIPE_DOWN
                fun along(value: Float) = if (vertical) Offset(0f, value) else Offset(value, 0f)
                val axisRelease = if (vertical) release.y else release.x
                val axisRaw = if (vertical) raw.y else raw.x
                val intent = axisRelease.released(time, axisRaw, true)
                if (current != null) current.finish(current.spec.project(along(intent)),
                    settling = current.spec.project(along(axisRelease.settlingVelocity(time, axisRaw, true))),
                    releaseTimeNanos = gestureReleaseTimeNanos(time))
                else swipe?.let { selected ->
                    val d = (if (vertical) delta.y else delta.x) / density
                    val v = intent / density
                    if (mscsSwipe(delta) == direction && (abs(d) >= 48f || abs(d) >= 12f && abs(v) >= 240f && d * v > 0f))
                        selected.actions[direction]?.let { env.perform(it, selected.anchor) }
                }
                break
            }
        } finally {
            travel?.finish(0f, cancelled = true)
            router.hits.clear()
        }
    }
}
