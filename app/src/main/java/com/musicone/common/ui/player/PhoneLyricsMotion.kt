package com.musicone

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// 仅横屏歌词使用；竖屏展开为 160，页眉为 180，见 moveToTarget。
internal const val PHONE_LYRICS_OPEN_STIFFNESS = 300f

/** 管理手机播放页歌词和顶部页眉的展开/收起进度与速度，中途反向时无缝衔接。 */
@Stable
internal class PhoneLyricsMotion(initiallyVisible: Boolean, private val scope: CoroutineScope? = null,
    private val frameDriver: LyricFrameDriver? = null,
    private val onMotionStart: () -> Unit = {}) {
    val spatialTravel = PhoneLyricsSpatialTravel()
    val listEdge = PhoneLyricsListEdge()
    val lyrics = Animatable(if (initiallyVisible) 1f else 0f, visibilityThreshold = .0005f)
    val header = Animatable(if (initiallyVisible) 1f else 0f, visibilityThreshold = .0005f)
    val entranceAlpha = Animatable(1f)
    private var openingTimedOut = false
    private var entranceDeadlineNanos = Long.MAX_VALUE
    internal val openingDeadlineNanos get() =
        if (openingAlignment != null) entranceDeadlineNanos else Long.MAX_VALUE
    private var lyricsVelocity = 0f
    private var headerVelocity = 0f
    private var dragReleaseTimeNanos: Long? = null
    // 窗口偏移由这两项参与计算；边界透明度缓存依赖其变化通知。
    var dragTravelPx by mutableFloatStateOf(1f)
    var controlsSpacePx by mutableFloatStateOf(0f)
    private var animationJob: Job? = null
    private var entranceRecovery: Job? = null
    private var directGestureRevision = -1
    private var directGestureTarget = false
    private var dragOrigin = LyricsDragPosition(0f, 0f)
    private var dragged by mutableStateOf<LyricsDragPosition?>(null)
    var dragging by mutableStateOf(false)
        private set
    var draggingTowardClose by mutableStateOf(false)
        private set
    private var previousDragProgress = 0f
    var gestureRevision by mutableIntStateOf(0)
        private set
    var openingAlignment by mutableStateOf<CompletableDeferred<Unit>?>(null)
        private set
    val lyricsProgress get() = dragged?.lyrics ?: lyrics.value
    val headerProgress get() = dragged?.header ?: header.value
    val visibleLyricsVelocity get() = lyricsVelocity
    val visibleHeaderVelocity get() = headerVelocity
    // 按歌词窗口的实际移动行程算入场进度，避免页眉还没让出空间时列表就提前补滚。
    val entranceProgress get() = phoneLyricsEntranceProgress(windowOffsetPx, dragTravelPx)
    val windowOffsetPx get() = phoneLyricsSpatialWindowOffset(dragTravelPx, lyricsProgress,
        headerProgress, if (spatialTravel.compactHeightPx > 0f) {
            spatialTravel.compactHeightPx + controlsSpacePx
        } else 0f, spatialTravel.softnessPx)
    val windowVelocityPxPerSecond: Float get() {
        val interval = 1f / 120f
        val compact = if (spatialTravel.compactHeightPx > 0f) spatialTravel.compactHeightPx + controlsSpacePx else 0f
        val next = phoneLyricsSpatialWindowOffsetRaw(dragTravelPx,
            lyricsProgress + visibleLyricsVelocity * interval,
            headerProgress + visibleHeaderVelocity * interval, compact, spatialTravel.softnessPx)
        val current = phoneLyricsSpatialWindowOffsetRaw(dragTravelPx, lyricsProgress,
            headerProgress, compact, spatialTravel.softnessPx)
        return (next - current) / interval
    }

    fun openingFailed(request: CompletableDeferred<Unit>) {
        if (openingAlignment === request) openingTimedOut = true
    }

    private suspend fun prepareEntrance(): Boolean {
        val ready = CompletableDeferred<Unit>()
        openingTimedOut = false
        entranceDeadlineNanos = System.nanoTime() + PHONE_PLAYER_TURN_PREPARATION_MILLIS * 1_000_000L
        openingAlignment = ready
        try {
            if (withTimeoutOrNull(PHONE_PLAYER_TURN_PREPARATION_MILLIS) { ready.await(); true } != true)
                openingTimedOut = true
            if (openingTimedOut) LyricDisplayDiagnostics.recovery("歌词展开准备超时", ready)
            return !openingTimedOut
        } finally { if (openingAlignment === ready) {
            openingAlignment = null
            entranceDeadlineNanos = Long.MAX_VALUE
        } }
    }

    /**
     * 回到前台的兜底：开合停在与请求不符的静止位置、或入场透明度停在半途，直接归到目标端点。
     * 仍在动画或拖动中不干预；卡住的准备任务（静止却未到位）一并取消。
     */
    suspend fun repairAfterResume(visible: Boolean) {
        if (dragging || dragged != null || lyrics.isRunning || header.isRunning || entranceAlpha.isRunning) return
        val target = if (visible) 1f else 0f
        if (lyrics.value == target && header.value == target && entranceAlpha.value == 1f) return
        LyricDisplayDiagnostics.recovery("回到前台歌词开合未到位", this)
        entranceRecovery?.cancel()
        animationJob?.cancel()
        animationJob = null
        openingAlignment = null
        entranceDeadlineNanos = Long.MAX_VALUE
        lyricsVelocity = 0f
        headerVelocity = 0f
        lyrics.snapTo(target)
        header.snapTo(target)
        entranceAlpha.snapTo(1f)
    }

    /** 页面已不可见时直接复位，避免紧接着重新打开时续播隐藏中的歌词收起动画。 */
    suspend fun resetWhileHidden(visible: Boolean = false) {
        entranceRecovery?.cancel()
        animationJob?.cancel()
        animationJob = null
        openingAlignment = null
        entranceDeadlineNanos = Long.MAX_VALUE
        entranceAlpha.snapTo(1f)
        dragged = null
        dragging = false
        draggingTowardClose = false
        directGestureRevision = -1
        dragReleaseTimeNanos = null
        lyricsVelocity = 0f
        headerVelocity = 0f
        lyrics.snapTo(if (visible) 1f else 0f)
        header.snapTo(if (visible) 1f else 0f)
    }

    /** 横屏歌词开合：复用歌词的进度和速度，不可见的竖屏页眉直接同步到目标值。 */
    suspend fun moveLandscape(visible: Boolean, travel: Float, animate: Boolean = true) = withLyricMotionFrames(frameDriver) {
        if (lyricsProgress != (if (visible) 1f else 0f)) onMotionStart()
        val currentJob = currentCoroutineContext()[Job]
        if (animationJob !== currentJob) animationJob?.cancel()
        animationJob = currentJob
        val target = if (visible) 1f else 0f
        val prepared = if (visible && lyricsProgress == 0f && dragged == null && animate) prepareEntrance() else true
        dragged?.let { lyrics.snapTo(it.lyrics) }
        dragged = null
        dragging = false
        draggingTowardClose = false
        directGestureRevision = -1
        openingAlignment = null
        header.snapTo(target)
        if (!prepared) {
            entranceRecovery?.cancel()
            entranceAlpha.snapTo(0f)
            lyrics.snapTo(target)
            entranceAlpha.animateTo(1f, musicMotion(240))
        } else {
            recoverEntrance(this)
            if (!animate || ExperiencePreferences.options.reduceMotion) lyrics.snapTo(target)
            else lyrics.animateTo(target,
                musicSpring(stiffness = if (visible) PHONE_LYRICS_OPEN_STIFFNESS else 210f,
                    visibilityThreshold = .05f / travel.coerceAtLeast(1f)),
                initialVelocity = lyricsVelocity) { lyricsVelocity = velocity }
        }
        lyricsVelocity = 0f
        headerVelocity = 0f
    }

    private fun captureSpatialTravelAtRest() {
        if ((lyricsProgress == 0f && headerProgress == 0f) ||
            (lyricsProgress == 1f && headerProgress == 1f)) spatialTravel.capture()
    }

    fun beginDrag() {
        onMotionStart()
        directGestureRevision = -1
        captureSpatialTravelAtRest()
        dragOrigin = LyricsDragPosition(lyricsProgress, headerProgress)
        animationJob?.cancel()
        scope?.let(::recoverEntrance)
        dragReleaseTimeNanos = null
        lyricsVelocity = 0f
        headerVelocity = 0f
        dragged = dragOrigin
        dragging = true
        previousDragProgress = dragOrigin.lyrics
        draggingTowardClose = dragOrigin.lyrics >= 1f
    }

    fun dragTo(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (kotlin.math.abs(p - previousDragProgress) > .012f) {
            draggingTowardClose = p < previousDragProgress
            previousDragProgress = p
        }
        val h = lyricsDragHeaderProgress(p, dragOrigin.lyrics, dragOrigin.header)
        dragged = LyricsDragPosition(p, h)
    }

    fun finishDrag(velocityY: Float = 0f, releaseTimeNanos: Long = System.nanoTime()) {
        val travel = dragTravelPx.coerceAtLeast(1f)
        val p = lyricsProgress
        val vLyrics = (-velocityY / travel).coerceIn(-6f, 6f)
        lyricsVelocity = vLyrics
        headerVelocity = lyricsDragHeaderVelocity(p, dragOrigin.lyrics, dragOrigin.header, vLyrics)
        dragging = false
        draggingTowardClose = false
        dragReleaseTimeNanos = releaseTimeNanos
        gestureRevision++
    }

    /** 松手瞬间立刻启动收尾动画并接管速度和时间戳，避免外部状态回调再重复触发一次。 */
    fun settleDrag(visible: Boolean, velocityY: Float, releaseTimeNanos: Long = System.nanoTime()) {
        finishDrag(velocityY, releaseTimeNanos)
        val animationScope = scope ?: return
        directGestureRevision = gestureRevision
        directGestureTarget = visible
        animationJob = animationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            moveTo(visible, fromGesture = true)
        }
    }

    fun settlingGesture(visible: Boolean): Boolean =
        directGestureRevision == gestureRevision && directGestureTarget == visible && animationJob?.isActive == true

    suspend fun moveTo(visible: Boolean, exitAlignment: Deferred<Unit>? = null,
        prepareOpening: Boolean = false, fromGesture: Boolean = false) = withLyricMotionFrames(frameDriver) {
        val target = if (visible) 1f else 0f
        if (lyricsProgress != target || headerProgress != target) onMotionStart()
        val currentJob = currentCoroutineContext()[Job]
        if (animationJob !== currentJob) animationJob?.cancel()
        animationJob = currentJob
        if (!fromGesture) directGestureRevision = -1
        // 只有从完全关闭状态展开时才等待退场对齐，手势中途松手不阻塞。
        if (lyricsProgress == 0f) exitAlignment?.await()
        // 从完全关闭态打开时先等屏外歌词准备好；中途反向或手势释放则直接从当前位置继续。
        val prepared = if (prepareOpening && visible && lyricsProgress == 0f && dragged == null)
            prepareEntrance() else true
        captureSpatialTravelAtRest()
        val releaseTimeNanos = if (dragged != null) dragReleaseTimeNanos else null
        dragReleaseTimeNanos = null
        dragged?.let {
            lyrics.snapTo(it.lyrics)
            header.snapTo(it.header)
            dragged = null
        }
        moveToTarget(visible, releaseTimeNanos, fade = !prepared)
    }

    private suspend fun moveToTarget(visible: Boolean, releaseTimeNanos: Long?, fade: Boolean = false) = coroutineScope {
        val target = if (visible) 1f else 0f
        if (!fade) recoverEntrance(this)
        launch {
            if (fade) {
                entranceRecovery?.cancel()
                entranceAlpha.snapTo(0f)
                lyrics.snapTo(target)
                entranceAlpha.animateTo(1f, musicMotion(240))
                lyricsVelocity = 0f
                return@launch
            }
            lyrics.animateToWithGestureHandoff(
                target,
                musicSpring(stiffness = if (visible) 160f else 300f,
                    visibilityThreshold = .0005f),
                initialVelocity = lyricsVelocity,
                releaseTimeNanos = releaseTimeNanos,
            ) { lyricsVelocity = velocity }
            lyricsVelocity = 0f
        }
        launch {
            // 页眉立即从当前位置和速度开始移动，不用等歌词滑到封面附近再动。
            header.animateToWithGestureHandoff(
                target,
                musicSpring(stiffness = 180f,
                    visibilityThreshold = .0005f),
                initialVelocity = headerVelocity,
                releaseTimeNanos = releaseTimeNanos,
            ) { headerVelocity = velocity }
            headerVelocity = 0f
        }
    }

    /** 超时淡入被新动画打断时，确保把透明度平滑恢复回 1，避免窗口一直透明。 */
    private fun recoverEntrance(scope: CoroutineScope) {
        entranceRecovery?.cancel()
        entranceRecovery = if (entranceAlpha.value < 1f) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (ExperiencePreferences.options.reduceMotion) entranceAlpha.snapTo(1f)
            else entranceAlpha.animateTo(1f, musicMotion(240))
        } else null
    }
}

@Composable
internal fun rememberPhoneLyricsMotion(
    visible: Boolean,
    exitAlignment: Deferred<Unit>? = null,
    pageVisible: Boolean = true,
    prepareOpening: Boolean = true,
    directOpening: () -> Boolean = { false },
): PhoneLyricsMotion {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val retained = LocalRetainedPhoneLyricsMotion.current
    val latestDirectOpening = androidx.compose.runtime.rememberUpdatedState(directOpening)
    val frameDriver = LocalLyricFrameDriver.current
    val retainSelection = LocalPhonePlayerTurn.current != null
    val presentation = LocalPhonePlayerPresentation.current
    val motion = remember(retained, frameDriver, presentation) {
        retained ?: PhoneLyricsMotion(visible, scope, frameDriver) {
            presentation?.turn?.followLayoutMotion(PhonePlayerPresentation.BodyKeys)
        }
    }
    val preparingTurn = presentation?.bodyMoving == true || presentation?.preparation?.preparing == true
    val fadingTurn = LocalPhonePlayerPresentation.current?.preparation?.fading == true
    val resumeSignal = rememberLyricResumeSignal()
    val latestVisible = androidx.compose.runtime.rememberUpdatedState(visible)
    val latestPageVisible = androidx.compose.runtime.rememberUpdatedState(pageVisible)
    LaunchedEffect(resumeSignal) {
        if (resumeSignal == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(LyricResumeRepairDelayMs)
        if (latestPageVisible.value && presentation?.bodyMoving != true && presentation?.preparation?.preparing != true)
            motion.repairAfterResume(latestVisible.value)
    }
    // 打开后偶发透明度停在半途且无动画在跑时自动拉回，防止歌词整页保持透明。
    LaunchedEffect(visible, pageVisible, motion.lyricsProgress, motion.entranceAlpha.value) {
        if (!visible || !pageVisible || motion.dragging || motion.lyrics.isRunning || motion.entranceAlpha.isRunning) return@LaunchedEffect
        if (motion.lyricsProgress >= 1f && motion.entranceAlpha.value < 1f) {
            kotlinx.coroutines.delay(LyricResumeRepairDelayMs)
            motion.repairAfterResume(latestVisible.value)
        }
    }
    LaunchedEffect(visible, exitAlignment, motion.gestureRevision, pageVisible, prepareOpening, preparingTurn, fadingTurn) {
        if (preparingTurn) return@LaunchedEffect
        // 开关请求与对应的列表对齐逻辑绑定在同一个 LaunchedEffect 里，反向时一起取消。
        if (!pageVisible) motion.resetWhileHidden(visible && retainSelection)
        else if (fadingTurn) motion.resetWhileHidden(visible)
        else if (!motion.dragging && !motion.settlingGesture(visible)) {
            motion.moveTo(visible, exitAlignment, prepareOpening = prepareOpening && !latestDirectOpening.value())
        }
    }
    return motion
}

private data class LyricsDragPosition(val lyrics: Float, val header: Float)

/** 手势从当前画面出发，两个端点精确归位，中途原路返回不会产生位置跳变。 */
internal fun lyricsDragHeaderProgress(progress: Float, start: Float, header: Float): Float = when {
    progress == start -> header
    progress < start -> header * progress / start
    else -> header + (1f - header) * (progress - start) / (1f - start)
}.coerceIn(0f, 1f)

/** 松手速度取自同一段手势映射，端点和反向起点也保留正确的导数。 */
internal fun lyricsDragHeaderVelocity(progress: Float, start: Float, header: Float, velocity: Float): Float {
    val closing = progress < start || progress == start && velocity < 0f
    val slope = if (closing) {
        if (start > 0f) header / start else 0f
    } else {
        if (start < 1f) (1f - header) / (1f - start) else 0f
    }
    return slope * velocity
}

internal fun phoneLyricsEntranceProgress(offsetPx: Float, travelPx: Float): Float =
    (1f - offsetPx / travelPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
