package com.musicone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.unit.IntRect
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 逐字辉光在后台生成并缓存，只在主线程读写登记。
 * 跟着字形位图一起回收：歌词文字的位图缓存淘汰了这一句，它的辉光也随之释放。
 */
internal object LyricGlowStore {
    private data class Key(val crop: IntRect, val peakPx: Float)

    private val scope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private val worker = Dispatchers.Default.limitedParallelism(2)
    private val inks = WeakHashMap<ImageBitmap, HashMap<Key, LyricGlowInk>>()
    private var waiting = false
    private var revealUntilNanos = 0L
    private var ticker: Job? = null

    /** 有人在等的辉光生成好、或正在浮现时变化；绘制时读取。 */
    var revision by mutableIntStateOf(0)
        private set

    fun awaited() { waiting = true }

    fun request(source: ImageBitmap, crop: IntRect, peakPx: Float): LyricGlowInk =
        inks.getOrPut(source) { HashMap() }.getOrPut(Key(crop, peakPx)) {
            LyricGlowInk().also { ink ->
                val bitmap = source.asAndroidBitmap()
                scope.launch {
                    val levels = withContext(worker) { lyricGlowLevels(bitmap, crop, peakPx) }
                    ink.readyAtNanos = System.nanoTime()
                    ink.levels = levels
                    if (waiting) reveal(ink.readyAtNanos)
                }
            }
        }

    /** 暂停时没有播放时钟带动重画，浮现期间自己逐帧推进，结束后停下。 */
    private fun reveal(nowNanos: Long) {
        revealUntilNanos = nowNanos + LYRIC_GLOW_REVEAL_NANOS
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (System.nanoTime() < revealUntilNanos) {
                withFrameNanos { }
                revision++
            }
            waiting = false
            withFrameNanos { }
            revision++
        }
    }
}
