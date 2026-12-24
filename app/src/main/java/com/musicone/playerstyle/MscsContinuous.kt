package com.musicone.playerstyle

import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.*

/**
 * 转盘上的一块点按区：角度以正上方为 0、顺时针增大，可跨过 0 度（如 from 315 到 45）；
 * 半径比例 inner～outer 之外不命中。扇区数量、大小和操作全由作品决定。
 */
internal data class MscsSector(val from: Float, val to: Float, val inner: Float, val outer: Float,
    val tap: MscsAction?, val hold: MscsAction?, val repeat: MscsAction?) {
    fun contains(angle: Float, radius: Float): Boolean {
        if (radius < inner || radius > outer) return false
        val span = ((to - from) % 360f + 360f) % 360f
        val offset = ((angle - from) % 360f + 360f) % 360f
        return if (span == 0f) true else offset < span
    }
}

internal data class MscsInteraction(
    val kind: String, val step: Float, val inner: Float, val friction: Float, val snap: Float,
    val interval: Long, val haptic: String, val actions: Map<String, MscsAction>,
    val min: Float, val max: Float, val bounce: Float, val acceleration: Boolean,
    val sectors: List<MscsSector> = emptyList()
) {
    fun sectorAt(angle: Float, radius: Float) = sectors.firstOrNull { it.contains(angle, radius) }
}

/** 旧版四方向写法（top、topHold、leftRepeat…）只做兼容，统一翻译成四个 90 度扇区。 */
private val legacySectors = listOf("top" to -45f, "right" to 45f, "bottom" to 135f, "left" to 225f)
private const val MAX_SECTORS = 16
private val sectorKeys = setOf("from", "to", "inner", "outer", "tap", "hold", "repeat")
private val triggers = setOf("topHold", "leftHold", "rightHold", "bottomHold",
    "leftRepeat", "rightRepeat", "topRepeat", "bottomRepeat", "clockwise", "counterclockwise", "start", "move", "release", "cancel",
    "hold", "repeat", "tap", "top", "bottom", "left", "right", "positive", "negative", "fling")
private val kinds = setOf("rotate", "pan", "pinch", "hold", "fling", "scrub", "repeat")
internal fun validateMscsInteraction(element: JSONObject, type: String, scope: MscsExtendedScope, label: String) {
    if (element.has("draw")) {
        require(type == "shape")
        validateMscsDrawing(element.getJSONArray("draw"), scope)
    }
    // 忽略旧文件中未启用的预留字段。
    if (element.optJSONObject("gestures")?.keys()?.asSequence()?.none { it in kinds } != false) return
    require(type !in setOf("controls", "playPause", "volume", "progress", "lyrics", "queueList") &&
        !element.has("drag") && MscsGesture.entries.none { element.has(it.field) }) { "$label 手势冲突" }
    val g = element.getJSONObject("gestures")
    require(g.length() == 1 && g.keys().next() in kinds) { "$label 需要一种连续手势" }
    val obj = g.getJSONObject(g.keys().next())
    obj.keys().forEach { key ->
        when (key) {
            "step", "inner", "friction", "snap", "interval", "min", "max", "bounce" ->
                require(obj.opt(key) is Number || obj.optString(key).removePrefix("$") in scope.settings)
            "acceleration" -> require(obj.get(key) is Boolean)
            "sectors" -> {
                require(g.keys().next() == "rotate") { "$label 只有 rotate 支持 sectors" }
                val list = obj.getJSONArray(key)
                require(list.length() in 1..MAX_SECTORS) { "$label.sectors 需要 1～$MAX_SECTORS 个扇区" }
                repeat(list.length()) { index ->
                    val sector = list.getJSONObject(index)
                    sector.keys().forEach { require(it in sectorKeys) { "$label.sectors 不支持 $it" } }
                    for (edge in listOf("from", "to")) require(sector.opt(edge) is Number) { "$label.sectors[$index] 需要 from 和 to" }
                    for (edge in listOf("inner", "outer")) sector.opt(edge)?.let { require(it is Number && it.toDouble() in 0.0..1.0) }
                    for (name in listOf("tap", "hold", "repeat")) if (sector.has(name)) {
                        val action = requireNotNull(parseMscsAction(sector.getString(name))) { "$label.sectors[$index].$name 操作无效" }
                        require(action.state == null || action.state in scope.switches)
                    }
                }
            }
            "mode" -> require(obj.getString(key) == "relative")
            "haptic" -> require("haptic:" + obj.getString(key) in MSCS_CUSTOM_ACTIONS)
            else -> {
                require(key in triggers) { "$label 不支持的手势参数 $key" }
                val action = requireNotNull(parseMscsAction(obj.getString(key))) { "$label 操作无效" }
                require(action.state == null || action.state in scope.switches)
            }
        }
    }
}
internal fun parseInteraction(g: JSONObject, values: Map<String, Any>): MscsInteraction? {
    if (g.length() != 1 || g.keys().next() !in kinds) return null
    val kind = g.keys().next()
    val obj = g.getJSONObject(kind)
    fun n(key: String, default: Float) = resolveMscsFloat(obj.opt(key), values)?.takeIf { it.isFinite() } ?: default
    val low = n("min", -1000000f)
    fun action(source: JSONObject, key: String) = parseMscsAction(source.optString(key))
    val declared = obj.optJSONArray("sectors")?.let { list ->
        List(list.length()) { list.getJSONObject(it) }.map { sector ->
            MscsSector(sector.optDouble("from").toFloat(), sector.optDouble("to").toFloat(),
                sector.optDouble("inner", 0.0).toFloat(), sector.optDouble("outer", 1.0).toFloat(),
                action(sector, "tap"), action(sector, "hold"), action(sector, "repeat"))
        }
    }
    val sectors = declared ?: legacySectors.mapNotNull { (name, start) ->
        val tap = action(obj, name)
        val hold = action(obj, name + "Hold")
        val repeat = action(obj, name + "Repeat")
        if (tap == null && hold == null && repeat == null) null else MscsSector(start, start + 90f, 0f, 1f, tap, hold, repeat)
    }
    return MscsInteraction(kind, n("step", 15f).coerceIn(1f, 1000f), n("inner", 0f).coerceIn(0f, .95f),
        n("friction", 0f).coerceIn(0f, .995f), n("snap", 0f).coerceIn(0f, 360f),
        n("interval", 160f).toLong().coerceIn(80, 5000), obj.optString("haptic"),
        triggers.mapNotNull { key -> parseMscsAction(obj.optString(key))?.let { key to it } }.toMap(),
        low, max(low, n("max", 1000000f)), n("bounce", 0f).coerceIn(0f, .9f), obj.optBoolean("acceleration"),
        if (kind == "rotate") sectors else emptyList())
}

internal fun mscsTurnDelta(from: Float, to: Float) = (to - from + 540f) % 360f - 180f
private fun Offset.angle() = ((atan2(y, x) * 180f / PI.toFloat()) + 450f) % 360f

/** 命中区域自己持有这一轮触摸。松开只提交一次定位，切歌、旋转和取消均停止旧任务。 */
@Composable
internal fun mscsContinuous(spec: MscsInteraction?, env: MscsEnvironment): Modifier {
    if (spec == null) return Modifier
    val anchor = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return Modifier.onGloballyPositioned { anchor[0] = it }.pointerInput(env, spec) {
        coroutineScope {
            val controls = env.runtime.controls
            var coast: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(false, PointerEventPass.Initial)
                if (!env.shown || env.router.blocked || down.isConsumed) return@awaitEachGesture
                val center = Offset(size.width * .5f, size.height * .5f)
                val radius = min(center.x, center.y).coerceAtLeast(1f)
                val origin = down.position - center
                val wheel = spec.kind == "rotate"
                if (wheel && origin.getDistance() / radius !in spec.inner..1f) return@awaitEachGesture
                coast?.cancel()
                val token = Any()
                controls.owner = token
                down.consume()
                env.router.held = true
                env.router.onControls = true
                val timeline = env.context.timeline
                val track = timeline.trackId
                val generation = timeline.generation
                val duration = timeline.durationMs
                val initial = timeline.positionMs
                fun active() = controls.owner === token && env.shown && !env.router.blocked &&
                    env.context.timeline.trackId == track && env.context.timeline.generation == generation
                fun previewTarget(position: Long) {
                    if ((env.runtime.program?.lyricInputs == true || env.live != null) && controls.read("@gesture.pressed") == 1f) {
                        env.runtime.scriptDrag = ScriptDrag(token, track, generation, position)
                    }
                }
                fun fire(action: MscsAction?) {
                    if (active()) action?.let { env.perform(listOf(it), anchor[0]) }
                }
                fun fire(key: String) = fire(spec.actions[key])
                var angle = origin.angle()
                var last = down.position
                var time = down.uptimeMillis
                val detail = env.runtime.signals.any { it in extraGestureSources }
                var twist = 0f
                var velocity = 0f
                var moved = false
                var held = false
                var finished = false
                var axisX = true
                var value = (controls.read(if (wheel) "@gesture.rotation" else "@gesture.position") ?: 0f).coerceIn(spec.min, spec.max)
                var seekPosition = initial
                var residual = 0f
                var scale = 1f
                fun advance(delta: Float) {
                    val next = (value + delta).coerceIn(spec.min, spec.max)
                    residual += next - value
                    if (next != value + delta) velocity *= -spec.bounce
                    value = next
                    controls.write(if (wheel) "rotation" else "position", value)
                    val steps = (residual / spec.step).toInt()
                    if (steps != 0) {
                        residual -= steps * spec.step
                        val key = if (wheel) { if (steps > 0) "clockwise" else "counterclockwise" }
                            else if (steps > 0) "positive" else "negative"
                        val factor = if (spec.acceleration && abs(velocity) > 600f) 2 else 1
                        val count = (abs(steps).coerceAtMost(8) * factor).coerceAtMost(12)
                        val action = spec.actions[key]
                        if (action?.name == "seek" && duration > 0 && active()) {
                            // 合并一帧内跨过的刻度，未回报新时间前也从上次目标继续累加。
                            seekPosition = (seekPosition + count * action.seekMs).coerceIn(0L, duration)
                            controls.write("progress", seekPosition.toFloat() / duration)
                            previewTarget(seekPosition)
                            runCatching { env.context.actions.seekTo(track, generation, seekPosition) }
                        } else repeat(count) { fire(key) }
                        if (spec.haptic.isNotEmpty() && active()) controls.haptic(spec.haptic)
                    }
                }
                fun coordinates(point: Offset) {
                    controls.write("x", point.x / size.width.coerceAtLeast(1))
                    controls.write("y", point.y / size.height.coerceAtLeast(1))
                    controls.write("deltaX", (point.x - down.position.x) / density)
                    controls.write("deltaY", (point.y - down.position.y) / density)
                    controls.write("angle", angle)
                    controls.write("scale", scale)
                    controls.write("velocity", velocity)
                }
                if (detail) {
                    for (key in extraGestureSources) controls.write(key.substringAfter('.'), 0f)
                    controls.write("pointers", 1f)
                    controls.write("centerX", down.position.x / size.width.coerceAtLeast(1))
                    controls.write("centerY", down.position.y / size.height.coerceAtLeast(1))
                }
                controls.write("pressed", 1f)
                coordinates(last)
                fire("start")
                val sector = if (wheel) spec.sectorAt(angle, origin.getDistance() / radius) else null
                val holdAction = sector?.hold ?: spec.actions["hold"]
                val repeatAction = sector?.repeat ?: spec.actions["repeat"]
                val timer = if (holdAction != null || repeatAction != null) launch {
                    delay(viewConfiguration.longPressTimeoutMillis)
                    if (!active() || moved) return@launch
                    held = true
                    fire(holdAction)
                    var position = initial
                    while (repeatAction != null && active() && !moved) {
                        if (repeatAction.name == "seek" && duration > 0) {
                            position = (position + repeatAction.seekMs).coerceIn(0, duration)
                            runCatching { env.context.actions.seekTo(track, generation, position) }
                        } else fire(repeatAction)
                        delay(spec.interval)
                    }
                } else null
                try {
                    while (active()) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        event.changes.forEach { it.consume() }
                        if (!change.pressed) {
                            finished = true
                            if (change.uptimeMillis - time > 90) velocity = 0f
                            break
                        }
                        val distance = change.position - down.position
                        if (!moved) {
                            if (distance.getDistance() < viewConfiguration.touchSlop && event.changes.size < 2) continue
                            moved = true
                            timer?.cancel()
                            axisX = abs(distance.x) >= abs(distance.y)
                        }
                        val point = change.position - center
                        val next = point.angle()
                        val diff = change.position - last
                        val delta = when {
                            wheel -> if (point.getDistance() < radius * max(.08f, spec.inner)) 0f else mscsTurnDelta(angle, next)
                            spec.kind == "pinch" -> {
                                val before = scale
                                scale = (scale * event.calculateZoom()).coerceIn(.1f, 10f)
                                (scale - before) * 100f
                            }
                            axisX || spec.kind == "scrub" -> diff.x / density
                            else -> diff.y / density
                        }
                        if (detail) {
                            val dt = (change.uptimeMillis - time).coerceAtLeast(1) / 1000f
                            val second = event.changes.firstOrNull { it.id != down.id && it.pressed }?.position ?: change.position
                            val mid = (change.position + second) * .5f
                            twist += event.calculateRotation()
                            controls.write("twist", twist)
                            controls.write("pointers", event.changes.count { it.pressed }.toFloat())
                            controls.write("secondX", second.x / size.width.coerceAtLeast(1))
                            controls.write("secondY", second.y / size.height.coerceAtLeast(1))
                            controls.write("centerX", mid.x / size.width.coerceAtLeast(1))
                            controls.write("centerY", mid.y / size.height.coerceAtLeast(1))
                            controls.write("velocityX", diff.x / density / dt)
                            controls.write("velocityY", diff.y / density / dt)
                            controls.write("acceleration", (delta / dt - velocity) / dt)
                        }
                        velocity = .35f * velocity + .65f * delta * 1000f / (change.uptimeMillis - time).coerceAtLeast(1)
                        time = change.uptimeMillis
                        last = change.position
                        angle = next
                        coordinates(last)
                        advance(delta)
                        if (spec.kind == "scrub" && duration > 0) {
                            val fraction = (initial.toFloat() / duration + distance.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            controls.write("progress", fraction)
                            previewTarget((fraction * duration).toLong())
                        }
                        fire("move")
                    }
                } finally {
                    timer?.cancel()
                    if (env.runtime.scriptDrag?.owner === token) env.runtime.scriptDrag = null
                    if (controls.owner === token) {
                        controls.write("pressed", 0f)
                        if (detail) controls.write("pointers", 0f)
                    }
                    if (!finished) fire("cancel")
                }
                if (!finished || !active()) return@awaitEachGesture
                if (!moved && !held) {
                    fire(sector?.tap ?: spec.actions["tap"])
                }
                if (moved && spec.kind == "scrub" && duration > 0) {
                    val progress = controls.read("@gesture.progress") ?: 0f
                    runCatching { env.context.actions.seekTo(track, generation, (progress * duration).toLong().coerceIn(0L, duration)) }
                }
                if (moved && abs(velocity) > 500f) fire("fling")
                fire("release")
                if (!moved || spec.friction == 0f && spec.snap == 0f) controls.write("velocity", 0f)
                if (moved && (spec.friction > 0 || spec.snap > 0)) coast = launch {
                    var prev = withFrameNanos { it }
                    var elapsed = 0f
                    while (active() && abs(velocity) > 3 && spec.friction > 0 && elapsed < 6f) {
                        val now = withFrameNanos { it }
                        val dt = ((now - prev) / 1e9f).coerceIn(0f, .05f)
                        prev = now
                        elapsed += dt
                        velocity *= spec.friction.pow(dt * 60)
                        advance(velocity * dt)
                        controls.write("velocity", velocity)
                    }
                    if (active() && spec.snap > 0) {
                        val target = (round(value / spec.snap) * spec.snap).coerceIn(spec.min, spec.max)
                        androidx.compose.animation.core.animate(value, target) { v, _ ->
                            if (active()) advance(v - value)
                        }
                    }
                    if (active()) controls.write("velocity", 0f)
                }
            }
        }
    }
}

private val extraGestureSources = setOf("@gesture.velocityX", "@gesture.velocityY", "@gesture.acceleration",
    "@gesture.pointers", "@gesture.secondX", "@gesture.secondY", "@gesture.centerX", "@gesture.centerY", "@gesture.twist")
