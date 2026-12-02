package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.AndroidUiDispatcher

/** 时钟数字共用最高六十帧的屏幕时钟，较低帧率沿用全局设置。 */
@Composable
internal fun rememberPhoneClockFrameClock(): MonotonicFrameClock = rememberCappedUiFrameClock(60)

/** 带帧率上限的屏幕时钟：全局设置更低时沿用全局设置，只抽帧，不改变动画时长。 */
@Composable
internal fun rememberCappedUiFrameClock(maxFps: Int): MonotonicFrameClock = remember(maxFps) {
    AnimationFrameClock(checkNotNull(AndroidUiDispatcher.Main[MonotonicFrameClock]), { uiAnimationFpsAtMost(maxFps) })
}
