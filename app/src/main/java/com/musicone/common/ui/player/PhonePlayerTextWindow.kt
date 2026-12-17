package com.musicone

import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/**
 * 竖屏歌名、歌手能露出多宽：封面页用到红心跟前，歌词页眉只剩小封面右侧。
 * 开合途中按封面页宽度排一次，只在绘制时收窄窗口；停在歌词页后才按页眉宽度排版，转屏和飞行取到的仍是真实大小。
 */
@Stable
internal class PhonePlayerTextWindow(headerProgress: () -> Float) {
    private var cover by mutableIntStateOf(0)
    private var header by mutableIntStateOf(0)
    private val atHeader by derivedStateOf { headerProgress() >= 1f }
    val visible: State<Int> = derivedStateOf { phonePlayerTextWindow(cover, header, headerProgress()) }

    /** 测量阶段调用，返回这次排版的最大宽度；只在停稳或离开歌词页眉时变化。 */
    fun measure(coverWidth: Int, headerWidth: Int): Int {
        cover = coverWidth
        header = headerWidth
        return if (atHeader) headerWidth else coverWidth
    }

    /** 此刻真正露出来的宽度，供飞行锚点使用。 */
    fun shown(measured: Int): Int = visible.value.let { if (it < 0) measured else minOf(measured, it) }
}

/** 途中的可见宽度，按未缩放的文字计；停在两端时返回 -1，沿用排版宽度。 */
internal fun phonePlayerTextWindow(cover: Int, header: Int, progress: Float): Int =
    if (cover <= 0 || progress <= 0f || progress >= 1f) -1
    else motionLerp(cover.toFloat(), header.toFloat(), progress).roundToInt()
