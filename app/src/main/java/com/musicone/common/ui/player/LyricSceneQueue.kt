package com.musicone

import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * 逐字场景的排队：正在唱的那句立即建立，上下句让到后面几帧，每帧至多一句。
 * 没轮到的先画整句，刚打开歌词时不会把几句的逐字图层挤在同一帧里。只在主线程绘制时使用。
 */
internal class LyricSceneQueue(private val nextFrame: (() -> Unit) -> Unit) {
    private var taken = false
    private var waiting = false
    private var scheduled = false
    private var turn by mutableIntStateOf(0)

    /** [asked] 为这一句之前是否已经排过；返回 false 时调用处会在轮到它的那一帧重画。 */
    fun admit(focused: Boolean, asked: Boolean): Boolean {
        val admitted = focused || asked && !taken
        if (admitted) taken = true else {
            turn
            waiting = true
        }
        if (!scheduled) {
            scheduled = true
            nextFrame {
                scheduled = false
                taken = false
                if (waiting) {
                    waiting = false
                    turn++
                }
            }
        }
        return admitted
    }

    companion object {
        val Main by lazy(LazyThreadSafetyMode.NONE) {
            LyricSceneQueue { run -> Choreographer.getInstance().postFrameCallback { run() } }
        }
    }
}
