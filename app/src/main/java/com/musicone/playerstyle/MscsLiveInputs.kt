package com.musicone.playerstyle

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.musicone.ExperiencePreferences
import com.musicone.sourceintegration.collectPlaybackState

private val pathSignal = Regex("""@path\.([a-zA-Z0-9_][a-zA-Z0-9_.-]*)\.(x|y|angle|length|normalX|normalY)""")
internal data class MscsPathPoint(val x: Float, val y: Float, val angle: Float, val length: Float, val normalX: Float, val normalY: Float)

private val smoothSources = setOf("@progress.smooth", "@player.position")
private val liveSources = smoothSources + tempoSources + setOf("@player.duration", "@player.playing", "@player.seeking",
    "@player.seekPosition", "@time.elapsed", "@time.delta", "@window.width", "@window.height",
    "@window.aspectRatio", "@screen.density", "@system.fontScale", "@system.refreshRate", "@system.reduceMotion",
    "@player.favorite", "@cover.luminance", "@cover.contrast", "@audio.available", "@player.queueSize", "@player.local", "@player.index")
private val geometry = Regex("""@element\.([A-Za-z0-9_][A-Za-z0-9_.-]*)\.(left|top|right|bottom|width|height|centerX|centerY|textWidth|textHeight|baseline|lineCount|overflow)""")
internal fun isMscsLiveSignal(name: String) = name in liveSources || name.startsWith("@timeline.") && name.substringAfter('.').matches(MscsName) || stereoIndex(name) != null || name.startsWith("@path.") && pathSignal.matches(name) || name.startsWith("@element.") && geometry.matches(name)

/** 只有当前形态显式订阅时才创建。位置在绘制阶段读取，禁止反向写入布局约束。 */
internal class MscsLiveInputs(used: Set<String>) {
    var timelines: Map<String, MscsPlayhead> = emptyMap()
    var seek: MscsProgressSeek? = null
    var coverLuminance by mutableFloatStateOf(0f)
    var coverContrast by mutableFloatStateOf(0f)
    var elapsed by mutableFloatStateOf(0f)
    var delta by mutableFloatStateOf(0f)
    var values: (String) -> Float? = { null }
    private val fields = used.mapNotNull { name -> geometry.matchEntire(name)?.let { name to it.groupValues } }.toMap()
    private val paths = used.mapNotNull { name -> pathSignal.matchEntire(name)?.let { name to it.groupValues } }.toMap()
    val samples = paths.values.associate { it[1] to mutableStateOf<MscsPathPoint?>(null) }
    val boxes = fields.values.associate { it[1] to mutableStateOf(Rect.Zero) }
    val metrics = fields.values.filter { it[2] in setOf("textWidth","textHeight","baseline","lineCount","overflow") }
        .associate { it[1] to mutableStateOf<Map<String, Float>>(emptyMap()) }
    fun read(key: String): Float? {
        timelines[key]?.let { return it.position }
        paths[key]?.let { part ->
            val v = samples.getValue(part[1]).value ?: return 0f
            return when (part[2]) {
                "x" -> v.x
                "y" -> v.y
                "normalX" -> v.normalX
                "normalY" -> v.normalY
                "angle" -> v.angle
                else -> v.length
            }
        }
        val parts = fields[key] ?: return values(key)
        val box = boxes.getValue(parts[1]).value
        return when (parts[2]) {
            "left" -> box.left
            "top" -> box.top
            "right" -> box.right
            "bottom" -> box.bottom
            "width" -> box.width
            "height" -> box.height
            "centerX" -> box.center.x
            "centerY" -> box.center.y
            else -> metrics[parts[1]]?.value?.get(parts[2]) ?: 0f
        }
    }
}

@Composable
internal fun BindMscsLiveInputs(env: MscsEnvironment, used: Set<String>, visible: Boolean, layout: Any?) {
    val live = remember(env, used) { MscsLiveInputs(used) }
    env.live = live
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val reduced = ExperiencePreferences.options.reduceMotion
    if (used.any { it in smoothSources }) live.seek = newMscsProgressSeek(env)
    if (remember(used) { used.any { it.startsWith("@timeline.") } }) {
        live.timelines = rememberMscsPlayheads(layout as? org.json.JSONObject, used, env, visible && resumed, reduced)
    }
    val hz = LocalView.current.display?.refreshRate ?: 0f
    val fixed = env.runtime.simulatedTime
    if (fixed != null) live.elapsed = fixed.toFloat()
    if (fixed == null && visible && resumed && !reduced && ("@time.elapsed" in used || "@time.delta" in used)) LaunchedEffect(live, hz) {
        var previous = withFrameNanos { it }
        val gate = MscsFrameGate(hz)
        var elapsed = live.elapsed.toDouble()
        var published = elapsed
        while (true) {
            val now = withFrameNanos { it }
            val dt = (now - previous).coerceAtLeast(0L) / 1e6
            elapsed += dt
            if (gate.publish(dt)) {
                live.delta = (elapsed - published).toFloat()
                live.elapsed = elapsed.toFloat()
                published = elapsed
            }
            previous = now
        }
    }
    val channels = remember(used) { used.mapNotNull { name -> stereoIndex(name)?.let { name to it } }.toMap() }
    val stereo = if (channels.isNotEmpty()) rememberMscsStereo(visible && resumed && !reduced &&
        LocalMscsFixedHost.current == null && env.signals.timeline.value.advancing) else null
    val tempo = if (used.any { it in tempoSources }) rememberMscsTempo(env, visible && resumed && !reduced) else null
    val preview = if (used.any { it in smoothSources || it == "@player.seeking" || it == "@player.seekPosition" })
        env.playback.seekPreview.position.collectAsState() else null
    val playing = if ("@player.playing" in used) env.playback.collectPlaybackState { it.isPlaying } else null
    val index = if ("@player.index" in used) {
        val queue by env.playback.collectPlaybackState { it.queue }
        val track by env.playback.collectPlaybackState { it.currentTrack?.id }
        remember(queue, track) { queue.indexOfFirst { it.id == track }.toFloat() }
    } else null
    val count = if ("@player.queueSize" in used) env.playback.collectPlaybackState { it.queue.size } else null
    val local = if ("@player.local" in used) env.playback.collectPlaybackState { it.currentTrack?.source == com.musicone.MusicSource.LOCAL } else null
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    live.values = { key ->
        fun target() = env.runtime.simulatedSeek ?: env.runtime.scriptDrag?.target(env.context.timeline) ?: preview?.value
        when (key) {
            "@audio.bpm" -> tempo?.bpm ?: 0f
            "@audio.phase" -> tempo?.phase ?: 0f
            "@audio.confidence" -> tempo?.confidence ?: 0f
            "@time.elapsed" -> live.elapsed
            "@time.delta" -> live.delta
            "@window.width" -> config.screenWidthDp.toFloat()
            "@window.height" -> config.screenHeightDp.toFloat()
            "@window.aspectRatio" -> config.screenWidthDp.toFloat() / config.screenHeightDp.coerceAtLeast(1)
            "@screen.density" -> density.density
            "@system.fontScale" -> density.fontScale
            "@system.refreshRate" -> hz
            "@system.reduceMotion" -> if (reduced) 1f else 0f
            "@cover.luminance" -> live.coverLuminance
            "@cover.contrast" -> live.coverContrast
            "@player.favorite" -> if (env.context.favorite) 1f else 0f
            "@player.index" -> index ?: -1f
            "@player.queueSize" -> count?.value?.toFloat() ?: 0f
            "@player.local" -> if (local?.value == true) 1f else 0f
            "@player.playing" -> if (playing?.value == true) 1f else 0f
            "@player.seeking" -> if (target() != null || env.runtime.seeking) 1f else 0f
            "@player.seekPosition" -> target()?.toFloat() ?: -1f
            "@player.duration" -> env.signals.timeline.value.durationMs.toFloat()
            "@progress.smooth", "@player.position" -> {
                val duration = env.signals.timeline.value.durationMs.coerceAtLeast(0L).toFloat()
                val pos = target()?.toFloat()?.coerceIn(0f, duration)
                val fraction = if (pos != null && duration > 0) pos / duration else live.seek?.fraction() ?: 0f
                if (key == "@player.position") fraction * duration else fraction
            }
            else -> channels[key]?.let { stereo?.value?.get(it) ?: 0f }
        }
    }
}

/** 仅离屏检查时读取标量，跳过文案、脚本源码和图片。 */
internal fun mscsProbe(env: MscsEnvironment, used: Set<String>): org.json.JSONObject {
    val values = org.json.JSONObject()
    used.asSequence().filter { !it.startsWith("@item.") && !it.startsWith("@self.") &&
        (isMscsLiveSignal(it) || mscsSignalSupported(it) || it.startsWith("@state.") || it in stageSources) }
        .take(96).forEach { key ->
            when (val v = env.runtime.controls.resolve(key, env)) {
                is Boolean -> values.put(key, v)
                is Number -> if (v.toDouble().isFinite()) values.put(key, v)
            }
        }
    return values
}

/** 用实际刷新周期偿还漏帧时间，只影响装饰时钟，不阻塞播放、手势或歌词。 */
internal class MscsFrameGate(hz: Float) {
    private val budget = if (hz > 0f) 1000.0 / hz else Double.POSITIVE_INFINITY
    private var debt = 0.0
    fun publish(delta: Double): Boolean {
        if (!budget.isFinite()) return true
        if (debt >= budget) {
            debt -= budget
            return false
        }
        debt = (debt + delta - budget).coerceIn(0.0, budget)
        return true
    }
}
