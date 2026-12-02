package com.musicone

import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

internal val LocalPlayerAtmosphereFrameClock = staticCompositionLocalOf<PlayerAtmosphereFrameClock?> { null }

/** 流动与换色共用时钟，过渡结束或取消后立即回到低频，不改变真实动画时间。 */
internal class PlayerAtmosphereFrameClock(
    upstream: MonotonicFrameClock,
    configured: () -> AnimationFrameRate,
) : MonotonicFrameClock {
    private var crossfading = false
    private val clock = AnimationFrameClock(upstream, {
        val fps = configured().fps
        when {
            // 换色期间最高 60 帧（含自然过渡的长渐变），常态流动仍为八帧
            crossfading -> if (fps > 0) minOf(fps, TRANSITION_MAX_FPS) else TRANSITION_MAX_FPS
            fps > 0 -> minOf(fps, 8)
            else -> 8
        }
    })

    suspend fun <T> crossfade(block: suspend () -> T): T {
        crossfading = true
        // 换色期间自然过渡分析暂停（自然过渡自身的长渐变期间本就不分析）
        try { return AutoMixYieldGate.busyDuring { block() } } finally { crossfading = false }
    }

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = clock.withFrameNanos(onFrame)
}

/** 常态八帧；切歌时跟随全局 UI 帧率设置，选“跟随屏幕”时不限帧。 */
@Composable
internal fun PlayerAtmosphereAnimationEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val clock = checkNotNull(LocalPlayerAtmosphereFrameClock.current)
    LaunchedEffect(clock, *keys) { withContext(clock, block) }
}
