package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.PlayerScreenCutout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.ExperiencePreferences
import com.musicone.PlayerPlayback
import com.musicone.PlayerQualityMenuState
import com.musicone.sourceintegration.HostPlayerComponents
import com.musicone.sourceintegration.LocalSourcePlayerQualityMenu
import com.musicone.sourceintegration.collectPlaybackState

/** 播放器的运行状态：跟随当前播放器，不随转屏、切歌重建。 */
@Stable
internal class MscsRuntime(val assets: MscsAssets, val page: MscsPageState, val signals: Set<String>,
    val mentioned: Set<String> = (MSCS_HOST_STATES + MSCS_HOST_FLAGS).toSet(), val program: ScriptProgram? = null,
    val formSignals: Map<String, Set<String>> = emptyMap()) {
    /** 手指正在拖进度；直条与环形共用。 */
    var seeking by mutableStateOf(false)
    var simulatedSeek: Long? = null
    var simulatedTime: Long? = null
    var inspect = false
    var probe: (() -> org.json.JSONObject)? = null
    var scriptDrag by mutableStateOf<ScriptDrag?>(null)
    /** 手指按住或拖动音量条。 */
    var volumeChanging by mutableStateOf(false)
    /** 当前自然过渡宿主状态（仅清单提及 automix* 时更新）。 */
    val navigation = MscsNavigation()
    val controls = MscsControls()
    var autoMixFlags by mutableStateOf<Set<String>>(emptySet())

    fun active(playing: Boolean, favorite: Boolean, dark: Boolean, synced: Boolean,
        cutout: Boolean = PlayerScreenCutout.bounds != null,
        autoMix: Set<String> = autoMixFlags): Set<String> {
        val flags = buildSet {
            if (dark) add("dark")
            if (synced) add("synced")
            if (seeking) add("seeking")
            if (volumeChanging) add("volumeChanging")
            if (cutout) add("cutout")
            addAll(autoMix)
            addAll(mscsActivePrefs(mentioned) { ExperiencePreferences.options })
        }
        return page.active(playing, favorite, flags).filterTo(LinkedHashSet()) {
            it in mentioned || it !in MSCS_HOST_STATES && it !in MSCS_HOST_FLAGS }
    }
}

/** 一次页面组合里，元素共用的状态、素材与操作入口。 */
@Stable
internal class MscsEnvironment(val context: PlayerPageContext, val playback: PlayerPlayback,
    val runtime: MscsRuntime, val signals: MscsSignals) {
    var live: MscsLiveInputs? = null
    val assets get() = runtime.assets
    val router = MscsDragRouter()
    val trackShift = MscsTrackShift()
    var active by mutableStateOf(emptySet<String>())
        internal set
    var trackKey by mutableStateOf<String?>(null)
        internal set
    internal var qualityMenu: PlayerQualityMenuState? = null
    internal var toPage: (LayoutCoordinates) -> Rect = { Rect.Zero }
    /** 收起完成前都算看得见；到底后循环动画与传感器停下。 */
    val visible get() = context.transition.progress > 0f
    val shown get() = context.transition.interactive
    /** 当前唱到的歌词句索引（无歌词或未开唱为 -1），供 when: "lyric" 换句动画订阅。 */
    val lyricIndex: Int get() {
        val lyrics = context.lyricsDataOrNull()?.takeIf { it.state == PlayerLyricsState.READY } ?: return -1
        return mscsLyricIndex(lyrics.lines.map { it.timeMs }, signals.timeline.value.positionMs + lyrics.lineLeadMs)
    }
    /** 手机竖屏：歌词开合用经典竖屏的那组弹簧。 */
    val stacked get() = context.form == PlayerPageForm.PHONE_PORTRAIT

    /** 依次执行声明的操作；锚点用于需要弹出位置的菜单。 */
    fun perform(actions: List<MscsAction>, anchor: LayoutCoordinates?) {
        if (!context.transition.interactive || router.blocked) return
        actions.forEach { action -> runCatching { perform(action, anchor) } }
    }

    private fun perform(action: MscsAction, anchor: LayoutCoordinates?) {
        val actions = context.actions
        when (action.name) {
            in MSCS_CUSTOM_ACTIONS -> runtime.controls.dispatch(action.name, this)
            "toggle" -> action.state?.let(runtime.page::toggle)
            "on" -> action.state?.let { runtime.page.set(it, true) }
            "off" -> action.state?.let { runtime.page.set(it, false) }
            "playPause" -> actions.togglePlay()
            "previous" -> actions.previous()
            "next" -> actions.next()
            "favorite" -> actions.toggleFavorite()
            "queue" -> actions.openQueue()
            "playMode" -> actions.cyclePlaybackMode()
            "settings" -> context.settingsAccessOrNull()?.openSettings()
            "dismiss" -> context.dismiss()
            "menu", "lyricOffset" -> anchor?.takeIf { it.isAttached }?.let(toPage)?.takeIf { it.width > 0f && it.height > 0f }?.let {
                actions.trackMenuOrNull()?.openTrackMenu(it.left, it.top, it.right, it.bottom, action.name == "lyricOffset") }
            "quality" -> openQuality(anchor)
            "seek" -> context.timeline.let { now ->
                if (now.durationMs > 0) actions.seekTo(now.trackId, now.generation,
                    (now.positionMs + action.seekMs).coerceIn(0L, now.durationMs)) }
            else -> if (action.name.startsWith("run:")) runtime.controls.runCommand(action.name.substringAfter(':'), this)
                else runtime.navigation.dispatch(action.name)
        }
    }

    private fun openQuality(anchor: LayoutCoordinates?) {
        val menu = qualityMenu ?: return
        val track = playback.state.value.currentTrack ?: return
        val bounds = anchor?.takeIf { it.isAttached }?.boundsInRoot() ?: return
        menu.open(track.id, bounds, bounds.center) { context.actions.selectQuality(it.qualityId); menu.dismiss() }
    }
}

internal val LocalMscsEnvironment = staticCompositionLocalOf<MscsEnvironment?> { null }

@Composable
internal fun rememberMscsEnvironment(scene: MscsScene, context: PlayerPageContext, playback: PlayerPlayback): MscsEnvironment? {
    val runtime = scene.runtime ?: return null
    val toPage = ((context as PlayerPageComponentsAccess).components as HostPlayerComponents).rememberPageRectMapper()
    val menu = LocalSourcePlayerQualityMenu.current
    val pageVisible by remember(context) { derivedStateOf { context.transition.progress > 0f } }
    val stageStyle = scene.elements.firstNotNullOfOrNull { it.spec.extras?.lyricStage }
    val used = runtime.formSignals[scene.form] ?: runtime.signals
    val signals = rememberMscsSignals(used, context, playback, pageVisible, stageStyle)
    val env = remember(runtime, context, playback, signals, used) {
        MscsEnvironment(context, playback, runtime, signals).also { it.active = scene.active; it.trackKey = playback.rapidTrackSwitch.presentation.value?.track?.id ?: playback.state.value.currentTrack?.id }
    }
    SideEffect {
        env.active = scene.active
        env.qualityMenu = menu
        env.toPage = toPage
    }
    if (remember(used) { used.any(::isMscsLiveSignal) }) BindMscsLiveInputs(env, used, pageVisible, scene.layout)
    if ("@cover.luminance" in used || "@cover.contrast" in used) {
        val color = scene.coverValues["@cover.average"] as? Int
        val foreground = scene.coverValues["@cover.onAverage"] as? Int
        SideEffect {
            env.live?.coverLuminance = if (color == null) 0f else (mscsContrast(color, -16777216) - 1f) * .05f
            env.live?.coverContrast = if (color != null && foreground != null) mscsContrast(color, foreground) else 0f
        }
    }
    if (runtime.inspect) androidx.compose.runtime.DisposableEffect(env) {
        runtime.probe = { mscsProbe(env, used) }
        onDispose { runtime.probe = null }
    }
    if (runtime.program?.logic == true) MscsLogicHost(env, runtime.program)
    MscsTrackKey(env)
    if (MSCS_TRACK_SHIFT in used) MscsTrackShiftDriver(env)
    return env
}

/** 换歌只更新这一个值，页面外层不重组。 */
@Composable
private fun MscsTrackKey(env: MscsEnvironment) {
    val trackId by env.playback.collectPlaybackState { it.currentTrack?.id }
    val preview by env.playback.rapidTrackSwitch.presentation.collectAsStateWithLifecycle()
    val key = preview?.track?.id ?: trackId
    SideEffect { env.trackKey = key }
}
