package com.musicone.playerstyle

import androidx.compose.runtime.*
import com.musicone.playerPlaybackMode
import com.musicone.sourceintegration.collectPlaybackState
import kotlinx.coroutines.flow.drop

/** 页面脚本只更新本地变量，生命周期和隔离服务沿用视口实现。 */
@Composable
internal fun MscsLogicHost(env: MscsEnvironment, program: ScriptProgram) {
    val enabled by remember(env) { derivedStateOf { env.shown && !env.router.blocked } }
    val session = rememberScriptSession(program, enabled) ?: return
    val track by env.playback.collectPlaybackState { it.currentTrack?.id }
    val playing by env.playback.collectPlaybackState { it.isPlaying }
    if (program.lyricInputs) BindScriptLyrics(session, env)
    SideEffect {
        session.variable = env.runtime.controls::setScriptVariable
        session.valid = { env.shown && !env.router.blocked }
        session.frameValues = {
            val target = env.runtime.simulatedSeek ?: env.runtime.scriptDrag?.target(env.context.timeline)
                ?: env.playback.seekPreview.position.value
            val now = env.context.timeline
            val progress = if (program.frames) env.live?.read("@progress.smooth") ?: 0f
                else com.musicone.playerProgressFraction(target ?: now.positionMs, now.durationMs)
            listOf(env.live?.elapsed ?: 0f, env.live?.delta ?: 0f, progress, target ?: "")
        }
        session.snapshot = { name ->
            val state = env.playback.state.value
            val song = state.currentTrack
            val now = env.context.timeline
            val nav = env.runtime.navigation
            listOf(name, nav.top?.id.orEmpty(), nav.mode, nav.top?.cursor ?: 0, nav.count, "", "", "", nav.stack.size,
                now.positionMs, now.durationMs, 0, 0, 0, song?.title.orEmpty(), song?.artists.orEmpty(),
                state.isPlaying, env.signals.value("@audio.level"), System.currentTimeMillis()) + scriptInputs(env) +
                playerPlaybackMode(state.shuffle, state.repeatMode).name +
                if (program.stageInputs) listOf(env.signals.stage?.singer().orEmpty()) +
                    stageSources.map(env.signals::value) else emptyList()
        }
    }
    DisposableEffect(env.runtime.controls, session) {
        val controls = env.runtime.controls
        controls.onCommand = { session.input("command:$it") }
        controls.onTimelineEnd = { session.input("animationEnd:$it") }
        onDispose { controls.onCommand = null; controls.onTimelineEnd = null }
    }
    if (program.frames) LaunchedEffect(session, env) {
        var next = 0f
        snapshotFlow { env.live?.elapsed ?: 0f }.drop(1).collect { time ->
            // 单次往返超过帧预算时给界面留出恢复时间，绝不积压过期帧。
            if (time >= next) {
                session.frame()
                next = time + program.lastCostMs
            }
        }
    }
    LaunchedEffect(session, track) { session.input("track") }
    LaunchedEffect(session, playing) { session.input("playback") }
    LaunchedEffect(session, env) {
        snapshotFlow { env.runtime.seeking || env.runtime.scriptDrag != null }.drop(1).collect {
            session.input(if (it) "seekStart" else "seekEnd")
        }
    }
}
