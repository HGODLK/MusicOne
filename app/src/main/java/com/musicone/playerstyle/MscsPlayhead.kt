package com.musicone.playerstyle

import androidx.compose.runtime.*
import org.json.JSONObject

internal fun validateMscsPlayheads(layout: JSONObject, scope: MscsExtendedScope) {
    require(scope.croissant && scope.version == 2)
    val clocks = layout.getJSONObject("timelines")
    require(clocks.length() <= MSCS_MAX_MOTIONS)
    clocks.keys().forEach { key ->
        require(key.matches(MscsName))
        val spec = clocks.getJSONObject(key)
        require(spec.getLong("duration") in 1L..600000L)
        require(!spec.has("loop") || spec.opt("loop") is Boolean)
        for (field in listOf("speed", "seek")) {
            val value = spec.opt(field) ?: continue
            require(value is Number && value.toDouble().isFinite() ||
                value is String && value.startsWith("@var.") &&
                layout.optJSONObject("variables")?.opt(value.substringAfter('.')) is Number) {
                "timelines.$key.$field 需要数字或已声明数值变量"
            }
        }
    }
}

internal class MscsPlayhead(private val duration: Float, private val loop: Boolean) {
    var position by mutableFloatStateOf(0f)
        private set
    fun seek(value: Float) { position = value.coerceIn(0f, 1f) }
    fun advance(ms: Float, speed: Float): Boolean {
        val next = position + ms * speed / duration
        position = if (loop) next - kotlin.math.floor(next) else next.coerceIn(0f, 1f)
        return !loop && if (speed > 0f) position >= 1f else position <= 0f
    }
}

/** 每个时间轴只维护一个进度，多个元素可并行或分段读取。暂停、完成后没有帧回调。 */
@Composable
internal fun rememberMscsPlayheads(layout: JSONObject?, used: Set<String>, env: MscsEnvironment,
    visible: Boolean, reduced: Boolean): Map<String, MscsPlayhead> {
    val specs = layout?.optJSONObject("timelines") ?: return emptyMap()
    val clocks = remember(specs, used) { specs.keys().asSequence().map { "@timeline.$it" }.filter { it in used }
        .associateWith { key ->
            val spec = specs.getJSONObject(key.substringAfter('.'))
            MscsPlayhead(spec.getLong("duration").toFloat(), spec.optBoolean("loop"))
        }
    }
    for ((key, clock) in clocks) key(clock) {
        val spec = specs.getJSONObject(key.substringAfter('.'))
        fun read(name: String): Float? = when (val value = spec.opt(name)) {
            is String -> env.runtime.controls.read(value)
            is Number -> value.toFloat()
            else -> null
        }
        val speed = (read("speed") ?: 1f).coerceIn(-16f, 16f)
        val target = read("seek")
        LaunchedEffect(clock, target) { if (target != null) clock.seek(target) }
        LaunchedEffect(clock, visible, reduced, speed, target) {
            if (!visible || speed == 0f) return@LaunchedEffect
            if (reduced) { clock.seek(if (speed > 0) 1f else 0f); return@LaunchedEffect }
            var previous = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                if (clock.advance((now - previous) / 1000000f, speed)) {
                    env.runtime.controls.onTimelineEnd?.invoke(key.substringAfter('.'))
                    break
                }
                previous = now
            }
        }
    }
    return clocks
}
