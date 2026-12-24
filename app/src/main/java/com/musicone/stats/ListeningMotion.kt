package com.musicone.stats

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import com.musicone.musicMotion

/** 统计页切换数据的统一时长。 */
internal const val STAT_MOTION_MS = 320

/** 数值换新：旧的上移淡出，新的从下方接上，与歌手页排序按钮同一套动效；key 不变时直接更新，不播动画。 */
@Composable
internal fun <T> StatValue(value: T, modifier: Modifier = Modifier, alignment: Alignment = Alignment.TopStart,
    key: (T) -> Any? = { it }, content: @Composable (T) -> Unit) {
    AnimatedContent(value, modifier, contentAlignment = alignment, contentKey = key, transitionSpec = {
        (fadeIn(musicMotion(220)) + slideInVertically(musicMotion(280)) { it / 3 }) togetherWith
            (fadeOut(musicMotion(160)) + slideOutVertically(musicMotion(220)) { -it / 3 }) using
            // 尺寸直接到位，避免同一行的其他文字逐帧重排。
            SizeTransform(clip = false) { _, _ -> snap() }
    }, label = "统计数值") { content(it) }
}

/** 一组数值整体过渡；中途换目标时从当前画面上的值接着变。只在绘制时读取。 */
@Stable
internal class StatMorph(initial: List<Float>) {
    private var from by mutableStateOf(initial)
    private var progress by mutableFloatStateOf(1f)
    var target by mutableStateOf(initial)
        private set
    val settled get() = progress >= 1f

    operator fun get(index: Int): Float {
        val start = from.getOrElse(index) { 0f }
        return start + (target.getOrElse(index) { 0f } - start) * progress
    }

    fun begin(next: List<Float>) {
        from = List(next.size) { get(it) }
        target = next
        progress = 0f
    }

    fun advance(value: Float) { progress = value }

    fun jump(next: List<Float>) {
        from = next
        target = next
        progress = 1f
    }
}

/** data 变化时过渡到新目标；data 不变（例如只是点选了某根柱子）时立即更新。 */
@Composable
internal fun rememberStatMorph(target: List<Float>, data: Any): StatMorph {
    val morph = remember { StatMorph(target) }
    val shown = remember { mutableStateOf(data) }
    LaunchedEffect(target, data) {
        if (morph.target == target && morph.settled) shown.value = data
        else if (shown.value == data && morph.settled) morph.jump(target)
        else {
            shown.value = data
            morph.begin(target)
            animate(0f, 1f, animationSpec = musicMotion(STAT_MOTION_MS)) { value, _ -> morph.advance(value) }
        }
    }
    return morph
}

/** 只裁上下边：高度过渡时不盖住下一组，横移的内容又不会在左右被切掉。 */
internal fun Modifier.clipVertically() = drawWithContent {
    clipRect(left = -size.width, top = 0f, right = size.width * 2, bottom = size.height) { this@drawWithContent.drawContent() }
}
