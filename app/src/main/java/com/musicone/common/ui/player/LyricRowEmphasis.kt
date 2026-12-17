package com.musicone

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlin.math.abs

/** 数据播放器给歌词行加的放大、显隐和远近模糊；图层阶段读取。 */
@Stable
internal class LyricRowEmphasis(private val focusScale: Float, private val focus: State<Float>,
    private val shown: State<Float>, private val blur: State<Float>) {
    val scale get() = 1f / focusScale + (1f - 1f / focusScale) * focus.value
    val opacity get() = shown.value
    val blurDp get() = blur.value
}

/** 没有声明这几项时返回空，歌词行不多建任何状态。 */
@Composable
internal fun lyricRowEmphasis(style: LyricStyleOverride?, index: Int, currentLine: () -> Int): LyricRowEmphasis? {
    if (style == null || style.activeScale == null && style.lines <= 0 && !style.farBlur) return null
    // 只关心附近几句，远处的行不随切句重组。
    val distance by remember(index, currentLine) { derivedStateOf { (index - currentLine()).coerceIn(-6, 6) } }
    val focus = animateFloatAsState(if (distance == 0) 1f else 0f, musicMotion(360), label = "歌词当前句放大")
    val shown = animateFloatAsState(if (style.shows(distance)) 1f else 0f, musicMotion(300), label = "歌词显示句数")
    val blur = animateFloatAsState(if (style.farBlur) ((abs(distance) - 1) * .7f).coerceIn(0f, 2f) else 0f,
        lyricRowBlurPlaybackSpec(), label = "歌词远近模糊")
    return remember(style.activeScale, focus, shown, blur) { LyricRowEmphasis(style.activeScale ?: 1f, focus, shown, blur) }
}
