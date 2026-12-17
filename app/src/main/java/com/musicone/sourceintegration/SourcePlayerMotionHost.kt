package com.musicone.sourceintegration
import com.musicone.playerpage.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.*
import com.musicone.playerstyle.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/** 按当前生效播放器准备开合；只有跟随模式才依赖主音源。 */
@Composable
internal fun rememberSourcePlayerMotion(playback: MusicPlaybackRuntime, motion: PageMotion,
    presentation: PhonePlayerPresentation, mainSource: MusicSource): SourcePlayerUiBridge? {
    val bridge = rememberSelectedPlayer(playback, presentation, mainSource.id)
    val allowLandscape = !PhonePlayerPreferences.disableLandscapePlayer &&
        (bridge == null || "phoneLandscape" in bridge.style.forms)
    val currentBridge = rememberUpdatedState(bridge)
    SideEffect {
        val returnsToNative = presentation.customPlayer && bridge == null && motion.phase == MotionPhase.SHOWN
        presentation.customPlayer = bridge != null
        // 自建页在打开期间失效会退回经典：它不维护原生转向状态，横屏下须按当前朝向重新初始化。
        if (returnsToNative) presentation.prepareOpen()
        presentation.customLandscapeAllowed = allowLandscape
        motion.waitForTarget = true
        motion.openingDurationOverride = bridge?.opening?.durationMillis
        motion.openingPreparationStarted = bridge?.let { it.motionReadiness::reset }
        motion.openingPreparationOverride = if (bridge != null) suspend { awaitCurrentPlayerReady(currentBridge, motion) } else null
        motion.prepareSharedAnchors = if (bridge == null && presentation.isPhone)
            presentation.openingAnchors::ready else null
    }
    return bridge
}

/** 准备期间切歌或更换实例时取消旧页等待，始终交接给当前真正应显示的页面。 */
private suspend fun awaitCurrentPlayerReady(current: State<SourcePlayerUiBridge?>, motion: PageMotion) {
    while (true) {
        val player = current.value ?: return
        val completed = coroutineScope {
            val ready = async {
                // 准备期间播放状态变化可能改变联动元素，每次都按当前布局核对。
                player.motionReadiness.awaitReady({ player.opening.sharedElements }, player::reportMotionFailure) {
                    val bounds = motion.sources[it.sourceAnchorKey()]?.bounds
                    bounds != null && bounds.width > 0f && bounds.height > 0f
                }
                // 留着的页面刚恢复订阅，等它换上最新的歌曲和进度再起飞。
                repeat(2) { withFrameNanos { } }
                true
            }
            val changed = async { snapshotFlow { current.value }.first { it !== player }; false }
            try {
                select<Boolean> { ready.onAwait { it }; changed.onAwait { it } }
            } finally { ready.cancel(); changed.cancel() }
        }
        if (completed) return
    }
}

/** 等待独立 ComposeView 里的包页面布局就绪，再放行播放页展开动画。 */
internal class SourcePlayerLayoutReadiness {
    /** 每次准备打开加一；留着的共享元素据此重新登记位置。 */
    var round by mutableIntStateOf(0)
        private set
    private var contentReady by mutableStateOf(false)
    private var failed by mutableStateOf(false)
    private val targets = mutableStateMapOf<PlayerSharedElement, Any>()

    val reported get() = contentReady

    fun reset() { round++; contentReady = false; failed = false; targets.clear() }
    fun markReady() { contentReady = true }
    fun markFailed() { failed = true }
    fun publish(element: PlayerSharedElement, owner: Any) { targets[element] = owner }
    fun remove(element: PlayerSharedElement, owner: Any) {
        if (targets[element] === owner) targets.remove(element)
    }

    suspend fun awaitReady(expected: Set<PlayerSharedElement>, onFailure: (String) -> Unit,
        sourceReady: (PlayerSharedElement) -> Boolean = { true }) = awaitReady({ expected }, onFailure, sourceReady)

    suspend fun awaitReady(expected: () -> Set<PlayerSharedElement>, onFailure: (String) -> Unit,
        sourceReady: (PlayerSharedElement) -> Boolean = { true }) {
        // 首次包载入并不是布局超时；错误页面也通过相同回执释放开页准备。
        snapshotFlow { contentReady }.first { it }
        if (failed) return
        val ready = withTimeoutOrNull(160L) {
            while (!failed && expected().let { !targets.keys.containsAll(it) || !it.all(sourceReady) }) withFrameNanos { }
            true
        } == true
        if (!ready && !failed) onFailure("音源播放页缺少已声明的共享元素：" +
            expected().filter { it !in targets || !sourceReady(it) }.joinToString { it.name })
    }
}

/** 只有从迷你条展开的页面才能接原生玻璃；手机横屏的玻璃随展开一起转向。 */
internal fun PlayerPageOpening.usesGlass(): Boolean = glass && !pageFade

/** 副本画当前歌曲；播放键跟随交接中冻结的播放状态，与迷你条起点一致。状态在这里订阅，不带动整个页面。 */
@Composable
private fun SourcePlayerBarCopyFor(motion: PageMotion, element: PlayerSharedElement, playback: MusicPlaybackRuntime) {
    val state by playback.collectPlaybackState { it.currentTrack to it.isPlaying }
    val track = state.first ?: return
    val anchor = motion.sourceSnapshot[element.sourceAnchorKey()] ?: motion.sources[element.sourceAnchorKey()]
    val playing = LocalPlayerControlHandoff.current?.displayedPlaying(state.second) ?: state.second
    SourcePlayerBarCopy(element, track, playing, anchor?.textSizeSp ?: 0f)
}

/** 菜单宿主要整份播放状态；单独订阅，状态变化时页面内容不跟着重组。 */
@Composable
private fun SourcePlayerMenus(playback: MusicPlaybackRuntime, content: @Composable (Boolean) -> Unit) {
    val state by playback.state.collectAsStateWithLifecycle()
    PlayerRelatedMenuHost(state, playback, content)
}

@Composable
private fun SourcePlayerQualityOverlay(quality: SourcePlayerQualityMenu, playback: MusicPlaybackRuntime, motion: PageMotion) {
    val state by playback.state.collectAsStateWithLifecycle()
    quality.Overlay(state, playback, motion)
}

/** 自建播放页的动画宿主：按音源声明走整页淡入或从迷你条展开，共享宿主开合进度。 */
@Composable
internal fun SourcePlayerMotionHost(motion: PageMotion, bridge: SourcePlayerUiBridge, viewModel: MusicPlaybackRuntime,
    dismiss: () -> Unit, transitionBackdrop: PlayerTransitionBackdrop? = null) {
    val presentation = LocalPhonePlayerPresentation.current
    val rotation = presentation?.customRotation ?: 0
    val safeDrawingInsets = sourcePlayerSafeDrawingInsets(rotation)
    key(bridge.identity) {
        val opening = bridge.opening
        val glass = opening.usesGlass()
        val phone = presentation?.isPhone == true
        val flight = rememberSourcePlayerFlight(motion, rotation, phone)
        LaunchedEffect(motion.phase) {
            if (motion.phase == MotionPhase.SHOWN || motion.phase == MotionPhase.HIDDEN) flight.flight?.complete()
        }
        val lyricsTurn = rememberSourcePlayerTurn(presentation.takeIf { phone }, motion)
        val handoff = remember { SourcePlayerTurnHandoff() }
        DisposableEffect(presentation, handoff, flight.flight) {
            val takeOver = { handoff.begin(flight.flight); Unit }
            presentation?.customDismiss = takeOver
            onDispose { if (presentation?.customDismiss === takeOver) presentation.customDismiss = null }
        }
        val quality = rememberSourcePlayerQualityMenu(true)
        val favorites = LocalMusicFavorites.current
        var lastOpeningProgress by remember { mutableFloatStateOf(motion.value) }
        // 整页淡出时进度停在开页终点；从迷你条展开时收起也按真实进度回到 0，由包安排退场。
        val pageProgress = if (motion.phase == MotionPhase.HIDDEN) 0f else if (motion.wantsOpen || !opening.pageFade) motion.value else lastOpeningProgress
        SideEffect { if (motion.wantsOpen) lastOpeningProgress = motion.value }
        DisposableEffect(motion) {
            // 外部页不读取原生目标；新实例也不能继承上一实例或上一形态的目标。
            motion.targets.clear()
            onDispose { motion.targets.clear() }
        }
        Box(Modifier.fillMaxSize().onGloballyPositioned { motion.updateHost(it.boundsInRoot()) }
            // 玻璃和横屏轮廓需要整页表面作为展开终点；整页淡入时保持“外部页不登记原生目标”。
            .then(if (glass || !opening.pageFade && (rotation != 0 || handoff.turning)) Modifier.motionAnchor(motion, "surface", true, hideDuringMotion = false) else Modifier)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .graphicsLayer {
                alpha = if (opening.pageFade) motion.value.coerceIn(0f, 1f)
                    // 准备期包页面尚未布局，不能先在迷你条位置露出空白背景。
                    else if (motion.phase == MotionPhase.PREPARING) 0f else 1f
            }) {
            // 与原生播放页共用关联菜单宿主：菜单按锚点弹出，歌手／专辑详情在播放页内部入栈，返回回到菜单。
            CompositionLocalProvider(LocalPhonePlayerRotation provides rotation) {
            SourcePlayerMenus(viewModel) { relatedOpen ->
            val track by viewModel.collectPlaybackState { it.currentTrack }
            // 玻璃在包页面下方、按物理窗口绘制，包页面展开前段背景透明时透出；共享元素仍在包页面里，不被玻璃盖住。
            val current = track
            if (glass && current != null) SourcePlayerFlightScope(flight) {
                SourcePlayerGlassLayer(motion, transitionBackdrop, current, rotation)
            }
            Box(Modifier.fillMaxSize().then(quality?.snapshot() ?: Modifier)) {
            PhoneCustomPlayerRotationHost(rotation, animated = false) {
                Box(Modifier.fillMaxSize().sourcePlayerSurfaceReveal(motion, enabled = !opening.pageFade, flight)) {
                CompositionLocalProvider(LocalHostLyricsTurn provides lyricsTurn, LocalSourcePlayerTurnHandoff provides handoff,
                    LocalSourcePlayerQualityMenu provides quality?.state) {
                bridge.Content(
                    PlayerPageTransition(pageProgress, motion.wantsOpen,
                        motion.phase == MotionPhase.SHOWN, ExperiencePreferences.options.reduceMotion),
                    safeDrawingInsets, dismiss,
                    sharedElement = { element, modifier, content ->
                    val shared = opening.barParticipates && element in opening.sharedElements
                    val barCopy: (@Composable () -> Unit)? = if (shared && opening.barCrossfade &&
                        element != PlayerSharedElement.ARTWORK) {
                        { SourcePlayerBarCopyFor(motion, element, viewModel) }
                    } else null
                    SourcePlayerSharedContent(motion, bridge.motionReadiness, element, rotation,
                        shared, opening, modifier, flight, barCopy, content)
                    }, onReady = bridge.motionReadiness::markReady,
                    host = SourcePlayerHostMotion(motion, rotation, relatedOpen, flight.flight, handoff),
                )
                }
                }
            }
            }
            if (quality != null) SourcePlayerQualityOverlay(quality, viewModel, motion)
            // 迷你条整体让位给玻璃后，收藏与下一首沿原生方式在原位淡出。
            if (glass && current != null) SourcePlayerFlightScope(flight) {
                FlyingMiniPlayerAccessories(motion, current.id in favorites.state.ids)
            }
            }
            }
        }
    }
}
