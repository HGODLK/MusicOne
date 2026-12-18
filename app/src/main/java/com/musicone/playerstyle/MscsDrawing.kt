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
    val gradient: MscsGradient?)

internal fun validateMscsDrawing(draw: JSONArray, scope: MscsExtendedScope) {
    require(draw.length() in 1..32)
    var work = 0
    for (i in 0 until draw.length()) {
        val row = draw.getJSONObject(i)
        val kind = row.getString("kind")
        require(kind in setOf("path", "bezier", "arc", "ticks", "wave", "spectrum", "trail", "mask"))
        val points = row.optJSONArray("points")
        val n = points?.length() ?: 0
        require(n <= 256 && n % 2 == 0)
        if (kind in setOf("path", "mask", "bezier")) require(n >= 4 && (kind != "bezier" || (n - 2) % 6 == 0))
        repeat(n) { require(points!!.getDouble(it) in -4.0..4.0) }
        val count = row.optInt("repeat", 1)
        require(count in 1..120)
        work += count * (n + 64)
        require(work <= 16384)
        MscsExpression.parse(row.opt("amount") ?: 1)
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
            List(data?.length() ?: 0) { index -> data!!.getDouble(index).toFloat() },
            MscsExpression.parse(row.opt("amount") ?: 1), row.optBoolean("clip"),
            parseMscsGradient(row, values, row.optDouble("gradientAngle", 90.0).toFloat()))
    }
}

/** 坐标使用元素内比例，蒙版只影响本画布内随后绘制的内容。 */
@Composable
internal fun MscsDrawing(rows: List<MscsPaint>, env: MscsEnvironment, modifier: Modifier) {
    val controls = env.runtime.controls
    val trail = remember(rows) { ArrayDeque<Offset>() }
    Canvas(modifier.fillMaxSize()) {
        fun path(row: MscsPaint): Path = Path().apply {
            val p = row.data
            fun x(i: Int) = p[i] * size.width
            fun y(i: Int) = p[i] * size.height
            moveTo(x(0), y(1))
            if (row.kind == "bezier") for (i in 2 until p.size step 6)
                cubicTo(x(i), y(i + 1), x(i + 2), y(i + 3), x(i + 4), y(i + 5))
            else for (i in 2 until p.size step 2) lineTo(x(i), y(i + 1))
        }
        clipRect {
            rows.forEach { row ->
                val amount = row.amount.number { controls.resolve(it, env) }.coerceIn(0f, 1f)
                val brush = row.gradient?.brush(size) ?: SolidColor(row.color)
                val width = row.stroke.dp.toPx()
                val style = if (width == 0f) Fill else Stroke(width, cap = StrokeCap.Round)
                if (row.kind == "mask" || row.clip && row.data.size >= 4) {
                    drawContext.canvas.clipPath(path(row))
                    if (row.kind == "mask") return@forEach
                }
                repeat(row.repeat) { index ->
                    rotate(index * row.sweep / row.repeat) {
                        when (row.kind) {
                            "arc" -> drawArc(brush, row.start, row.sweep * amount, false,
                                Offset(width / 2, width / 2), Size((size.width-width).coerceAtLeast(0f),
                                    (size.height-width).coerceAtLeast(0f)), style = style)
                            "ticks" -> if (index < amount * row.repeat) rotate(row.start + 90) {
                                drawLine(brush, Offset(center.x, 0f), Offset(center.x, size.height * .07f), width)
                            }
                            "spectrum" -> repeat(32) { i ->
                                val x = size.width * (i + .5f) / 32
                                val level = env.signals.value("@audio.band.$i")
                                drawLine(brush, Offset(x, size.height), Offset(x, size.height * (1f - level * amount)), width)
                            }
                            "wave" -> {
                                val p = Path()
                                repeat(64) { i ->
                                    val y = center.y * (1 - env.signals.channel(com.musicone.AUDIO_WAVE + i) * amount)
                                    if (i == 0) p.moveTo(0f, y) else p.lineTo(i * size.width / 63, y)
                                }
                                drawPath(p, brush, style = style)
                            }
                            "trail" -> {
                                if (controls.read("@gesture.pressed") == 1f) {
                                    val pt = Offset((controls.read("@gesture.x") ?: 0f) * size.width,
                                        (controls.read("@gesture.y") ?: 0f) * size.height)
                                    if (pt != trail.lastOrNull()) trail.addLast(pt)
                                    if (trail.size > 96) trail.removeFirst()
                                } else trail.clear()
                                for (i in 1 until trail.size) drawLine(brush, trail[i-1], trail[i], width, alpha = amount * i / trail.size)
                            }
                            else -> {
                                val full = path(row)
                                val shown = if (amount >= 1f) full else Path().also {
                                    val measure = PathMeasure()
                                    measure.setPath(full, false)
                                    measure.getSegment(0f, measure.length * amount, it)
                                }
                                drawPath(shown, brush, style = style)
                            }
                        }
                    }
                }
            }
        }
    }
}
