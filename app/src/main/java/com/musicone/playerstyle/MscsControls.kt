package com.musicone.playerstyle

import android.view.HapticFeedbackConstants
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import com.musicone.QueueSourceStatus
import com.musicone.queueSourceStatus
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal val MSCS_GESTURE_SIGNALS = setOf("x", "y", "deltaX", "deltaY", "angle", "rotation", "position",
    "velocity", "scale", "pressed", "progress", "velocityX", "velocityY", "acceleration",
    "pointers", "secondX", "secondY", "centerX", "centerY", "twist")
internal val MscsName = Regex("[a-zA-Z_][a-zA-Z0-9_]{0,39}")
private val token = Regex("""\[\[([a-zA-Z_][a-zA-Z0-9_]*)]]""")
internal val MSCS_CUSTOM_ACTIONS = MSCS_PLAIN_ACTIONS.filter { ':' in it }.toSet()
internal fun JSONObject?.hostGesture(key: String) = this?.optJSONObject("hostGestures")?.optBoolean(key, true) ?: true

/** 表达式只有固定运算，没有脚本、循环或外部调用。 */
internal class MscsExpression(private val evaluate: ((String) -> Any) -> Any) {
    fun eval(read: (String) -> Any) = evaluate(read)
    fun number(read: (String) -> Any) = numeric(eval(read))
    companion object {
        fun numeric(v: Any) = when (v) {
            is Number -> v.toFloat().takeIf { it.isFinite() } ?: 0f
            true -> 1f
            else -> 0f
        }
        fun parse(raw: Any, depth: Int = 0): MscsExpression {
            require(depth < 10) { "表达式嵌套过深" }
            if (raw is String && raw.startsWith("@")) return MscsExpression { it(raw) }
            if (raw !is JSONArray) {
                require(raw is Boolean || raw is Number || raw is String && raw.length <= 256)
                return MscsExpression { raw }
            }
            val op = raw.getString(0)
            if (op == "frames") {
                require(raw.length() in 6..66 && raw.length() % 2 == 0) { "frames 需要输入和 2 至 32 对时间、数值" }
                val input = parse(raw.get(1), depth + 1)
                val points = FloatArray(raw.length() - 2) { raw.getDouble(it + 2).toFloat() }
                require(points.all { it.isFinite() } && (2 until points.size step 2).all { points[it] > points[it - 2] })
                return MscsExpression { read -> mscsKeyframe(points, input.number(read)) }
            }
            val count = when (op) {
                "round", "floor", "abs", "sin", "cos", "ceil", "not", "sqrt", "fract", "smoothstep", "exp", "sign" -> 1
                "+", "-", "*", "/", "%", ">", "<", "=", "min", "max", "and", "or", ">=", "<=", "atan2", "hypot", "pow" -> 2
                "if", "lerp", "clamp" -> 3
                else -> error("表达式不支持 $op")
            }
            require(raw.length() == count + 1)
            val args = List(count) { parse(raw.get(it + 1), depth + 1) }
            return MscsExpression { read ->
                val a = args[0].eval(read)
                val x = numeric(a)
                if (op == "if") return@MscsExpression args[if (x != 0f) 1 else 2].eval(read)
                val b = args.getOrNull(1)?.eval(read) ?: 0f
                val y = numeric(b)
                when (op) {
                    "=" -> if (a is Number && b is Number) x == y else a == b
                    ">" -> x > y
                    "<" -> x < y
                    "round" -> round(x)
                    "floor" -> floor(x)
                    "abs" -> abs(x)
                    "sqrt" -> kotlin.math.sqrt(x.coerceAtLeast(0f))
                    "fract" -> x - floor(x)
                    "sign" -> kotlin.math.sign(x)
                    "smoothstep" -> x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
                    "exp" -> kotlin.math.exp(x.coerceIn(-80f, 80f))
                    "atan2" -> kotlin.math.atan2(x, y)
                    "hypot" -> kotlin.math.hypot(x, y)
                    "pow" -> Math.pow(x.toDouble(), y.toDouble()).toFloat().takeIf { it.isFinite() } ?: 0f
                    "sin" -> kotlin.math.sin(x)
                    "cos" -> kotlin.math.cos(x)
                    "ceil" -> kotlin.math.ceil(x)
                    "not" -> x == 0f
                    "and" -> x != 0f && y != 0f
                    "or" -> x != 0f || y != 0f
                    ">=" -> x >= y
                    "<=" -> x <= y
                    "min" -> min(x, y)
                    "max" -> max(x, y)
                    "+" -> x + y
                    "-" -> x - y
                    "*" -> x * y
                    "/" -> if (y == 0f) 0f else x / y
                    "%" -> if (y == 0f) 0f else x % y
                    "lerp" -> x + (y - x) * args[2].number(read)
                    else -> max(y, min(x, args[2].number(read)))
                }
            }
        }
    }
}

internal fun validateMscsControls(layout: JSONObject) {
    for (key in listOf("hostGestures", "variables", "commands")) if (layout.has(key)) layout.getJSONObject(key)
    layout.optJSONObject("hostGestures")?.let { obj -> obj.keys().forEach {
        require(it in setOf("dismiss", "lyrics", "artworkSwipe") && obj.get(it) is Boolean) { "无效宿主手势 $it" }
    } }
    val vars = layout.optJSONObject("variables") ?: JSONObject()
    require(vars.length() <= 64)
    vars.keys().forEach { key ->
        require(key.matches(MscsName) && vars.get(key) !is JSONArray)
        MscsExpression.parse(vars.get(key))
    }
    layout.optJSONObject("commands")?.let { commands ->
        require(commands.length() <= 64)
        commands.keys().forEach { name ->
            val command = commands.getJSONObject(name)
            require(name.matches(MscsName) && command.length() in 1..8)
            command.keys().forEach {
                require(vars.has(it)) { "未声明变量 $it" }
                MscsExpression.parse(command.get(it))
            }
        }
    }
}

private fun sameMscsVariableType(a: Any, b: Any) =
    a is Number && b is Number || a is Boolean && b is Boolean || a is String && b is String

internal class MscsControls {
    private val vars = mutableStateMapOf<String, Any>()
    private val gesture = mutableStateMapOf<String, Float>()
    private var commands = emptyMap<String, Map<String, MscsExpression>>()
    var artworkSwipe by mutableStateOf(true)
    var haptic: (String) -> Unit = {}
    var selectionRange = 0..Int.MAX_VALUE
    var selected by mutableIntStateOf(-1)
    var owner: Any? = null
    var onTimelineEnd: ((String) -> Unit)? = null
    var onCommand: ((String) -> Unit)? = null
    private var configured: JSONObject? = null
    fun configure(layout: JSONObject?, preserve: Boolean = false) {
        if (preserve && layout === configured) return
        // 转屏换布局时，两份布局都声明的同名同类变量保留当前值；关闭播放页时布局没变，照常恢复默认。
        val kept = if (configured == null || layout === configured) emptyMap() else vars.toMap()
        configured = layout
        selectionRange = 0..Int.MAX_VALUE
        selected = -1
        artworkSwipe = layout.hostGesture("artworkSwipe")
        gesture.clear()
        vars.clear()
        layout?.optJSONObject("variables")?.let { obj -> obj.keys().forEach {
            val initial = obj.get(it)
            vars[it] = kept[it]?.takeIf { old -> sameMscsVariableType(old, initial) } ?: initial
        } }
        commands = buildMap {
            layout?.optJSONObject("commands")?.let { obj -> obj.keys().forEach { name ->
                val command = obj.getJSONObject(name)
                put(name, command.keys().asSequence().associateWith { MscsExpression.parse(command.get(it)) })
            } }
        }
    }
    fun interpolate(text: String) = if ("[[" !in text) text else token.replace(text) {
        val v = vars[it.groupValues[1]] ?: ""
        if (v is Float && v == round(v)) v.toInt().toString() else v.toString()
    }
    fun setScriptVariable(name: String, value: String): Boolean {
        val previous = vars[name] ?: return false
        vars[name] = when (previous) {
            is Number -> value.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-1000000f, 1000000f) ?: return false
            is Boolean -> value.toBooleanStrictOrNull() ?: return false
            else -> value.take(256)
        }
        return true
    }
    fun write(name: String, value: Float) { if (value.isFinite()) gesture[name] = value }
    fun read(key: String): Float? = when {
        key.startsWith("@gesture.") -> gesture[key.substringAfter('.')] ?: if (key == "@gesture.scale") 1f else 0f
        key.startsWith("@var.") -> MscsExpression.numeric(vars[key.substringAfter('.')] ?: 0)
        key == "@selection" -> selected.toFloat()
        else -> null
    }
    fun resolve(key: String, env: MscsEnvironment): Any = when {
        key.startsWith("@var.") -> vars[key.substringAfter('.')] ?: 0
        key == MSCS_TRACK_SHIFT -> env.trackShift.value
        key == "@line.singer" -> env.signals.stage?.singer().orEmpty()
        key.startsWith("@state.") -> {
            val name = key.substringAfter('.')
            env.runtime.page.travel?.takeIf { it.spec.state == name }?.progress ?: (name in env.active)
        }
        else -> env.live?.read(key) ?: env.runtime.navigation.signal(key) ?: read(key) ?: env.signals.value(key)
    }
    fun runCommand(name: String, env: MscsEnvironment) {
        val command = commands[name] ?: return
        command.forEach { (key, expr) ->
            val value = expr.eval { resolve(it, env) }
            vars[key] = if (value is Number) MscsExpression.numeric(value) else value
        }
        onCommand?.invoke(name)
    }
    fun dispatch(name: String, env: MscsEnvironment) {
        val playback = env.playback
        val state = playback.state.value
        when {
            name.startsWith("haptic:") -> haptic(name.substringAfter(':'))
            name.startsWith("volume:") -> playback.mediaVolume.let {
                val level = it.level()
                it.writeStep((level.value + if (name == "volume:up") 1 else -1).coerceIn(level.min, level.max))
            }
            name == "selection:play" -> state.queue.getOrNull(selected)?.let {
                if (it.id == state.currentTrack?.id) env.context.actions.togglePlay()
                else if (queueSourceStatus(it.source) in setOf(QueueSourceStatus.AVAILABLE, QueueSourceStatus.INITIALIZING))
                    playback.playTrack(it)
            }
            state.queue.isNotEmpty() && !selectionRange.isEmpty() -> {
                val start = if (selected in state.queue.indices) selected else state.queue.indexOfFirst { it.id == state.currentTrack?.id }.coerceAtLeast(0)
                selected = (start + if (name == "selection:next") 1 else -1).coerceIn(selectionRange).coerceIn(state.queue.indices)
            }
        }
    }
}

@Composable
internal fun MscsInteractionHost(env: MscsEnvironment, layout: JSONObject?, retain: Boolean) {
    val view = LocalView.current
    val controls = env.runtime.controls
    DisposableEffect(controls, layout, view) {
        controls.configure(layout, retain)
        controls.haptic = { kind ->
            view.performHapticFeedback(when (kind) {
                "tick" -> HapticFeedbackConstants.CLOCK_TICK
                "confirm" -> HapticFeedbackConstants.CONFIRM
                "edge" -> HapticFeedbackConstants.LONG_PRESS
                "select" -> HapticFeedbackConstants.VIRTUAL_KEY
                else -> HapticFeedbackConstants.KEYBOARD_TAP
            })
        }
        onDispose { controls.haptic = {}; controls.owner = null }
    }
}

internal fun mscsKeyframe(points: FloatArray, t: Float): Float {
    if (t <= points[0]) return points[1]
    for (i in 2 until points.size step 2) if (t <= points[i]) {
        val progress = (t - points[i - 2]) / (points[i] - points[i - 2])
        return points[i - 1] * (1 - progress) + points[i + 1] * progress
    }
    return points.last()
}
