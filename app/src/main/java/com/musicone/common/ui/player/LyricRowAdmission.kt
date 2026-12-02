package com.musicone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos

/**
 * 屏外预建窗口的逐行放行：一次组合整屏歌词（排版、逐字时间轴、模糊）要 40～120ms，
 * 预建时每帧只放进少量真实歌词行，其余先占位，把开销摊到多帧；正常窗口默认全部放行。
 */
internal class LyricRowAdmission {
    var limit by mutableIntStateOf(Int.MAX_VALUE)
        private set

    fun admits(index: Int): Boolean = index < limit

    /** 从零开始逐帧放行；用于屏外预建窗口。 */
    fun restrict() { limit = 0 }

    /** 接为当前窗口时立即全部放行，剩余行（如有）在本帧一次补齐。 */
    fun admitAll() { limit = Int.MAX_VALUE }

    /** 每帧放行 [perFrame] 行，覆盖到 [total] 行后全部放行。 */
    suspend fun grow(total: Int, perFrame: Int = LYRIC_ROWS_ADMITTED_PER_FRAME) {
        while (limit < total.coerceAtMost(LYRIC_ROWS_ADMISSION_CAP)) {
            withFrameNanos { }
            if (limit == Int.MAX_VALUE) return
            limit += perFrame
        }
        admitAll()
    }
}

/** 当前歌词窗口的逐行放行状态；不在窗口内时为 null，表示全部放行。 */
internal val LocalLyricRowAdmission = staticCompositionLocalOf<LyricRowAdmission?> { null }

/** 每帧放行的歌词行数：单行组合约 3～8ms，两行在 120Hz 下也留有余量。 */
internal const val LYRIC_ROWS_ADMITTED_PER_FRAME = 2

/** 超过一屏可见行后不再逐帧放行，后续行由列表滚动时按需组合。 */
private const val LYRIC_ROWS_ADMISSION_CAP = 24
