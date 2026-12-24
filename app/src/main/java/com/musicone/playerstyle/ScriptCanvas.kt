package com.musicone.playerstyle

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput

internal data class ScriptMark(val kind: String, val color: Int, val x: Float, val y: Float,
    val w: Float, val h: Float, val label: String, val points: FloatArray? = null)

internal fun scriptMark(args: List<String>): ScriptMark {
    fun number(i: Int) = args[i].toFloat().also { require(it.isFinite() && it in -2f..2f) }
    val color = args[1]
    require(color.length == 7 || color.length == 9)
    if (args[0] == "line" || args[0] == "path" || args[0] == "bezier") {
        val values = args[3].split(',', limit = 257)
        require(values.size in 4..256 && values.size % 2 == 0)
        require(args[0] != "bezier" || (values.size - 2) % 6 == 0)
        val points = FloatArray(values.size) { values[it].toFloat().also { v -> require(v in -2f..2f) } }
        return ScriptMark(args[0], android.graphics.Color.parseColor(color), 0f, 0f,
            number(2).coerceIn(0f, .5f), 0f, "", points)
    }
    val text = args[0] == "text"
    return ScriptMark(args[0], android.graphics.Color.parseColor(color), number(2), number(3),
        number(4).coerceIn(0f, if (text) .5f else 2f), if (text) 0f else number(5),
        if (text) args[5].take(100) else "")
}

@Composable
internal fun ScriptCanvas(marks: List<ScriptMark>, send: (String) -> Unit) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val path = remember { android.graphics.Path() }
    val latest by rememberUpdatedState(send)
    Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
        detectTapGestures { latest("tap:${it.x / size.width}:${it.y / size.height}") }
    }) {
        val canvas = drawContext.canvas.nativeCanvas
        for (mark in marks) {
            paint.color = mark.color
            val x = mark.x * size.width
            val y = mark.y * size.height
            when (mark.kind) {
                "line", "path", "bezier" -> {
                    val points = requireNotNull(mark.points)
                    path.rewind()
                    path.moveTo(points[0] * size.width, points[1] * size.height)
                    if (mark.kind == "bezier") {
                        for (i in 2 until points.size step 6) path.cubicTo(points[i] * size.width, points[i+1] * size.height,
                            points[i+2] * size.width, points[i+3] * size.height, points[i+4] * size.width, points[i+5] * size.height)
                    } else for (i in 2 until points.size step 2) path.lineTo(points[i] * size.width, points[i+1] * size.height)
                    paint.style = if (mark.w == 0f) Paint.Style.FILL else Paint.Style.STROKE
                    paint.strokeWidth = mark.w * size.height
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.FILL
                }
                "text" -> {
                    paint.textSize = mark.w * size.height
                    canvas.drawText(mark.label, x, y, paint)
                }
                "oval" -> canvas.drawOval(x, y, x + mark.w * size.width, y + mark.h * size.height, paint)
                else -> canvas.drawRect(x, y, x + mark.w * size.width, y + mark.h * size.height, paint)
            }
        }
    }
}
