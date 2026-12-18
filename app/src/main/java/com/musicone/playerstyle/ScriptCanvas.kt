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
    val w: Float, val h: Float, val label: String)

internal fun scriptMark(args: List<String>): ScriptMark {
    fun number(i: Int) = args[i].toFloat().also { require(it.isFinite() && it in -2f..2f) }
    val color = args[1]
    require(color.length == 7 || color.length == 9)
    val text = args[0] == "text"
    return ScriptMark(args[0], android.graphics.Color.parseColor(color), number(2), number(3),
        number(4).coerceIn(0f, if (text) .5f else 2f), if (text) 0f else number(5),
        if (text) args[5].take(100) else "")
}

@Composable
internal fun ScriptCanvas(marks: List<ScriptMark>, send: (String) -> Unit) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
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
