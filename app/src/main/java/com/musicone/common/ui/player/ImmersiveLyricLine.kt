package com.musicone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
internal fun ImmersiveLyricLine(
    sourceLine: TimedLyric,
    index: Int,
    currentLine: () -> Int,
    typography: LyricTypography,
    active: Boolean,
    animateEmphasis: Boolean = true,
    settleProgress: () -> Float = { 1f },
    playbackMotion: LyricPlaybackStepMotion,
    playbackStepActive: Boolean = false,
    smoothProgressMs: (() -> Long)? = null,
    align: LyricRowAlign = LyricRowAlign.LEFT,
    /** 歌曲本身从右向左书写；只影响中性文字方向，与对齐样式无关。 */
    rightToLeft: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    boundary: LyricLineBoundary? = null,
    freezeVisual: Boolean = false,
    holdWords: Boolean = false,
    layoutProof: LyricLayoutProof? = null,
    readingAnchor: PhoneLyricsReadingAnchor? = null,
    readingPane: LyricWindowPane? = null,
    stageCue: StageCue? = null,
) {
    if (MusicOneDiagnostics.enabled) SideEffect { MusicOneDiagnostics.lyricRowCompositions.incrementAndGet(); DiagnosticsLyricMotion.composed() }
    val line = remember(sourceLine) { lyricKeepKoreanWords(sourceLine) }
    val stageInk = LocalStageInk.current
    val reduced = ExperiencePreferences.options.reduceMotion
    val effect = remember(stageCue, stageInk, smoothProgressMs, reduced) {
        if (stageCue == null || stageInk == null) null
        else StageRow(stageCue, stageInk, smoothProgressMs ?: { stageCue.start }, reduced)
    }
    val align = effect?.let { it.cue.align(align, it.style) } ?: align
    val ink = effect?.let { fx ->
        val colors = fx.style.colors
        val id = fx.cue.voice.index
        if (colors.isNotEmpty() && id > 0 && !fx.cue.voice.chorus) colors[(id - 1) % colors.size] else null
    } ?: LocalContentColor.current
    val lyricStyle = LocalLyricStyleOverride.current
    val lyricWeight = lyricStyle?.fontWeight
    val defaultWeight = LocalLyricDefaultWeight.current
    val activeWeight = lyricStyle?.activeFontWeight
    val unplayed = lyricStyle?.unplayedColor?.takeIf { it != ink }
    val played = lyricStyle?.playedColor?.takeIf { it != ink }
    val wordEffects = lyricStyle?.words ?: LyricWordEffects.None
    val systemDensity = LocalDensity.current
    val lyricDensity = remember(systemDensity.density) { lyricDisplayDensity(systemDensity) }
    val activeSize = typography.activeSp * (effect?.takeIf { it.cue.backing }?.style?.backingScale ?: 1f)
    val activeLineHeight = typography.activeLineSp
    val translationSize = typography.translationSp
    val translationLineHeight = typography.translationLineSp
    val row = remember(playbackMotion, index) { playbackMotion.row(index) }
    DisposableEffect(playbackMotion, index) {
        playbackMotion.retain(index, row)
        onDispose { playbackMotion.release(index, row) }
    }
    // 行内只订阅与焦点的相对位置；单步切句时远处行的值不变，不随整片歌词重组。
    val current by remember(index, currentLine) { derivedStateOf { lyricRowFocusWindow(index, currentLine()) } }
    // 焦点强调仍登记真实焦点句，新补入的行按它初始化。
    SideEffect { if (!freezeVisual) playbackMotion.emphasize(index, currentLine(), animateEmphasis, playbackStepActive) }
    val density = lyricDensity
    val blurEffects = remember(density.density) { lyricBlurEffects(density.density) }

    val isCurrentOrRecent = index in (current - 1)..(current + 1)
    val verbatimEnabled = ExperiencePreferences.options.verbatimLyricAnimation
    val pageMoving = LocalPlayerLyricsMoving.current
    val preparingTurn = LocalPhonePlayerTurn.current?.preparing == true
    val canAnimateVerbatim = verbatimEnabled && line.words.isNotEmpty() && smoothProgressMs != null && isCurrentOrRecent
    val fontMode = ExperiencePreferences.options.fontMode
    val fontRevision = fontContentRevision(fontMode)
    val ownFont = lyricStyle?.fontFamily
    val baseAnnotated = remember(line.text, fontMode, fontRevision, ownFont) {
        if (ownFont != null) AnnotatedString(line.text) else lyricOriginalAnnotatedString(line.text, fontMode) }
    val emphasis = lyricRowEmphasis(lyricStyle, index, currentLine)
    val highlightRanges = remember(line.text, line.words) { lyricWordHighlightRanges(line) }
    SideEffect {
        if (holdWords && row.words.configured) playbackMotion.holdWords(index)
        else if (!freezeVisual || !row.words.configured) playbackMotion.configureWords(index, highlightRanges, smoothProgressMs,
            canAnimateVerbatim, index == current, animateEmphasis && !ExperiencePreferences.options.reduceMotion,
            allowTail = playbackStepActive && index == current - 1, bridgeMs = wordEffects.bindings.bridgeMs)
    }
    val rubyGroups = remember(line.transliteration, highlightRanges) { lyricRubyGroups(line, highlightRanges) }
    val textAlign = align.text
    val originalDirection = remember(line.text, rightToLeft) {
        when (strongTextDirectionOf(line.text)) {
            StrongTextDirection.RTL -> TextDirection.Rtl
            StrongTextDirection.LTR -> TextDirection.Ltr
            StrongTextDirection.NEUTRAL -> if (rightToLeft) TextDirection.Rtl else TextDirection.Ltr
        }
    }
    // 翻译保持其自身文本方向（中文／英文为 LTR），右对齐时不反转词序与标点。
    val translationDirection = remember(line.translation) {
        line.translation?.let(::contentTextDirection) ?: TextDirection.ContentOrLtr
    }
    // 样式在重组间复用，焦点附近的行重组时不重建样式对象。
    val effectiveWeight = if (activeWeight != null && index == current) activeWeight else lyricWeight
    val activeStyle = remember(activeSize, activeLineHeight, rubyGroups != null, typography, textAlign, originalDirection, effectiveWeight, defaultWeight, ownFont) {
        MusicOneTextStyles.lyricActive.copy(
            fontWeight = effectiveWeight?.let(::FontWeight) ?: defaultWeight,
            fontSize = activeSize.sp,
            lineHeight = activeLineHeight.sp,
            textAlign = textAlign,
            textDirection = originalDirection,
            fontFamily = ownFont ?: MusicOneTextStyles.lyricActive.fontFamily,
        ).let { if (rubyGroups != null) lyricRubyTextStyle(it, typography) else it }
    }
    val translationStyle = remember(translationSize, translationLineHeight, textAlign, translationDirection, ownFont) {
        MusicOneTextStyles.lyricTranslation.copy(
            fontSize = translationSize.sp,
            lineHeight = translationLineHeight.sp,
            textAlign = textAlign,
            textDirection = translationDirection,
            fontFamily = ownFont ?: MusicOneTextStyles.lyricTranslation.fontFamily,
        )
    }
    val textLayout = remember(line.text, typography, fontMode, fontRevision, align, effectiveWeight, ownFont) { mutableStateOf<TextLayoutResult?>(null) }
    val translationLayout = remember(line.translation, typography, fontMode, fontRevision, align, ownFont) { mutableStateOf<TextLayoutResult?>(null) }
    val paragraphWidth = remember { intArrayOf(0) }
    val readTextLayout = remember(textLayout) { { textLayout.value } }
    val readTranslationLayout = remember(translationLayout) { { translationLayout.value } }
    val updateTextLayout = remember(textLayout) { { result: TextLayoutResult -> textLayout.value = result } }
    val updateTranslationLayout = remember(translationLayout) { { result: TextLayoutResult -> translationLayout.value = result } }
    val rowCoordinates = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val readRowCoordinates = remember(rowCoordinates) { { rowCoordinates.value } }
    val latestCurrent by rememberUpdatedState(current)
    val latestSettle by rememberUpdatedState(settleProgress)
    val visualScale = remember(row, index, emphasis) { {
        val settle = if (index == latestCurrent) latestSettle().coerceIn(0f, 1f) else 1f
        (.925f + .075f * row.played.value.coerceIn(0f, 1f)) * (.94f + .06f * settle) * (emphasis?.scale ?: 1f)
    } }
    val boundaryPivotX = with(density) { 8.dp.toPx() - 8.dp.roundToPx() }
    val boundaryTransform = remember(row, playbackMotion, index, boundaryPivotX, align) {
        LyricLineVisualTransform(pivot = {
            val rowWidth = (rowCoordinates.value?.size?.width ?: 0).toFloat()
            val pivotX = when (align) {
                LyricRowAlign.LEFT -> boundaryPivotX
                LyricRowAlign.CENTER -> rowWidth / 2f
                LyricRowAlign.RIGHT -> rowWidth - boundaryPivotX
            }
            Offset(pivotX, (rowCoordinates.value?.size?.height ?: 0) / 2f)
        }, scale = visualScale, offset = { playbackMotion.offsetPx(index) })
    }
    val horizontalAlign = align.horizontal

    // 额外扩展模糊采样范围；正文仍保留原有 8dp 边距、换行宽度和缩放原点。
    CompositionLocalProvider(LocalDensity provides lyricDensity) {
        Layout(
            content = {
                // 只移除图层里的横向空白，换行上限、外伸留白和整行触摸范围保持原尺寸。
                Column(
                    modifier = Modifier.wrapContentWidth(horizontalAlign).graphicsLayer {
                        val settle = if (index == current) settleProgress().coerceIn(0f, 1f) else 1f
                        // 未播放句缩小至 0.925，当前及已播放句保留原字号（1.0），逐句接续不改变排版。
                        val edgeFraction = 8.dp.toPx() / size.width.coerceAtLeast(1f)
                        transformOrigin = TransformOrigin(align.pivotFraction(edgeFraction), .5f)
                        scaleX = visualScale()
                        scaleY = scaleX
                        PlayerMotionDiagnostics.sample("lyric-ink/$index") {
                            "index=$index current=$current rowAlpha=${row.opacity.value} alpha=${row.opacity.value * (.72f + .28f * settle)} " +
                                "wordStrength=${row.words.sweepStrength} boundary=${boundary != null}"
                        }
                        translationY = playbackMotion.offsetPx(index)
                        // 透明度和模糊都是图层属性，切句时只更新属性，不重绘这一行。
                        alpha = lyricRaisedOpacity(row.opacity.value, lyricStyle?.farOpacity) * (.72f + .28f * settle) * (emphasis?.opacity ?: 1f)
                        effect?.apply(this)
                        renderEffect = blurEffects[lyricRowBlurStep(maxOf(row.blur.value, (1f - settle) * 2f, emphasis?.blurDp ?: 0f))]
                    }.padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalAlignment = horizontalAlign,
                ) {
                    if (effect != null && effect.style.showNames && effect.cue.voice.name.isNotEmpty()) {
                        Text(effect.cue.voice.name, fontSize = 12.sp, color = ink.copy(alpha = .72f), maxLines = 1)
                    }
                    Text(
                        baseAnnotated,
                        onTextLayout = updateTextLayout,
                        style = activeStyle,
                        color = ink,
                        modifier = (effect?.body(Modifier, ink) ?: Modifier).lyricLineTint(ink, unplayed, played, { row.played.value }, { row.past.value }, { row.words.drawing })
                            .phoneLyricsReadingRow(readingAnchor, readingPane, index, readTextLayout)
                            .lyricTextBoundary(boundary, readTextLayout, readRowCoordinates,
                                prepare = layoutProof != null, transform = boundaryTransform,
                                contentKey = Triple(textLayout.value, highlightRanges, ink))
                            .lyricLayoutProof(layoutProof, index, false, readTextLayout, readTranslationLayout) { paragraphWidth[0] }
                            .lyricRubyDrawing(rubyGroups, readTextLayout, row.words, ink, typography, fontMode, fontRevision,
                                highlightRanges, unplayed, played, wordEffects)
                            .lyricWordAlphaDrawing(
                            ranges = highlightRanges,
                            textLayout = readTextLayout,
                            motion = row.words,
                            color = ink,
                            unplayed = unplayed,
                            played = played,
                            effects = wordEffects,
                            // 滚动状态放最后读，只有待预备的那一行订阅，其他行不随滚动起止重组。
                            prepareAhead = index == current + 2 && !freezeVisual && !pageMoving && verbatimEnabled &&
                                smoothProgressMs != null && readingPane?.listState?.isScrollInProgress != true,
                            prepareForTurn = preparingTurn && layoutProof != null && verbatimEnabled &&
                                smoothProgressMs != null && index in (current - 1)..(current + 2),
                        ),
                    )
                    line.translation?.let { translation ->
                        Text(
                            remember(translation, fontMode, fontRevision, ownFont) {
                                if (ownFont != null) AnnotatedString(translation) else musicOneUiAnnotatedString(translation, mode = fontMode) },
                            onTextLayout = updateTranslationLayout,
                            style = translationStyle,
                            color = lyricStyle?.translationColor ?: ink.copy(alpha = .72f),
                            modifier = (effect?.translation(Modifier) ?: Modifier).padding(top = 2.dp)
                                .lyricLineTint(ink, unplayed.takeIf { lyricStyle?.translationColor == null },
                                    played.takeIf { lyricStyle?.translationColor == null }, { row.played.value }, { row.past.value })
                                .lyricTextBoundary(boundary, readTranslationLayout, readRowCoordinates,
                                    prepare = layoutProof != null, transform = boundaryTransform,
                                    contentKey = translationLayout.value to ink)
                                .lyricLayoutProof(layoutProof, index, true, readTranslationLayout, readTextLayout) { paragraphWidth[0] },
                        )
                    }
                }
            },
            modifier = modifier.fillMaxWidth().onGloballyPositioned {
                rowCoordinates.value = it
                if (index == current) lyricTracePosition("MusicOne:lyric-row-y") { it.positionInRoot().y }
            }
                .clickable(enabled = active, onClick = onClick).padding(vertical = 5.dp),
        ) { children, constraints ->
            val overflow = 8.dp.roundToPx()
            val width = constraints.maxWidth.coerceAtLeast(1)
            val layerWidth = (width + overflow * 2).coerceAtMost(Int.MAX_VALUE)
            paragraphWidth[0] = (layerWidth - 16.dp.roundToPx() * 2).coerceAtLeast(0)
            val child = children.single().measure(constraints.copy(minWidth = layerWidth, maxWidth = layerWidth))
            val verticalOverflow = 6.dp.roundToPx()
            layout(width, (child.height - verticalOverflow * 2).coerceAtLeast(0)) {
                child.place(-overflow, -verticalOverflow)
            }
        }
    }
}
