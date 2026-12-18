package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

// 汉字字面顶部相对基线的高度；注音紧贴字面，不受行高和字体内边距影响。
private const val LYRIC_RUBY_GLYPH_TOP_EM = .88f
// 罗马音音节种类很少，整首歌共用排版结果，只有第一次遇到时才测量。
private const val LYRIC_RUBY_CACHE_SIZE = 256

private class LyricRubyMeasurer(val resolver: FontFamily.Resolver, val density: Density,
    val direction: LayoutDirection) {
    val measurer = TextMeasurer(resolver, density, direction, LYRIC_RUBY_CACHE_SIZE)
}

private var sharedRubyMeasurer: LyricRubyMeasurer? = null

private fun lyricRubyMeasurer(resolver: FontFamily.Resolver, density: Density, direction: LayoutDirection): TextMeasurer {
    val shared = sharedRubyMeasurer
    if (shared != null && shared.resolver === resolver && shared.direction == direction && shared.density == density)
        return shared.measurer
    return LyricRubyMeasurer(resolver, density, direction).also { sharedRubyMeasurer = it }.measurer
}

private class LyricRubyGlyph(val image: ImageBitmap, val offset: IntOffset, val group: Int) {
    val left get() = offset.x.toFloat()
    val right get() = (offset.x + image.width).toFloat()
    val top get() = offset.y.toFloat()
    val bottom get() = (offset.y + image.height).toFloat()
    // 只有柔边正好经过的音才用到渐变，其余音不创建着色器。
    val light by lazy(LazyThreadSafetyMode.NONE) { LyricWordLightDrawing(image, Offset(left, top)) }
}

/** 字组在行内的横向范围，整组共用一道柔边。 */
private class LyricRubyExtent(val left: Float, val right: Float, val rtl: Boolean)

private class LyricRubyScene(
    val groups: List<LyricRubyGroup>,
    val extents: Array<LyricRubyExtent?>,
    /** 没有逐字绑定时为空，绘制路径与原来一致。 */
    val anchors: Array<LyricRubyBinding?>?,
    val glyphs: List<LyricRubyGlyph>,
)

/** 注音画在正文同一绘制节点内，行级缩放、透明度、模糊和边界遮罩都自然跟随。 */
@Composable
internal fun Modifier.lyricRubyDrawing(
    groups: List<LyricRubyGroup>?,
    textLayout: () -> TextLayoutResult?,
    motion: LyricWordLightMotion,
    color: Color,
    typography: LyricTypography,
    fontMode: AppFontMode,
    fontRevision: Long = 0L,
    ranges: List<LyricHighlightRange> = emptyList(),
    unplayed: Color? = null,
    played: Color? = null,
    effects: LyricWordEffects = LyricWordEffects.None,
): Modifier {
    if (groups == null) return this
    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    val direction = LocalLayoutDirection.current
    val measurer = remember(resolver, density, direction) { lyricRubyMeasurer(resolver, density, direction) }
    val drawing = remember(groups, textLayout, motion, color, typography, fontMode, fontRevision, measurer,
        ranges, unplayed, played, effects) {
        Modifier.lyricDrawWithCache {
            val layout = textLayout()
            val scene = layout?.let {
                lyricRubyScene(groups, it, measurer, color, typography, fontMode, 1.dp.toPx(), size.width, this,
                    ranges, effects.bindings)
            }
            val tint = lyricWordTint(color, unplayed, played)
            // 与正文同一条波浪；静止的句子用不到，第一次动起来才算。
            val wave by lazy(LazyThreadSafetyMode.NONE) {
                if (layout == null || effects.bindings.overlap <= 0f) null
                else lyricWordWave(ranges, effects.bindings, lyricWordRenderParts(layout, ranges).second.map {
                    it to if (effects.bindings.splitChars) lyricWordPieces(layout, it) else emptyList() })
            }
            val softEdgePx = effects.softEdgeDp?.times(density.density)
            onDrawWithContent {
                drawContent()
                if (scene == null) return@onDrawWithContent
                val animated = motion.drawing
                val strength = motion.sweepStrength
                val spatial = motion.spatialLight
                val readable = motion.rangeCount
                val waving = if (animated && scene.anchors != null) wave else null
                waving?.update { range -> if (range < readable) motion.waveProgress(range) else 1f }
                var groupIndex = -1
                var groupProgress = 1f
                var extent: LyricRubyExtent? = null
                var pose: LyricWordPose? = null
                var pivot = Offset.Zero
                var filter: androidx.compose.ui.graphics.ColorFilter? = null
                for (glyph in scene.glyphs) {
                    if (glyph.group != groupIndex) {
                        groupIndex = glyph.group
                        extent = scene.extents[groupIndex]
                        groupProgress = if (!animated) 1f else scene.groups[groupIndex].progress { range ->
                            if (range < readable) motion.sweepProgress(range) else 1f
                        }
                        val anchor = if (animated) scene.anchors?.get(groupIndex) else null
                        pivot = anchor?.pivot ?: Offset.Zero
                        pose = anchor?.let {
                            lyricRubyPose(it, effects.bindings, strength, waving, motion::elapsed) { range ->
                                if (range < readable) motion.sweepProgress(range) else 1f
                            }
                        }
                        filter = if (animated) tint?.invoke(groupProgress) else null
                    }
                    val left = extent?.left ?: glyph.left
                    val right = extent?.right ?: glyph.right
                    val rtl = extent?.rtl == true
                    val width = (right - left).coerceAtLeast(1f)
                    val sweepWidth = lyricWordSweepWidth(softEdgePx, width)
                    val firstFrac = if (rtl) (right - glyph.right) / width else (glyph.left - left) / width
                    val lastFrac = if (rtl) (right - glyph.left) / width else (glyph.right - left) / width
                    val first = if (!animated) 1f else lyricWordSweepAlpha(groupProgress, firstFrac, strength, spatial, sweepWidth)
                    val last = if (!animated) 1f else lyricWordSweepAlpha(groupProgress, lastFrac, strength, spatial, sweepWidth)
                    val opacity = (pose?.alpha ?: 1f).coerceIn(0f, 1f)
                    val progress = groupProgress
                    val ink = filter
                    lyricRubyPosed(pose, pivot) {
                        if (first == last) {
                            // 位图只在像素网格上定位，缩放由行图层统一采样，字形不会逐帧重新取整。
                            drawImage(glyph.image, dstOffset = glyph.offset, alpha = first * opacity, colorFilter = ink,
                                filterQuality = FilterQuality.High)
                        } else {
                            // 按音节位图真实边界绘制，避免行首／行顶／行尾外伸注音在柔边扫过时被正文范围裁切。
                            glyph.light.draw(this, left, right, progress, strength, 0f, 1f, spatial, rtl,
                                glyph.left, glyph.top, glyph.right, glyph.bottom, sweepWidth, opacity, ink?.asAndroidColorFilter())
                        }
                    }
                }
            }
        }
    }
    return this.then(drawing)
}

private fun lyricRubyScene(
    groups: List<LyricRubyGroup>,
    layout: TextLayoutResult,
    measurer: TextMeasurer,
    color: Color,
    typography: LyricTypography,
    fontMode: AppFontMode,
    gapPx: Float,
    maxRight: Float,
    density: Density,
    ranges: List<LyricHighlightRange>,
    bindings: LyricWordBindings,
): LyricRubyScene? {
    val length = layout.layoutInput.text.length
    fun measure(text: String, fontSize: TextUnit): TextLayoutResult = measurer.measure(
        musicOneUiAnnotatedString(text, mode = fontMode),
        style = MusicOneTextStyles.lyricTranslation.copy(fontSize = fontSize, lineHeight = TextUnit.Unspecified),
        overflow = TextOverflow.Visible, softWrap = false, maxLines = 1,
    )
    val glyphs = ArrayList<LyricRubyGlyph>()
    val extents = arrayOfNulls<LyricRubyExtent>(groups.size)
    val anchors = if (bindings.binds.isEmpty()) null else arrayOfNulls<LyricRubyBinding>(groups.size)
    val base = typography.translationSp
    val glyphTop = with(density) { (typography.activeSp * LYRIC_RUBY_GLYPH_TOP_EM).sp.toPx() }
    val overhang = with(density) { (typography.activeSp * .35f).sp.toPx() }
    val indexed = groups.withIndex().filter { it.value.textStart < length }
    indexed.groupBy { layout.getLineForOffset(it.value.textStart) }.forEach { (visualLine, members) ->
        val ordered = members.mapNotNull { entry ->
            val group = entry.value
            val end = minOf(group.textEnd, length, layout.getLineEnd(visualLine, visibleEnd = true))
                .coerceAtLeast(group.textStart + 1)
            val bounds = lyricLineRangeBounds(layout, visualLine, group.textStart, end)
            if (bounds.isEmpty) null
            else Triple(entry, bounds, layout.getBidiRunDirection(group.textStart) == ResolvedTextDirection.Rtl)
        }.sortedBy { it.second.left }
        val spans = ordered.map { (entry, bounds, _) ->
            LyricRubySpan(bounds.left, bounds.right,
                entry.value.moras.sumOf { measure(it, base.sp).size.width }.toFloat())
        }
        val minimumRubySp = minOf(base, maxOf(7f, typography.activeSp * .22f))
        val minimumScale = (minimumRubySp / base).coerceIn(.4f, 1f)
        val placements = placeLyricRubyLine(spans, maxRight, overhang, gapPx * 2f, minimumScale)
        val baseline = layout.getLineBaseline(visualLine)
        ordered.forEachIndexed { memberIndex, (entry, textBounds, rtl) ->
            val (groupIndex, group) = entry
            val placement = placements[memberIndex]
            if (placement.scale <= 0f) return@forEachIndexed
            anchors?.set(groupIndex, lyricRubyBinding(layout, visualLine, group, textBounds, rtl, ranges, bindings))
            val fontSize = (base * placement.scale).sp
            var x = placement.left.roundToInt()
            group.moras.forEach { mora ->
                val measured = measure(mora, fontSize)
                val y = (baseline - glyphTop - gapPx - measured.size.height).roundToInt()
                val bounds = lyricRubyInkBounds(measured.size.width, measured.size.height,
                    with(density) { fontSize.toPx() })
                glyphs += LyricRubyGlyph(lyricRubyRaster(measured, bounds, color),
                    IntOffset(x + bounds.left, y + bounds.top), groupIndex)
                x += measured.size.width
            }
            extents[groupIndex] = LyricRubyExtent(placement.left.roundToInt().toFloat(), x.toFloat(), rtl)
        }
    }
    return LyricRubyScene(groups, extents, anchors, glyphs).takeIf { glyphs.isNotEmpty() }
}
