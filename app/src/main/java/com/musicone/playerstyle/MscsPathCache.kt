package com.musicone.playerstyle

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import org.json.JSONObject

internal val drawBlends = mapOf("normal" to BlendMode.SrcOver, "multiply" to BlendMode.Modulate,
    "screen" to BlendMode.Screen, "add" to BlendMode.Plus, "overlay" to BlendMode.Overlay,
    "lighten" to BlendMode.Lighten, "darken" to BlendMode.Darken)
internal val pathOps = mapOf("union" to PathOperation.Union, "intersect" to PathOperation.Intersect,
    "difference" to PathOperation.Difference, "xor" to PathOperation.Xor)

/** 按实际表达式节点数估算绘制开销。 */
internal fun drawExpressionWork(value: Any): Int = when (value) {
    is org.json.JSONArray -> 1 + (1 until value.length()).sumOf { drawExpressionWork(value.get(it)) }
    else -> 1
}

internal val drawFields = listOf("hue", "saturation", "brightness", "amount", "stroke", "start", "sweep", "opacity", "mix", "markerAt", "markerRadius")
internal val mscsItemSources = setOf("@item.index", "@item.count", "@item.selected", "@item.offset",
    "@item.distance", "@item.visibility", "@scroll.dragging", "@scroll.offset")

internal fun validateDrawValue(value: Any, scope: MscsExtendedScope, field: String, sample: Boolean) {
    require(value !is String || value.startsWith("@")) { "$field 需要数字或表达式" }
    MscsExpression.parse(value)
    for (key in mscsBoundSignals(value)) {
        require(mscsSignalSupported(key) || key in stageSources || key in mscsItemSources ||
            isMscsLiveSignal(key) && !key.startsWith("@path.") || key == "@self.width" || key == "@self.height" ||
            sample && key == "@sample.t" || key.startsWith("@state.") && key.substringAfter('.') in scope.states) {
            "$field 不支持的数据：$key"
        }
    }
}

internal class MscsDrawInputs(row: JSONObject = JSONObject(), values: Map<String, Any> = emptyMap()) {
    val blend = drawBlends[row.optString("blend")] ?: BlendMode.SrcOver
    val operation = pathOps[row.optString("combine")]
    val bands = row.optInt("bands", 32).coerceIn(1, 32)
    val samples = row.optInt("samples", 0)
    val end = parseMscsColor(row.opt("endColor"), values)
    val marker = parseMscsColor(row.opt("markerColor"), values)
    private val params = drawFields.filter { it != "amount" && row.has(it) }.associateWith { MscsExpression.parse(row.get(it)) }
    val points = row.optJSONArray("points")?.let { array ->
        List(array.length()) { index -> array.get(index).takeUnless { it is Number }?.let { MscsExpression.parse(it) } }
    }.orEmpty()
    val dynamic = points.any { it != null }
    fun adjust(color: Color, read: (String) -> Any): Color {
        if ("hue" !in params && "saturation" !in params && "brightness" !in params) return color
        val r = color.red
        val g = color.green
        val b = color.blue
        val hi = maxOf(r,g,b)
        val gap = hi - minOf(r,g,b)
        val hue = when {
            gap == 0f -> 0f
            hi == r -> (g - b) / gap
            hi == g -> (b - r) / gap + 2
            else -> (r - g) / gap + 4
        }
        val h = ((60 * hue + number("hue", 0f, read)) % 360f + 360f) % 360f
        val s = if (hi <= 0f) 0f else gap / hi
        return Color.hsv(h, (s * number("saturation", 1f, read)).coerceIn(0f, 1f),
            (hi * number("brightness", 1f, read)).coerceIn(0f, 1f), color.alpha)
    }
    fun number(key: String, fallback: Float, read: (String) -> Any) = params[key]?.number(read) ?: fallback
}

/** 同一路径只测量一次，进度裁切和跟随点共享弧长。每个绘制实例独立复用缓存。 */
internal class MscsPathCache {
    val full by lazy(LazyThreadSafetyMode.NONE) { Path() }
    val measure by lazy(LazyThreadSafetyMode.NONE) { PathMeasure() }
    private val part by lazy(LazyThreadSafetyMode.NONE) { Path() }
    private var previous = Size.Unspecified
    var sample = 0f
    fun prepare(row: MscsPaint, size: Size, read: (String) -> Any, prior: MscsPathCache?) {
        val params = row.dynamics
        if (params.operation == null && !params.dynamic && previous == size) return
        previous = size
        fun value(i: Int) = (params.points.getOrNull(i)?.number(read) ?: row.data[i]).coerceIn(-4f, 4f)
        fun x(i: Int) = value(i) * size.width
        fun y(i: Int) = value(i) * size.height
        full.reset()
        full.moveTo(x(0), y(1))
        if (params.samples > 0) {
            for (i in 1 until params.samples) {
                sample = i.toFloat() / (params.samples - 1)
                full.lineTo(x(2), y(3))
            }
        } else if (row.kind == "bezier") {
            for (i in 2 until row.data.size step 6) full.cubicTo(x(i), y(i+1), x(i+2), y(i+3), x(i+4), y(i+5))
        } else for (i in 2 until row.data.size step 2) full.lineTo(x(i), y(i+1))
        if (params.operation != null && prior != null) {
            part.reset()
            if (part.op(prior.full, full, params.operation)) {
                full.reset()
                full.addPath(part)
            }
        }
        measure.setPath(full, false)
    }
    fun reveal(amount: Float): Path {
        if (amount >= 1f) return full
        part.reset()
        measure.getSegment(0f, measure.length * amount, part)
        return part
    }
}
