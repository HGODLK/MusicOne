package com.musicone

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/**
 * 首个事件立即放行，之后每 [periodMs] 最多放行一次；期间的事件只保留最新一个，结束后一定补发，不会漏掉最后一次变动。
 * 用于缓存下载这类高频事件触发的整库重扫。
 */
internal fun <T> Flow<T>.throttleLatest(periodMs: Long): Flow<T> = conflate().transform {
    emit(it)
    delay(periodMs)
}
