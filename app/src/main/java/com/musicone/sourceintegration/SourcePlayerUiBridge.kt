package com.musicone.sourceintegration

import com.musicone.playerpage.*
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.*
import com.musicone.playerstyle.*
import androidx.compose.ui.graphics.Color

/** MSCS 播放页的桥接对象，所有播放状态和操作最终还是由宿主统一执行。 */
internal class SourcePlayerUiBridge(
    val style: PlayerStyle,
    private val playback: MusicPlaybackRuntime,
    private val pack: MscsPackage,
    private val layout: State<String>,
    private val scene: State<MscsScene?>,
    private val onFailure: () -> Unit,
) {
    private val sourceInstance = style.instance
    private val sourceId = style.sourceId
    val form get() = when (layout.value) {
        "phonePortrait" -> PlayerPageForm.PHONE_PORTRAIT
        "phoneLandscape", "phoneLandscapeReverse" -> PlayerPageForm.PHONE_LANDSCAPE
        else -> PlayerPageForm.TABLET
    }
    val identity: Any get() = this
    private var following by mutableStateOf(true)
    private var held by mutableStateOf<MscsScene?>(null)
    /** 页面此刻画的场景。隐藏时停在最后一份，换歌换色不会立刻让看不见的页面重排。 */
    private val shown = derivedStateOf { if (following) scene.value else held ?: scene.value }
    val latestScene get() = scene.value
    private val sceneOpening = derivedStateOf { shown.value?.opening }

    /** 由常驻宿主在组合页面之前调用。 */
    fun follow(live: Boolean) {
        if (live == following) return
        if (!live) held = scene.value
        following = live
        if (live) held = null
    }

    /** 内存告急且页面没在显示时，放掉解好的自带图片。 */
    fun trimImages() = scene.value?.let { it.images.trim(); it.runtime?.assets?.trim() }

    /** 只换颜色或状态时结果相同，读取它的外层不跟着重组。 */
    val opening get() = requireNotNull(sceneOpening.value)
    /** 方案声明了深色文字时，系统栏图标也要用深色。 */
    private val dark = derivedStateOf { scene.value?.contentColor?.let { it.luminance() < .5f } == true }
    val darkContent get() = dark.value
    private fun barDark(which: String): Boolean {
        val layout = scene.value?.layout as? org.json.JSONObject
        return when (layout?.optJSONObject("systemBars")?.optString(which)) {
            "dark" -> true
            "light" -> false
            "auto" -> (scene.value?.baseColor?.luminance() ?: 0f) > .4f
            else -> darkContent
        }
    }
    private val status = derivedStateOf { barDark("status") }
    private val navigation = derivedStateOf { barDark("navigation") }
    val darkStatus get() = status.value
    val darkNavigation get() = navigation.value
    val motionReadiness = SourcePlayerLayoutReadiness()
    private var failure by mutableStateOf<String?>(null)
    fun reportMotionFailure(message: String) {
        failure = message.ifBlank { "音源播放页加载失败" }
        motionReadiness.markFailed()
        onFailure()
    }

    @Composable
    fun Content(transition: PlayerPageTransition, safeDrawingInsets: PlayerPageInsets, dismiss: () -> Unit,
        sharedElement: @Composable (PlayerSharedElement, Modifier, @Composable () -> Unit) -> Unit,
        onReady: () -> Unit, host: SourcePlayerHostMotion) {
        // 这里只订阅、不在组合里读整份状态：补上播放地址、进度和出声变化都不带动整页重组。
        val state = playback.state.collectAsStateWithLifecycle()
        val progress = playback.playbackProgress.collectAsStateWithLifecycle()
        val activity = playback.playbackActivity.collectAsStateWithLifecycle()
        val favorites = LocalMusicFavorites.current
        val queue = LocalPlayerQueueState.current
        val trackId by playback.collectPlaybackState { it.currentTrack?.id }
        val latestTransition by rememberUpdatedState(transition)
        val latestInsets by rememberUpdatedState(safeDrawingInsets)
        val latestDismiss by rememberUpdatedState(dismiss)
        val latestSharedElement by rememberUpdatedState(sharedElement)
        val latestFavorite by rememberUpdatedState(favorites)
        val menu = LocalMainSourcePlaylistSongMenu.current
        val latestMenu by rememberUpdatedState(menu)
        val latestDensity by rememberUpdatedState(LocalDensity.current.density)
        val scope = rememberCoroutineScope()
        val seekGesture = remember(this) { SourcePlayerSeekGesture(playback, scope) }
        val queueDrag = remember(this, queue) { SourcePlayerQueueDrag(queue) }
        val dismissDrag = remember(this) { SourcePlayerDismissDrag() }
        val lyrics = remember(this) { SourcePlayerLyricsController(scope) }
        val latestHost by rememberUpdatedState(host)
        val latestPresentation by rememberUpdatedState(LocalPhonePlayerPresentation.current)
        var pageCoordinates by remember(this) { mutableStateOf<LayoutCoordinates?>(null) }
        // 切歌或卸载时结束未完成的预览与拖动，不把半截手势留给下一首或下一个页面。
        DisposableEffect(this, trackId) { onDispose { seekGesture.dispose(); queueDrag.cancel() } }
        DisposableEffect(this) { onDispose { dismissDrag.cancel(latestDismiss) } }
        HighRefreshRateWhile(seekGesture.previewing)
        LaunchedEffect(transition.interactive) { if (!transition.interactive) { seekGesture.endPreview(); queueDrag.cancel() } }
        val lyricsPending by playback.collectPlaybackState { it.lyricLoadState == LyricLoadState.LOADING && it.currentTrack?.lyrics.isNullOrEmpty() }
        lyrics.Drive(lyricsPending)
        val favoriteState = remember(state) { derivedStateOf { state.value.currentTrack?.id in latestFavorite.state.ids } }
        val timelineState by remember(state, progress, activity) {
            derivedStateOf { sourcePlayerTimeline(state.value, progress.value, activity.value) }
        }
        val lyricsState by rememberSourcePlayerLyrics(playback, state)
        val audioInfoState = rememberSourcePlayerAudioInfo()
        var settingsOpen by remember(this) { mutableStateOf(false) }
        // 页面收起后留着，设置面板不能留在别的页面上。
        LaunchedEffect(transition.interactive) { if (!transition.interactive) settingsOpen = false }
        val context = remember(this) {
            /**
             * 返回 false 表示本页实例已被替换（音源包重载、卸载或换了主音源），或页面正在开合、已经出错，
             * 此刻不接受操作；调用方静默忽略。手指动作随时会落在开合途中，不能当成错误抛出。
             * 包页面会在 graphicsLayer／绘制阶段读取宿主状态，那里抛异常会直接闪退整个应用，
             * 所以实例失效只让读取返回最后一份状态、操作不执行，等下一次组合换上新页面。
             * 主音源的播放页也承载其他音源的歌曲，这里不要求当前歌曲属于本音源。
             */
            fun checkCurrent(interactive: Boolean = false): Boolean {
                check(Looper.myLooper() == Looper.getMainLooper()) { "播放器页面操作必须在主线程执行" }
                if (sourceId != null && SourcePackageController.current()?.running(sourceId) !== sourceInstance) return false
                val current = playback.state.value
                return !interactive || sourcePlayerAcceptsInput(latestTransition.interactive, current.playerExpanded, failure != null)
            }
            // 菜单、队列、详情页打开时不接手下拉收起与歌词开合手势。
            fun gestureBlocked() = latestMenu?.expanded == true || latestMenu?.visible == true ||
                queue.visible || latestHost.relatedOpen || latestPresentation?.menuLocks?.active == true
            object : PlayerPageContext, PlayerLyricsDataAccess, PlayerAudioInfoAccess, PlayerBackdropAccess,
                PlayerPageComponentsAccess, PlayerPageSettingsAccess, PlayerClockAccess {
                @Composable override fun rememberClock(smooth: Boolean): PlayerClock =
                    rememberHostPlayerTime(latestTransition.progress > 0f, smooth)
                @Composable override fun Clock(modifier: Modifier, color: Color?) {
                    val playing by playback.collectPlaybackState { it.currentTrack }
                    val preview by playback.rapidTrackSwitch.presentation.collectAsStateWithLifecycle()
                    val current = preview?.track ?: playing ?: return
                    HostPlayerClockFace(latestTransition.progress > 0f, current, color, modifier)
                }
                override val components by lazy { HostPlayerComponents(this, playback) }
                override val hasSettings get() = style.hasSettings
                override fun openSettings() { if (hasSettings && checkCurrent(true)) settingsOpen = true }
                override val lyricsData get(): PlayerLyrics { checkCurrent(); return lyricsState }
                override val audioInfo get(): PlayerAudioInfo? { checkCurrent(); return audioInfoState.value }
                @Composable override fun Backdrop(modifier: Modifier) {
                    checkCurrent()
                    val playing by playback.collectPlaybackState { it.currentTrack }
                    val preview by playback.rapidTrackSwitch.presentation.collectAsStateWithLifecycle()
                    val current = preview?.track ?: playing ?: return
                    SourcePlayerBackdropContent(current, latestTransition.interactive || latestTransition.opening,
                        { playback.rapidTrackSwitch.presentation.value?.direction ?: playback.state.value.trackTransitionDirection }, modifier)
                }
                override val favorite get(): Boolean { checkCurrent(); return favoriteState.value }
                override val timeline get(): PlayerPageTimeline { checkCurrent(); return timelineState }
                override val form get() = this@SourcePlayerUiBridge.form
                override val safeDrawingInsets get(): PlayerPageInsets { checkCurrent(); return latestInsets }
                override val transition get() = latestTransition
                override fun dismiss() { if (checkCurrent()) latestDismiss() }
                override fun onFailure(message: String) { if (checkCurrent()) reportMotionFailure(message) }
                override val actions: PlayerPageActions get() {
                    checkCurrent()
                    val expectedTrack = playback.state.value.currentTrack?.id
                    val expectedGeneration = playback.playbackProgress.value.generation
                    fun action(block: () -> Unit) {
                        if (!checkCurrent(true)) return
                        check(playback.state.value.currentTrack?.id == expectedTrack &&
                            playback.playbackProgress.value.generation == expectedGeneration) { "播放页操作所属歌曲已切换" }
                        block()
                    }
                    fun menuBlocked() = latestMenu?.expanded == true || latestMenu?.visible == true
                    fun checkSeek(trackId: String, generation: Long, positionMs: Long): Long {
                        val current = playback.state.value
                        require(sourcePlayerSeekMatches(trackId, generation, current.currentTrack?.id, playback.playbackProgress.value)) { "播放进度已过期" }
                        val duration = current.currentTrack?.durationMs ?: 0L
                        require(duration > 0L && positionMs in 0L..duration) { "播放位置不在歌曲范围内" }
                        return duration
                    }
                    return object : PlayerPageActions, PlayerSeekPreviewActions,
                        PlayerQueueGestureActions, PlayerTrackMenuActions, PlayerDismissGestureActions,
                        HostDismissRelease {
                    override fun dismissDragStart(): Boolean {
                        // 打开途中也能往回拉，不必等页面完全展开。
                        if (!checkCurrent() || !playback.state.value.playerExpanded || failure != null) return false
                        return !gestureBlocked() && !queueDrag.active && !lyrics.motion.dragging &&
                            dismissDrag.start(latestHost)
                    }
                    override fun dismissDrag(deltaPx: Float) { if (checkCurrent()) dismissDrag.drag(deltaPx) }
                    override fun dismissDragEnd(velocityPxPerSecond: Float) {
                        // 实例失效时不提交收起，只撤回拖动。
                        if (!checkCurrent()) { dismissDrag.cancel(latestDismiss); return }
                        dismissDrag.end(velocityPxPerSecond, latestDensity, onDismiss = latestDismiss)
                    }
                    override fun dismissDragReleased(intentVelocity: Float, settlingVelocity: Float, slopPx: Float, releaseTimeNanos: Long) {
                        if (!checkCurrent()) { dismissDrag.cancel(latestDismiss); return }
                        dismissDrag.end(intentVelocity, latestDensity, settlingVelocity, slopPx, releaseTimeNanos, latestDismiss)
                    }
                    override fun dismissDragCancel() { checkCurrent(); dismissDrag.cancel(latestDismiss) }
                    override fun togglePlay() = action { playback.togglePlay() }
                    override fun next() = action { playback.requestNext() }
                    override fun previous() = action { playback.requestPrevious() }
                    override fun seekTo(trackId: String, generation: Long, positionMs: Long) = action {
                        val duration = checkSeek(trackId, generation, positionMs)
                        seekGesture.commit(trackId, generation, timelineState.positionMs, positionMs, duration)
                    }
                    override fun previewSeek(trackId: String, generation: Long, positionMs: Long?) {
                        // 结束预览属于收尾，页面已不可操作或已切歌时也允许执行。
                        if (positionMs == null) { checkCurrent(); seekGesture.endPreview(); return }
                        action { seekGesture.preview(trackId, positionMs, checkSeek(trackId, generation, positionMs)) }
                    }
                    override fun queueDragStart(): Boolean {
                        if (!checkCurrent(true)) return false
                        return !menuBlocked() && !dismissDrag.active && queueDrag.start()
                    }
                    override fun queueDrag(deltaPx: Float) { if (checkCurrent()) queueDrag.drag(deltaPx) }
                    override fun queueDragEnd(velocityPxPerSecond: Float) {
                        if (!checkCurrent()) { queueDrag.cancel(); return }
                        queueDrag.end(velocityPxPerSecond, latestDensity, blocked = menuBlocked() || !latestTransition.interactive)
                    }
                    override fun queueDragCancel() { checkCurrent(); queueDrag.cancel() }
                    override fun openTrackMenu(left: Float, top: Float, right: Float, bottom: Float,
                        lyricOffset: Boolean): Boolean {
                        if (!checkCurrent(true)) return false
                        val current = playback.state.value.currentTrack ?: return false
                        val target = latestMenu ?: return false
                        if (!playerTrackMenuEnabled(current, lyricOffset)) return false
                        val anchor = sourcePlayerAnchorInRoot(pageCoordinates, left, top, right, bottom) ?: return false
                        target.open(current, anchor, fromLyricsTitle = lyricOffset)
                        return true
                    }
                    override fun cyclePlaybackMode() = action { playback.cyclePlaybackMode() }
                    override fun selectQuality(id: String) = action {
                        val quality = sourcePlayerQualityOptions(playback.state.value).firstOrNull { it.qualityId == id }
                        requireNotNull(quality) { "音质不在当前可选目录中" }
                        playback.selectQuality(quality)
                    }
                    override fun refreshQualities() = action { playback.refreshQualityOptions() }
                    override fun openQueue() = action { queue.open() }
                    override fun toggleFavorite() = action { playback.state.value.currentTrack?.let(latestFavorite.toggle) }
                    override fun retryLyrics() = action { playback.retryLyrics() }
                    }
                }
                @Composable override fun Lyrics(modifier: Modifier) {
                    checkCurrent()
                    val shown by playback.collectPlaybackState { HostLyricsState(it.currentTrack, it.lyricLoadState, it.trackTransitionDirection) }
                    val current = shown.track ?: return
                    val window = com.musicone.playerstyle.LocalMscsLyricWindow.current
                    if (window != null) {
                        com.musicone.playerstyle.MscsNativeLyrics(window, this, modifier, shown, playback)
                        return
                    }
                    // 原生歌词组件保留时间、寻焦与滚动实现，包仅决定区域和主题。
                    CompositionLocalProvider(LocalPlayerVisible provides latestTransition.interactive) {
                        PlayerSyncedLyricsContent(current, shown.loadState, playback, modifier,
                            active = latestTransition.interactive, followPlayback = latestTransition.interactive,
                            trackTransitionDirection = shown.direction)
                    }
                }
                @Composable override fun SharedElement(element: PlayerSharedElement, modifier: Modifier,
                    content: @Composable () -> Unit) {
                    checkCurrent()
                    require(element in opening.sharedElements) { "该联动元素未在播放页声明中启用" }
                    latestSharedElement(element, modifier, content)
                }
            }
        }
        if (failure == null) key(context) {
            // 记录包页面根坐标，关联菜单锚点由此从页面坐标换算到根坐标。
            Box(Modifier.fillMaxSize().onGloballyPositioned { pageCoordinates = it }) {
                MscsRenderer(pack, requireNotNull(shown.value), context, host.motion, playback,
                    overlayOpen = host.relatedOpen || settingsOpen)
                // 留着的页面再次打开时回执会被清空，这里读它才能重新报到。
                if (!motionReadiness.reported) SideEffect { onReady() }
                if (settingsOpen) PlayerSettingsDialog(style) { settingsOpen = false }
            }
        } else Surface(Modifier.fillMaxSize()) {
            SideEffect { motionReadiness.markFailed(); onReady() }
            Column(Modifier.absolutePadding(safeDrawingInsets.left, safeDrawingInsets.top,
                safeDrawingInsets.right, safeDrawingInsets.bottom).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("音源播放页暂不可用", style = MaterialTheme.typography.titleLarge)
                Text(failure.orEmpty())
                Button(onClick = dismiss) { Text("返回") }
            }
        }
    }
}

/** 只有完全展开、没有出错的播放页才接受操作。 */
internal fun sourcePlayerAcceptsInput(interactive: Boolean, expanded: Boolean, failed: Boolean): Boolean =
    interactive && expanded && !failed
