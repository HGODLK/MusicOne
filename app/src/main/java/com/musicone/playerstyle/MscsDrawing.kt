package com.musicone.playerstyle

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

internal data class MscsPaint(val kind: String, val color: Color, val stroke: Float, val start: Float,
    val sweep: Float, val repeat: Int, val data: List<Float>, val amount: MscsExpression, val clip: Boolean,
    val gradient: MscsGradient?, val dynamics: MscsDrawInputs = MscsDrawInputs())

internal fun validateMscsDrawing(draw: JSONArray, scope: MscsExtendedScope) {
    require(draw.length() in 1..32)
    var work = 0
    for (i in 0 until draw.length()) {
        val row = draw.getJSONObject(i)
        val kind = row.getString("kind")
        require(kind in setOf("path", "bezier", "arc", "ticks", "wave", "spectrum", "trail", "mask"))
        if (row.has("blend")) require(row.getString("blend") in drawBlends)
        if (row.has("combine")) {
            require(row.getString("combine") in pathOps && i > 0 &&
                draw.getJSONObject(i - 1).getString("kind") in setOf("path", "bezier") && kind in setOf("path", "bezier"))
        }
        val points = row.optJSONArray("points")
        val n = points?.length() ?: 0
        require(n <= 256 && n % 2 == 0)
        if (kind in setOf("path", "mask", "bezier")) require(n >= 4 && (kind != "bezier" || (n - 2) % 6 == 0))
        var dynamic = 0
        repeat(n) {
            val point = points!!.get(it)
            if (point is Number) require(point.toDouble() in -4.0..4.0)
            else {
                val sampled = row.has("samples") && it >= 2
                validateDrawValue(point, scope, "draw[$i].points[$it]", sampled)
                dynamic += drawExpressionWork(point) * if (sampled) row.optInt("samples").coerceIn(1,128) else 1
            }
        }
        if (row.has("bands")) require(kind == "spectrum" && row.getInt("bands") in 1..32)
        val samples = row.optInt("samples", 0)
        if (row.has("samples")) {
            require(kind == "path" && samples in 2..128 && n == 4) { "采样路径需要两个坐标对，首点和采样公式" }
            work += samples * 2
        }
        for (field in drawFields) if (row.has(field)) {
            val value = row.get(field)
            validateDrawValue(value, scope, "draw[$i].$field", false)
            if (value !is Number && field != "amount") dynamic += drawExpressionWork(value)
        }
        val count = row.optInt("repeat", 1)
        require(count in 1..120)
        scope.dynamicDrawWork += dynamic
        require(scope.dynamicDrawWork <= 16384) { "本布局动态路径计算量过大，请减少采样点或复用静态路径" }
        work += count * (maxOf(n, samples * 2) + 64)
        require(work <= 16384)
        validateGradient(row, "draw[$i]", scope)
    }
}

internal fun parseMscsDrawing(element: JSONObject, values: Map<String, Any>): List<MscsPaint> {
    val rows = element.optJSONArray("draw") ?: return emptyList()
    return List(rows.length()) {
        val row = rows.getJSONObject(it)
        val data = row.optJSONArray("points")
        MscsPaint(row.getString("kind"), parseMscsColor(row.opt("color"), values) ?: Color.White,
            row.optDouble("stroke", 2.0).toFloat().coerceIn(0f, 100f), row.optDouble("start", -90.0).toFloat(),
            row.optDouble("sweep", 360.0).toFloat(), row.optInt("repeat", 1),
            List(data?.length() ?: 0) { index -> (data!!.opt(index) as? Number)?.toFloat() ?: 0f },
            MscsExpression.parse(row.opt("amount") ?: 1), row.optBoolean("clip"),
            parseMscsGradient(row, values, row.optDouble("gradientAngle", 90.0).toFloat()), MscsDrawInputs(row, values))
    }
}

/** 坐标使用元素内比例，蒙版只影响本画布内随后绘制的内容。 */
@Composable
internal fun MscsDrawing(rows: List<MscsPaint>, env: MscsEnvironment, modifier: Modifier, id: String) {
    val controls = env.runtime.controls
    val trail = remember(rows) { ArrayDeque<Offset>() }
    val item = LocalMscsItemSignals.current
    val slot = env.live?.samples?.get(id)
    val firstPath = remember(rows) { rows.indexOfFirst { it.kind == "path" || it.kind == "bezier" } }
    val paths = remember(rows) { rows.map { MscsPathCache() } }
    Canvas(modifier.fillMaxSize()) {
        clipRect {
            rows.forEachIndexed { rowIndex, row ->
                val cache = paths[rowIndex]
                val params = row.dynamics
                val read: (String) -> Any = { key ->
                    when (key) {
                        "@sample.t" -> cache.sample
                        "@self.width" -> size.width / density
                        "@self.height" -> size.height / density
                        else -> item?.invoke(key) ?: controls.resolve(key, env)
                    }
                }
                val amount = row.amount.number(read).coerceIn(0f, 1f)
                val start = params.number("start", row.start, read)
                val sweep = params.number("sweep", row.sweep, read)
                val opacity = params.number("opacity", 1f, read).coerceIn(0f, 1f)
                val color = params.adjust(params.end?.let { lerp(row.color, it, params.number("mix", amount, read).coerceIn(0f, 1f)) } ?: row.color, read)
                val brush = row.gradient?.brush(size) ?: SolidColor(color)
                val width = params.number("stroke", row.stroke, read).coerceIn(0f, 100f).dp.toPx()
                val style = if (width == 0f) Fill else Stroke(width, cap = StrokeCap.Round)
                if (row.data.size >= 4) cache.prepare(row, size, read, paths.getOrNull(rowIndex - 1))
                if (row.kind == "mask" || row.clip && row.data.size >= 4) {
                    drawContext.canvas.clipPath(cache.full)
                    if (row.kind == "mask") return@forEachIndexed
                }
                if (slot != null && rowIndex == firstPath) {
                    val distance = cache.measure.length * params.number("markerAt", amount, read).coerceIn(0f, 1f)
                    val point = cache.measure.getPosition(distance)
                    val dir = cache.measure.getTangent(distance)
                    slot.value = if (!point.isSpecified || !dir.isSpecified) null else MscsPathPoint(
                        point.x / density, point.y / density, Math.toDegrees(kotlin.math.atan2(dir.y, dir.x).toDouble()).toFloat(),
                        cache.measure.length / density, -dir.y, dir.x)
                }
                repeat(row.repeat) { index ->
                    rotate(index * sweep / row.repeat) {
                        when (row.kind) {
                            "arc" -> drawArc(brush, start, sweep * amount, false,
                                Offset(width / 2, width / 2), Size((size.width-width).coerceAtLeast(0f),
                                    (size.height-width).coerceAtLeast(0f)), style = style, alpha = opacity, blendMode = params.blend)
                            "ticks" -> if (index < amount * row.repeat) rotate(start + 90) {
                                drawLine(brush, Offset(center.x, 0f), Offset(center.x, size.height * .07f), width, alpha = opacity, blendMode = params.blend)
                            }
                            "spectrum" -> repeat(params.bands) { i ->
                                val x = size.width * (i + .5f) / params.bands
                                var level = 0f
                                for (band in i * 32 / params.bands until (i + 1) * 32 / params.bands)
                                    level = maxOf(level, env.signals.band(band))
                                drawLine(brush, Offset(x, size.height), Offset(x, size.height * (1f - level * amount)), width, alpha = opacity, blendMode = params.blend)
                            }
                            "wave" -> {
                                val p = cache.full.apply { reset() }
                                repeat(64) { i ->
                                    val y = center.y * (1 - env.signals.channel(com.musicone.AUDIO_WAVE + i) * amount)
                                    if (i == 0) p.moveTo(0f, y) else p.lineTo(i * size.width / 63, y)
                                }
                                drawPath(p, brush, style = style, alpha = opacity, blendMode = params.blend)
                            }
                            "trail" -> {
                                if (controls.read("@gesture.pressed") == 1f) {
                                    val pt = Offset((controls.read("@gesture.x") ?: 0f) * size.width,
                                        (controls.read("@gesture.y") ?: 0f) * size.height)
                                    if (pt != trail.lastOrNull()) trail.addLast(pt)
                                    if (trail.size > 96) trail.removeFirst()
                                } else trail.clear()
                                for (i in 1 until trail.size) drawLine(brush, trail[i-1], trail[i], width, alpha = opacity * amount * i / trail.size, blendMode = params.blend)
                            }
                            else -> {
                                drawPath(cache.reveal(amount), brush, style = style, alpha = opacity, blendMode = params.blend)
                                val radius = params.number("markerRadius", 0f, read).coerceIn(0f, 128f).dp.toPx()
                                if (radius > 0f) {
                                    val at = params.number("markerAt", amount, read).coerceIn(0f, 1f)
                                    val point = cache.measure.getPosition(cache.measure.length * at)
                                    if (point.isSpecified) drawCircle(params.marker ?: color, radius, point, alpha = opacity, blendMode = params.blend)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
