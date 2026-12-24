package com.musicone.playerstyle

import androidx.compose.animation.*
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.musicone.*
import com.musicone.sourceintegration.collectPlaybackState
import kotlinx.coroutines.delay

/** 液晶视口不注册返回回调。导航只接受布局上声明的操作。 */
@Composable
internal fun MscsViewport(spec: MscsViewportSpec, env: MscsEnvironment, modifier: Modifier) {
    val nav = env.runtime.navigation
    val anchor = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val frame = nav.top
    val page = frame?.let { spec.pages[it.id] }
    val interactive by remember(env) { derivedStateOf { env.shown } }
    val enabled = interactive && !env.router.blocked
    val script = env.runtime.program?.let { if (it.logic) null else rememberScriptSession(it, enabled) }
    val catalog = if (page != null) rememberMscsMenuCatalog(env) else null
    var retry by remember(frame) { mutableIntStateOf(0) }
    val content = if (page != null && catalog != null) rememberMscsRows(page, frame, catalog, enabled, retry) else null
    val trackId by env.playback.collectPlaybackState { it.currentTrack?.id }
    LaunchedEffect(nav, trackId) {
        if (nav.seekTrack != trackId) {
            nav.seekTarget = null
            nav.seekTrack = trackId
        }
    }
    LaunchedEffect(nav, spec.pages.keys) {
        if (nav.stack.any { it.id !in spec.pages }) nav.playing()
    }
    LaunchedEffect(nav, enabled, script, nav.touches, spec.idleMs, frame, nav.mode) {
        if (enabled && script == null && spec.idleMs > 0 && (frame != null || nav.mode != "playing")) {
            delay(spec.idleMs)
            nav.playing()
        }
    }
    LaunchedEffect(nav, enabled, script, nav.touches, spec.dimMs) {
        if (enabled && script == null && spec.dimMs > 0) { delay(spec.dimMs); nav.dimmed = true }
    }
    LaunchedEffect(nav, enabled, script, nav.touches, nav.mode, spec.overlayMs) {
        if (enabled && script == null && nav.mode == "volume") { delay(spec.overlayMs); nav.show("playing") }
    }
    fun host(action: String) {
        parseMscsAction(action)?.let { env.perform(listOf(it), anchor[0]) }
    }
    fun move(delta: Int) {
        if (frame != null) {
            val size = content?.rows?.size ?: 0
            if (size > 0) frame.cursor = (frame.cursor + delta).coerceIn(0, size - 1)
        } else if (nav.mode == "seek") {
            val now = env.context.timeline
            if (now.durationMs <= 0L) return
            val start = nav.seekTarget?.takeIf { nav.seekTrack == now.trackId } ?: now.positionMs
            val next = (start + delta * spec.seekSeconds * 1000L).coerceIn(0L, now.durationMs)
            nav.seekTarget = next
            nav.seekTrack = now.trackId
            env.context.actions.seekTo(now.trackId, now.generation, next)
        } else {
            nav.show("volume")
            host(if (delta > 0) "volume:up" else "volume:down")
        }
    }
    fun execute(action: String) {
        when {
            action.startsWith("push:") -> action.substringAfter(':').takeIf { it in spec.pages }?.let { nav.push(it) }
            action == "nav:home" -> if (spec.home in spec.pages) nav.home(spec.home) else nav.playing()
            action == "nav:playing" -> nav.playing()
            action == "nav:back" -> nav.back()
            action == "nav:menu" -> when {
                frame != null -> nav.back()
                nav.mode != "playing" -> nav.playing()
                else -> if (spec.home in spec.pages) nav.home(spec.home) else nav.playing()
            }
            action == "nav:light" -> nav.dimmed = !nav.dimmed
            action == "nav:shuffle" -> {
                val tracks = catalog?.songs ?: env.playback.state.value.queue
                if (tracks.isNotEmpty()) {
                    (env.playback as? MusicPlaybackRuntime)?.playPlaylist(libraryPlaylist("mscs-shuffle", "随机播放", tracks), shuffle = true)
                    nav.playing()
                }
            }
            action == "nav:next" -> move(1)
            action == "nav:previous" -> move(-1)
            action == "nav:select" -> if (frame == null) {
                val index = spec.modes.indexOf(nav.mode)
                nav.show(spec.modes[(index + 1) % spec.modes.size])
            } else Unit
            action in MSCS_NAV_ACTIONS -> { nav.playing(); nav.show(action.substringAfter(':')) }
            action.startsWith("event:") -> Unit
            else -> host(action)
        }
    }
    fun select(index: Int) {
        if (!enabled || frame == null || content == null || frame !== nav.top) return
        val row = content.rows.getOrNull(index)
        when {
            row == null -> retry++
            row.key != null -> nav.push(frame.id, row.key)
            row.track != null -> {
                if (content.source == "queue") env.playback.playTrack(row.track)
                else (env.playback as? MusicPlaybackRuntime)?.playPlaylistTrack(
                    libraryPlaylist("mscs-selection", content.title, content.tracks), row.track)
                nav.playing()
            }
            row.action.isNotBlank() -> execute(row.action)
        }
    }
    if (script != null && env.runtime.program.lyricInputs) BindScriptLyrics(script, env)
    if (script != null) LaunchedEffect(trackId) { script.input("track") }
    DisposableEffect(nav, env) { onDispose { nav.dispatch = {} } }
    SideEffect {
        nav.count = content?.rows?.size ?: 0
        if (frame != null && nav.count > 0 && frame.cursor >= nav.count) frame.cursor = nav.count - 1
        if (script != null) {
            script.variable = env.runtime.controls::setScriptVariable
            script.valid = { env.shown && !env.router.blocked && enabled }
            script.snapshot = { name ->
                val top = nav.top
                val row = if (top === frame) content?.rows?.getOrNull(top?.cursor ?: -1) else null
                val now = env.context.timeline
                val song = env.playback.state.value.currentTrack
                listOf(name, top?.id.orEmpty(), nav.mode, top?.cursor ?: 0, nav.count,
                    row?.action.orEmpty(), row?.label.orEmpty(), row?.detail.orEmpty(), nav.stack.size,
                    now.positionMs, now.durationMs, spec.idleMs, spec.overlayMs, spec.seekSeconds,
                    song?.title.orEmpty(), song?.artists.orEmpty(), "playing" in env.active,
                    env.signals.value("@audio.level"), System.currentTimeMillis()) + scriptInputs(env) +
                    env.playback.state.value.let { playerPlaybackMode(it.shuffle, it.repeatMode).name } +
                    if (env.runtime.program.stageInputs) listOf(env.signals.stage?.singer().orEmpty()) +
                        stageSources.map(env.signals::value) else emptyList()
            }
            script.apply = { op, arg ->
                when (op) {
                    "cursor" -> if (nav.count > 0) nav.top?.cursor = arg.toInt().coerceIn(0, nav.count - 1)
                    "back" -> nav.back()
                    "reset" -> if (arg in spec.pages) nav.home(arg) else nav.playing()
                    "push" -> if (arg in spec.pages) nav.push(arg)
                    "mode" -> if (arg in setOf("playing", "volume", "seek", "lyrics")) {
                        nav.playing()
                        nav.show(arg)
                    }
                    "row" -> if (frame === nav.top && frame != null) select(frame.cursor)
                    "seek" -> {
                        val now = env.context.timeline
                        if (now.durationMs > 0 && now.trackId == trackId) {
                            val position = arg.toLong().coerceIn(0L, now.durationMs)
                            nav.seekTarget = position
                            nav.seekTrack = now.trackId
                            env.context.actions.seekTo(now.trackId, now.generation, position)
                        }
                    }
                    "action" -> if (arg in setOf("playPause", "previous", "next", "queue", "playMode",
                            "settings", "dismiss", "volume:up", "volume:down", "nav:shuffle",
                            "haptic:tick", "haptic:light", "haptic:select", "haptic:confirm", "haptic:edge")) execute(arg)
                }
            }
        }
        nav.dispatch = { action ->
            if (enabled && frame === nav.top && env.shown && !env.router.blocked) {
                nav.touch()
                val button = action.removePrefix("nav:")
                // 菜单页按页面重映射；播放界面按当前显示模式重映射，转轮在各模式做什么由作品决定。
                val mapped = (if (frame != null) page?.bindings?.get(button) else spec.modeBindings[nav.mode]?.get(button)) ?: action
                if (script != null) script.input(mapped)
                else if (mapped == "nav:select" && frame != null) select(frame.cursor) else execute(mapped)
            }
        }
    }

    // 共用封面的菜单保持底板，避免开合时透出下层播放信息。
    val sharedMenu = page?.sharedArtwork == true
    val drawing = if (sharedMenu && env.runtime.program?.logic == false) {
        when {
            script?.opened == true -> script.marks.also { SideEffect { frame.lastDrawing = it } }
            !enabled || script != null -> frame.lastDrawing
            else -> emptyList()
        }
    } else script?.marks.orEmpty()
    Box(modifier.fillMaxSize().clip(RoundedCornerShape(spec.radius.dp)).onGloballyPositioned { anchor[0] = it }
        .graphicsLayer { alpha = if (sharedMenu) 1f else ((env.context.transition.progress - .88f) / .12f).coerceIn(0f, 1f) }) {
        val depth = nav.stack.size
        val duration = if (env.context.transition.reduceMotion) 0 else spec.slideMs
        AnimatedContent(frame, modifier = Modifier.fillMaxSize(), transitionSpec = {
            val forward = targetState != null && (initialState == null || initialState in nav.stack)
            val sign = if (forward) 1 else -1
            val motion = if (duration > 0) musicMotion<androidx.compose.ui.unit.IntOffset>(duration) else snap()
            (slideInHorizontally(motion) { it * sign } togetherWith slideOutHorizontally(motion) { -it * sign })
                .using(null)
        }, label = "菜单视口翻页") { target ->
            if (target != null) {
                val config = spec.pages[target.id] ?: return@AnimatedContent
                val last = remember(target) { arrayOfNulls<MscsMenuRows>(1) }
                if (target === frame) last[0] = content
                val rows = config.staticRows ?: last[0] ?: MscsMenuRows(config.title, emptyList())
                Box(Modifier.fillMaxSize()) {
                    MscsMenuSurface(spec, config, target, rows, env, depth) { index ->
                        if (target === frame) {
                            target.cursor = index
                            if (script != null) script.input("nav:select") else select(index)
                        }
                    }
                    val slot = config.artworkSlot
                    if (spec.snapArtwork && slot != null) {
                        val marks = if (target === frame) drawing else target.lastDrawing
                        if (marks.isNotEmpty()) ScriptCanvas(marks) { if (target === frame) script?.input(it) }
                        if (interactive) MscsPageArtwork(env, slot)
                    }
                }
            } else if (frame == null && nav.mode != "playing") MscsDisplayMode(spec, env)
        }
        if (!(spec.snapArtwork && sharedMenu) && drawing.isNotEmpty()) ScriptCanvas(drawing) { script?.input(it) }
        if (nav.dimmed) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .46f)))
    }
}
