package com.musicone.playerstyle

import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.runtime.DisposableEffect
import com.musicone.gestureReleaseTimeNanos
import com.musicone.animateToWithGestureHandoff
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.AutoMixSession
import com.musicone.AutoMixTransition
import com.musicone.AutoMixVisualDrive
import com.musicone.ExperiencePreferences
import com.musicone.PlayerPlayback
import com.musicone.MusicTrack
import com.musicone.PlayerHighFrameRateWhile
import com.musicone.PlayerWarmupTrack
import com.musicone.RapidTrackSwitchPhase
import com.musicone.TrackTransitionDirection
import com.musicone.autoMixArtworkTrack
import com.musicone.motionLerp
import com.musicone.musicSpring
import com.musicone.rememberPlayerVisualTrack
import com.musicone.sameAutoMixEntry
import com.musicone.sourceintegration.HostCoverState
import com.musicone.sourceintegration.HostElementTrack
import com.musicone.sourceintegration.LocalHostElementTrack
import com.musicone.sourceintegration.collectPlaybackState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow
import com.musicone.PHONE_PLAYER_TURN_STIFFNESS
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Offset
import com.musicone.GestureReleaseVelocity
import com.musicone.verticalSlopIntent

/**
 * 松手后往哪边切，正数为下一首。与底部播放条同一套门槛：拖过 48dp，或短划 12dp 且够快；
 * 按手指真正走的距离算，封面缩小以后也不会轻轻一碰就切歌。已经明确往回甩时不切。
 */
internal fun mscsCoverRelease(distanceDp: Float, velocityDp: Float, hasPrevious: Boolean, hasNext: Boolean): Int {
    val side = if (distanceDp > 0f) 1 else -1
    val along = velocityDp * side
    val far = abs(distanceDp) >= 48f && along > -240f
    if (!far && !(abs(distanceDp) >= 12f && along >= 240f)) return 0
    return if (if (side > 0) hasNext else hasPrevious) side else 0
}

/** 从当前这首往一个方向依次会放到的歌；不重复凑数，队列短就少几首。 */
internal fun mscsCoverNeighbors(queue: List<MusicTrack>, currentId: String, first: MusicTrack?, forward: Boolean,
    count: Int): List<MusicTrack> {
    if (first == null || count <= 0) return emptyList()
    val result = arrayListOf(first)
    var index = queue.indexOfFirst { it.id == first.id }
    if (index < 0) return result
    while (result.size < count) {
        index = (index + (if (forward) 1 else -1) + queue.size) % queue.size
        val track = queue[index]
        if (track.id == currentId || result.any { it.id == track.id }) break
        result += track
    }
    return result
}

private const val MSCS_COVER_HIDDEN = .002f

/** 旁边封面此刻的大小、浓淡和间距；切换状态和转屏时都是连续变化的数值。 */
internal class MscsCoverLook(val scale: State<Float>, val opacity: State<Float>, private val gap: State<Float>) {
    /**
     * 作者可以用很大的间距让旁边的封面滑出屏幕。停稳后它们看不见，这时滑动切歌改用普通间距，
     * 新封面从旁边接上，不用从屏幕外飞一大段。
     */
    fun gapDp(): Float = if (opacity.value <= MSCS_COVER_HIDDEN) minOf(gap.value, 16f) else gap.value
}

/** 封面的位置与切歌衔接：手指滑过去、按钮切歌、自动下一首都走同一段位移。 */
@Stable
private class MscsCoverPager(initial: MusicTrack, private val scope: CoroutineScope, private val playback: PlayerPlayback,
    private val spin: () -> MscsMotionValues) {
    var current by mutableStateOf(initial)
        private set
    /** 由近到远。比露出的多备一张，滑动时它已经加载好，跟着一起滑进来。 */
    var before by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var after by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var offset by mutableFloatStateOf(0f)
        private set
    var moving by mutableStateOf(false)
        private set
    private val turns = mutableStateMapOf<String, Animatable<Float, AnimationVector1D>>()
    private var job: Job? = null
    /** 刚滑走的几首；切歌预览生效前旧状态若短暂回弹，不当成又换了歌。 */
    private val stale = HashSet<String>()
    private var waiting: Job? = null

    private fun neighbors(forward: Boolean, spec: MscsCoverSpec) = mscsCoverNeighbors(playback.state.value.queue, current.id,
        playback.previewSwipeFrom(current, forward), forward, (if (forward) spec.after else spec.before) + 1)

    fun refresh(spec: MscsCoverSpec) {
        val displayedId = playback.rapidTrackSwitch.presentation.value?.track?.id ?: playback.state.value.currentTrack?.id
        if (moving || displayedId != null && displayedId != current.id) return
        before = neighbors(false, spec)
        after = neighbors(true, spec)
    }

    /** 离开正中的唱片还剩多少角度没转正。 */
    fun turn(id: String): Float = turns[id]?.value ?: 0f

    private fun straighten(old: MusicTrack) {
        val motion = spin()
        val angle = motion.spin() + turn(old.id)
        motion.rewindSpin()
        val left = angle - mscsNearestAngle(angle, 0f)
        if (abs(left) < .5f) { turns.remove(old.id); return }
        val rest = Animatable(left, visibilityThreshold = .1f)
        turns[old.id] = rest
        scope.launch {
            rest.animateTo(0f, if (ExperiencePreferences.options.reduceMotion) snap() else musicSpring(PHONE_PLAYER_TURN_STIFFNESS, .1f))
            if (turns[old.id] === rest) turns.remove(old.id)
        }
    }

    /** 页面看不见时换的歌直接放到正中，下次打开不再补一段滑动。 */
    private fun place(track: MusicTrack, spec: MscsCoverSpec) {
        job?.cancel()
        waiting?.cancel()
        stale.clear()
        turns.clear()
        spin().rewindSpin()
        offset = 0f
        speed = 0f
        moving = false
        current = track
        refresh(spec)
    }

    fun show(track: MusicTrack, direction: TrackTransitionDirection, spec: MscsCoverSpec, visible: Boolean = true) {
        if (track.id == current.id) {
            stale.clear()
            waiting?.cancel()
            if (track !== current) current = track
            return
        }
        if (!visible) { place(track, spec); return }
        if (track.id in stale) return
        val previousTrack = current
        val activeMix = if (spec.automix && !ExperiencePreferences.options.reduceMotion) {
            AutoMixSession.active.value?.takeIf {
                it.plan.from.sameAutoMixEntry(previousTrack) && it.plan.to.sameAutoMixEntry(track)
            }
        } else null
        advance(track, if (activeMix != null) 1 else if (direction == TrackTransitionDirection.PREVIOUS) -1 else 1)
        val next = neighbors(true, spec)
        val previous = neighbors(false, spec)
        if (offset < 0f) {
            after = next.filter { item -> before.firstOrNull()?.id != item.id || next.size == 1 }
            before = before.take(1) + previous.filter { item -> before.firstOrNull()?.id != item.id }.dropLast(1)
        } else {
            before = previous.filter { item -> after.firstOrNull()?.id != item.id || previous.size == 1 }
            after = after.take(1) + next.filter { item -> after.firstOrNull()?.id != item.id }.dropLast(1)
        }
        if (activeMix != null) followAutoMix(activeMix, spec)
        else settle(speed, spec.transitionMs, spec)
    }

    /** 封面开启 automix 后，自然过渡期间直接按听感曲线把新封面从 -1 推向 0，暂停即停、被打断再平滑收尾。 */
    private fun followAutoMix(transition: AutoMixTransition, cover: MscsCoverSpec) {
        job?.cancel()
        moving = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val drive = AutoMixVisualDrive(transition, 0f)
            val completed = drive.follow { clock ->
                offset = -(1f - drive.progress(clock))
                speed = 0f
            }
            if (completed || kotlin.math.abs(offset) <= .002f) {
                offset = 0f
                speed = 0f
                moving = false
                refresh(cover)
            } else {
                settle(0f, cover.transitionMs, cover)
            }
        }
    }

    /** 新歌换到正中，画面位置不变，只剩还没走完的那段；连着切时最多接两张的距离。 */
    private fun advance(track: MusicTrack, step: Int) {
        val old = current
        straighten(old)
        offset = (offset - step).coerceIn(-2f, 2f)
        current = track
        // 刚离开的那张一定紧挨在旁边，跳着选歌时也从眼前滑走。
        if (step > 0) { after = after.filter { it.id != track.id }; before = listOf(old) + before.filter { it.id != old.id && it.id != track.id } }
        else { before = before.filter { it.id != track.id }; after = listOf(old) + after.filter { it.id != old.id && it.id != track.id } }
    }

    private var speed = 0f

    private fun settle(velocity: Float, durationMs: Int?, cover: MscsCoverSpec, releaseTimeNanos: Long? = null) {
        job?.cancel()
        moving = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val motion = Animatable(offset, visibilityThreshold = .001f)
            val spec = when {
                ExperiencePreferences.options.reduceMotion || durationMs == 0 -> snap()
                durationMs == null -> musicSpring<Float>(220f, .001f)
                else -> tween(durationMs, easing = MscsCurve.SMOOTH.easing())
            }
            motion.animateToWithGestureHandoff(0f, spec, velocity, releaseTimeNanos) {
                offset = value
                speed = this.velocity
            }
            offset = 0f
            speed = 0f
            moving = false
            refresh(cover)
        }
    }

    fun grab() {
        job?.cancel()
        moving = true
        speed = 0f
    }

    fun drag(delta: Float) {
        val limited = if (offset + delta > 0f && after.isEmpty() || offset + delta < 0f && before.isEmpty()) delta * .3f else delta
        offset = (offset + limited).coerceIn(-1f, 1f)
    }

    /** choose 给出往哪边切，velocity 以“张”每秒计，只用来接上收尾动画；松手后由宿主等动画停稳再切音轨。 */
    fun release(velocity: Float, spec: MscsCoverSpec, releaseTimeNanos: Long? = null, choose: (Boolean, Boolean) -> Int) {
        val step = choose(before.isNotEmpty(), after.isNotEmpty())
        val target = if (step > 0) after.first() else if (step < 0) before.first() else null
        if (target != null) {
            stale += current.id
            stale -= target.id
            advance(target, step)
            // 先让宿主进入视觉预览，封面、标题、背景与歌词同步动画，全部停稳后再真正切音轨。
            playback.requestSwipeTrack(target, step > 0)
            waiting?.cancel()
            waiting = scope.launch {
                delay(1_200)
                stale.clear()
                val displayed = playback.rapidTrackSwitch.presentation.value?.track ?: playback.state.value.currentTrack
                if (displayed != null && displayed.id != current.id)
                    show(displayed, if (step > 0) TrackTransitionDirection.PREVIOUS else TrackTransitionDirection.NEXT, spec)
                else refresh(spec)
            }
        }
        // 抬手当帧就继续滑，不等播放器换歌。
        settle(velocity, null, spec, releaseTimeNanos)
    }
}

/**
 * 可左右滑动、可换切歌方式的封面。每一张都套上同样的阴影和描边，只有正在播的那张跟着旋转、缩放；
 * 开合途中旁边的封面按进度淡掉，只留中间这张飞行。
 */
@Composable
internal fun MscsCover(spec: MscsCoverSpec, look: MscsCoverLook, env: MscsEnvironment, presence: () -> Float, gestures: Modifier,
    motion: MscsMotionValues, face: @Composable (Boolean, () -> Float, Modifier) -> Unit) {
    val track by env.playback.collectPlaybackState { it.currentTrack }
    val direction by env.playback.collectPlaybackState { it.trackTransitionDirection }
    val library by env.playback.collectPlaybackState { HostCoverState(it.queue, it.shuffle, it.repeatMode) }
    val rapid by env.playback.rapidTrackSwitch.presentation.collectAsStateWithLifecycle()
    val current = track ?: PlayerWarmupTrack
    val visualTrack by rememberPlayerVisualTrack(current, env.playback.rapidTrackSwitch, env.playback.state)
    val coverTarget = if (spec.automix) autoMixArtworkTrack(visualTrack) else visualTrack
    val scope = rememberCoroutineScope()
    val latestMotion by rememberUpdatedState(motion)
    val pager = remember(env.playback) { MscsCoverPager(coverTarget, scope, env.playback) { latestMotion } }
    val latestSpec by rememberUpdatedState(spec)
    // 其他元素绑定的切歌过渡进度直接读封面的位置，同一帧取同一个数。
    DisposableEffect(env, pager) {
        val source = { 0f - pager.offset }
        env.trackShift.attach(source)
        onDispose { env.trackShift.detach(source) }
    }
    val latestLook by rememberUpdatedState(look)
    val turnScale = LocalMscsTurnScale.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val handoffActive by remember(env) { derivedStateOf { env.visible } }
    LaunchedEffect(pager, coverTarget) {
        pager.show(coverTarget, rapid?.direction ?: direction, latestSpec, env.visible)
    }
    LaunchedEffect(pager, library.queue, library.shuffle, library.repeatMode, spec, pager.current.id, coverTarget.id) {
        pager.refresh(spec)
    }
    // 封面作为切歌视觉等待方登记到宿主：动画彻底滑到位并上屏后再放行真实切歌。
    LaunchedEffect(env.playback.rapidTrackSwitch, pager, handoffActive, lifecycle) {
        if (handoffActive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            env.playback.rapidTrackSwitch.attachVisual(pager)
            try { awaitCancellation() } finally { env.playback.rapidTrackSwitch.detachVisual(pager) }
        }
    }
    LaunchedEffect(env.playback.rapidTrackSwitch, pager, handoffActive, rapid?.token, rapid?.phase) {
        val request = rapid ?: return@LaunchedEffect
        if (!handoffActive || request.phase != RapidTrackSwitchPhase.SETTLING) return@LaunchedEffect
        do {
            snapshotFlow {
                !pager.moving && pager.current.id == request.track.id && abs(pager.offset) <= MSCS_COVER_HIDDEN
            }.first { it }
            withFrameNanos { }
            withFrameNanos { }
        } while (pager.moving || pager.current.id != request.track.id || abs(pager.offset) > MSCS_COVER_HIDDEN)
        env.playback.rapidTrackSwitch.visualSettled(pager, request.token)
    }
    PlayerHighFrameRateWhile { pager.moving }
    // 没指定切歌方式时，能滑动的封面按滑动切换。
    val transition = if (spec.swipe && spec.transition == MscsTrackTransition.FADE) MscsTrackTransition.SLIDE else spec.transition
    val swipe = if (!spec.swipe || !env.runtime.controls.artworkSwipe) Modifier else Modifier.pointerInput(pager) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            env.router.onPager = true
            if (!env.context.transition.interactive) return@awaitEachGesture
            val page = (size.width + latestLook.gapDp().dp.toPx()).coerceAtLeast(1f)
            val slop = viewConfiguration.touchSlop
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            val release = GestureReleaseVelocity(down.uptimeMillis, density, stablePlayerSettlement = true)
            var sampled = down.position
            var sampledTime = down.uptimeMillis
            var dragging = false
            fun sample(time: Long, position: Offset) {
                tracker.addPosition(time, position)
                release.moved(time, position.x - sampled.x)
                sampled = position
                sampledTime = time
            }
            try {
                while (true) {
                    // 接管前让里面的按钮先判断，接管后一直跟到抬手，不再被它们打断。
                    val event = awaitPointerEvent(if (dragging) PointerEventPass.Initial else PointerEventPass.Main)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1 || env.router.held ||
                        !dragging && (change.isConsumed || !change.pressed)) break
                    val time = change.uptimeMillis
                    val previous = sampled
                    for (past in change.historical)
                        if (past.uptimeMillis > sampledTime && past.uptimeMillis < time) sample(past.uptimeMillis, past.position)
                    var tail = change.position - sampled
                    if (!change.pressed) tail = tail.copy(x = release.finalDelta(time, tail.x))
                    sample(time, sampled + tail)
                    val total = sampled - down.position
                    if (!dragging) when (verticalSlopIntent(total.y, total.x, slop)) {
                        0 -> continue
                        1 -> {
                            dragging = true
                            pager.grab()
                            pager.drag(-(total.x - if (total.x > 0f) slop else -slop) / page)
                        }
                        // 偏竖向的划动留给开歌词和收起。
                        else -> break
                    } else pager.drag(-(sampled.x - previous.x) / page)
                    change.consume()
                    if (change.pressed) continue
                    val raw = tracker.calculateVelocity().x
                    val intent = release.released(time, raw, true)
                    dragging = false
                    pager.release(-release.settlingVelocity(time, raw, true) / page, latestSpec, gestureReleaseTimeNanos(time)) { previous, next ->
                        mscsCoverRelease(-total.x / density, -intent / density, previous, next) }
                    break
                }
            } finally { if (dragging) pager.release(0f, latestSpec) { _, _ -> 0 } }
        }
    }
    val slides = transition == MscsTrackTransition.SLIDE
    Box(gestures.then(swipe), propagateMinConstraints = true) {
        val far = if (slides) Int.MAX_VALUE else 1
        val ahead = pager.after.take(far).mapIndexed { index, item -> index + 1 to item }
        // 远处的几张已经在另一侧出现时不再重复；紧挨着的那张留着，往回滑才接得上。
        val behind = pager.before.take(far).mapIndexed { index, item -> -index - 1 to item }
            .filter { (slot, item) -> slot == -1 || ahead.none { it.second.id == item.id } }
        val shownIds = HashSet<String>()
        (listOf(0 to pager.current) + ahead + behind).forEach { (slot, item) ->
            val repeated = !shownIds.add(item.id)
            // 键跟着歌曲走，滑到正中的封面不会重新加载；同一首歌两边都出现时再区分左右。
            key(item.id, if (repeated) slot else 0) {
                Box(Modifier.zIndex(if (slot == 0) 1f else -abs(slot).toFloat()).graphicsLayer {
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    val distance = slot - pager.offset
                    val away = abs(distance)
                    val near = away.coerceAtMost(1f)
                    val limit = if (distance > 0f) spec.after else spec.before
                    // 停稳时只露出约定的张数，再往外的一张随滑动渐渐出现。
                    val reach = if (slides) (limit + 1f - away).coerceIn(0f, 1f) else 1f
                    val beside = look.opacity.value.coerceIn(0f, 1f)
                    if (slot != 0 && (!spec.atRest && !pager.moving || reach <= 0f || near >= 1f && beside <= MSCS_COVER_HIDDEN)) { alpha = 0f; return@graphicsLayer }
                    var shown = 1f
                    when (transition) {
                        MscsTrackTransition.SLIDE -> {
                            translationX = distance * (size.width + look.gapDp().dp.toPx() / turnScale())
                            val scale = motionLerp(1f, look.scale.value, near)
                            scaleX = scale
                            scaleY = scale
                            // 越远越淡：每远一张再乘一次。
                            shown = motionLerp(1f, beside, near) *
                                (if (away > 1f) beside.pow(away - 1f) else 1f) * (if (slot == 0) 1f else reach)
                        }
                        MscsTrackTransition.FLIP -> {
                            cameraDistance = 14f * density
                            rotationY = distance * 180f
                            shown = if (near <= .5f) 1f else 0f
                        }
                        MscsTrackTransition.SCALE -> {
                            val scale = 1f - .18f * near
                            scaleX = scale
                            scaleY = scale
                            shown = 1f - near
                        }
                        MscsTrackTransition.FADE, MscsTrackTransition.NONE -> shown = 1f - near
                    }
                    alpha = if (slot == 0) shown else shown * ((presence() - .7f) / .3f).coerceIn(0f, 1f)
                }, propagateMinConstraints = true) {
                    CompositionLocalProvider(LocalHostElementTrack provides HostElementTrack(item, 0)) {
                        val turn = remember(pager, item.id) { { pager.turn(item.id) } }
                        face(slot == 0, turn, Modifier)
                    }
                }
            }
        }
    }
}
