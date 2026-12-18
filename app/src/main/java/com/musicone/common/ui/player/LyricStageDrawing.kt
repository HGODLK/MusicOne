package com.musicone

import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.min

/** 只录制一次原始文字，复用其透明度轮廓。模糊层在正文下方，不影响字形清晰度。 */
internal fun Modifier.stageGlow(layers: List<InkGlow>, signal: (String) -> Float): Modifier {
    if (layers.isEmpty() || Build.VERSION.SDK_INT < 31) return this
    return drawWithCache {
        val base = obtainGraphicsLayer()
        val copies = layers.map { spec ->
            val radius = spec.radius * density
            val pad = ceil(radius * 1.5f).toInt()
            val layer = obtainGraphicsLayer().apply {
                colorFilter = ColorFilter.tint(spec.color)
                renderEffect = BlurEffect(radius, radius, TileMode.Decal)
            }
            layer.record(this, layoutDirection, IntSize(size.width.toInt() + 2 * pad, size.height.toInt() + 2 * pad)) {
                translate(pad.toFloat(), pad.toFloat()) { drawLayer(base) }
            }
            pad to layer
        }
        onDrawWithContent {
            var recorded = false
            for (i in layers.indices) {
                val spec = layers[i]
                val alpha = spec.strength * if (spec.from.isBlank()) 1f else signal(spec.from).coerceIn(0f, 1f)
                if (alpha < .003f) continue
                if (!recorded) {
                    base.record { this@onDrawWithContent.drawContent() }
                    recorded = true
                }
                val (pad, layer) = copies[i]
                layer.alpha = alpha
                translate(-pad.toFloat(), -pad.toFloat()) { drawLayer(layer) }
            }
            if (recorded) drawLayer(base) else drawContent()
        }
    }
}

internal class StageRow(val cue: StageCue, val ink: StageInk, val clock: () -> Long, val reduced: Boolean) {
    val style = ink.style
    private fun focus(now: Long) = if (!reduced) cue.focus(now, style)
        else if (now in cue.start until cue.end) 1f else 0f
    fun signal(key: String): Float = when (key) {
        "@line.focus" -> focus(clock())
        "@line.enter" -> cue.enter(clock(), style)
        "@line.leave" -> cue.leave(clock(), style)
        "@line.progress" -> cue.progress(clock())
        "@line.chorus" -> if (cue.voice.chorus) 1f else 0f
        "@line.background" -> if (cue.backing) 1f else 0f
        "@line.singerIndex" -> cue.voice.index.coerceAtLeast(0).toFloat()
        "@line.singerCount" -> cue.voice.count.toFloat()
        else -> ink.signal(key)
    }
    fun apply(layer: GraphicsLayerScope) = with(layer) {
        val now = clock()
        val f = focus(now)
        alpha *= style.inactive + (1f - style.inactive) * f
        if (!reduced) {
            translationY -= style.lift * density * f
            scaleX *= 1f + (style.focusScale - 1f) * f
            scaleY = scaleX
        }
    }
    fun translation(modifier: Modifier) = modifier.graphicsLayer {
        val weight = focus(clock() - if (reduced) 0 else style.translationDelay)
        alpha = style.translationDim + (1f - style.translationDim) * weight
    }.stageGlow(style.translationGlow, ::signal)

    fun body(modifier: Modifier, inkColor: Color): Modifier {
        if (!cue.gap) return modifier.stageGlow(ink.glow, ::signal)
        return modifier.drawWithContent {
            val count = style.dots
            val r = min(style.dotSize * density / 2f, min(size.height / 3, size.width / (count * 4f)))
            val progress = cue.progress(clock())
            val fade = if (reduced) 1f else ((1f - progress) * 10).coerceIn(0f, 1f)
            repeat(count) { i ->
                val p = (progress * count - i).coerceIn(0f, 1f)
                drawCircle(inkColor, r * if (reduced) 1f else .82f + .18f * p,
                    Offset(r * (1 + i * 4), size.height / 2), alpha = (.28f + .72f * p) * fade)
            }
        }
    }
}
