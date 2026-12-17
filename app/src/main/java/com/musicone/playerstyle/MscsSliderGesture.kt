package com.musicone.playerstyle

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerInputScope
import com.musicone.PlayerOverscrollStyle
import com.musicone.playerProgressClamp

/**
 * 进度条与音量条共用的按压、拖动、松手与点按流程：超过触摸阈值才接管，
 * 越界继续拉出橡皮筋量，松手或取消都交给调用方收尾。
 */
internal suspend fun PointerInputScope.mscsSliderGesture(
    canStart: () -> Boolean,
    overscroll: () -> PlayerOverscrollStyle?,
    rawFraction: (Offset, Size) -> Float,
    adjust: (Float, Float) -> Float = { _, next -> next },
    onDown: () -> Unit = {},
    onBeginDrag: (Float, Float, PlayerOverscrollStyle?) -> Unit,
    onDrag: (Float, Float, PlayerOverscrollStyle?) -> Unit,
    onMoved: (Float) -> Unit = {},
    onEndDrag: (Float) -> Unit,
    onTap: (Float) -> Unit,
    onCancel: (Boolean) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown()
        if (!canStart()) return@awaitEachGesture
        down.consume()
        onDown()
        var moved = false
        var raw = rawFraction(down.position, Size(size.width.toFloat(), size.height.toFloat()))
        var value = playerProgressClamp(raw)
        var released = false
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!change.pressed) {
                    if (change.isConsumed) return@awaitEachGesture
                    change.consume()
                    released = true
                    break
                }
                if (!moved && (change.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                val bounds = Size(size.width.toFloat(), size.height.toFloat())
                val nextRaw = adjust(raw, rawFraction(change.position, bounds))
                raw = nextRaw
                value = playerProgressClamp(nextRaw)
                if (!moved) {
                    moved = true
                    onBeginDrag(value, nextRaw - value, overscroll())
                } else {
                    onDrag(value, nextRaw - value, overscroll())
                }
                change.consume()
                onMoved(value)
            }
        } finally {
            if (released) {
                if (moved) onEndDrag(value) else onTap(value)
            } else {
                onCancel(moved)
            }
        }
    }
}
