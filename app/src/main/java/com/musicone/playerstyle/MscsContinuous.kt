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

internal data class MscsInteraction(
    val kind: String, val step: Float, val inner: Float, val friction: Float, val snap: Float,
    val interval: Long, val haptic: String, val actions: Map<String, MscsAction>,
    val min: Float, val max: Float, val bounce: Float, val acceleration: Boolean
)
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
    return MscsInteraction(kind, n("step", 15f).coerceIn(1f, 1000f), n("inner", 0f).coerceIn(0f, .95f),
        n("friction", 0f).coerceIn(0f, .995f), n("snap", 0f).coerceIn(0f, 360f),
        n("interval", 160f).toLong().coerceIn(80, 5000), obj.optString("haptic"),
        triggers.mapNotNull { key -> parseMscsAction(obj.optString(key))?.let { key to it } }.toMap(),
        low, max(low, n("max", 1000000f)), n("bounce", 0f).coerceIn(0f, .9f), obj.optBoolean("acceleration"))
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
                fun fire(key: String) {
                    if (active()) spec.actions[key]?.let { env.perform(listOf(it), anchor[0]) }
                }
                var angle = origin.angle()
                var last = down.position
                var time = down.uptimeMillis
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
                controls.write("pressed", 1f)
                coordinates(last)
                fire("start")
                val sector = listOf("top", "right", "bottom", "left")[((angle + 45f) / 90f).toInt() % 4]
                val holdKey = if (wheel && sector + "Hold" in spec.actions) sector + "Hold" else "hold"
                val repeatKey = if (wheel && sector + "Repeat" in spec.actions) sector + "Repeat" else "repeat"
                val timer = if (holdKey in spec.actions || repeatKey in spec.actions) launch {
                    delay(viewConfiguration.longPressTimeoutMillis)
                    if (!active() || moved) return@launch
                    held = true
                    fire(holdKey)
                    var position = initial
                    while (repeatKey in spec.actions && active() && !moved) {
                        val action = spec.actions.getValue(repeatKey)
                        if (action.name == "seek" && duration > 0) {
                            position = (position + action.seekMs).coerceIn(0, duration)
                            runCatching { env.context.actions.seekTo(track, generation, position) }
                        } else fire(repeatKey)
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
                        velocity = .35f * velocity + .65f * delta * 1000f / (change.uptimeMillis - time).coerceAtLeast(1)
                        time = change.uptimeMillis
                        last = change.position
                        angle = next
                        coordinates(last)
                        advance(delta)
                        if (spec.kind == "scrub" && duration > 0) controls.write("progress",
                            (initial.toFloat() / duration + distance.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                        fire("move")
                    }
                } finally {
                    timer?.cancel()
                    if (controls.owner === token) controls.write("pressed", 0f)
                    if (!finished) fire("cancel")
                }
                if (!finished || !active()) return@awaitEachGesture
                if (!moved && !held) {
                    fire(if (wheel && sector in spec.actions) sector else "tap")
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
