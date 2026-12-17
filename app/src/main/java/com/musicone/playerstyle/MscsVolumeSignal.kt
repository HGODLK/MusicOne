package com.musicone.playerstyle

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import com.musicone.ExperiencePreferences
import com.musicone.MediaVolumeController
import com.musicone.musicMotion
import com.musicone.mscsVolumeSignalActive
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

private const val VOLUME_SIGNAL_MS = 220

/**
 * `@volume` 信号：媒体音量 0～1，外部变化时平滑过渡。
 * 只有作品真正绑定且页面可见时才监听；数值在图层阶段读取，不触发页面重组。
 */
@Stable
internal class MscsVolumeSignal(private val controller: MediaVolumeController, initial: Float = 0f) {
    private val target = mutableFloatStateOf(initial.coerceIn(0f, 1f))
    private val shown = mutableFloatStateOf(target.floatValue)
    private var listening = false
    private val listener: () -> Unit = { target.floatValue = controller.level().fraction }

    fun value(): Float = shown.floatValue

    val active: Boolean get() = listening

    fun setActive(value: Boolean) {
        if (listening == value) return
        listening = value
        if (value) {
            target.floatValue = controller.level().fraction
            controller.addObserver(listener)
        } else {
            controller.removeObserver(listener)
        }
    }

    suspend fun animate() {
        snapshotFlow { target.floatValue }.collectLatest { goal ->
            val current = shown.floatValue
            when {
                ExperiencePreferences.options.reduceMotion || abs(goal - current) < .0005f -> shown.floatValue = goal
                else -> {
                    animate(current, goal, animationSpec = musicMotion(VOLUME_SIGNAL_MS)) { value, _ ->
                        shown.floatValue = value
                    }
                    shown.floatValue = goal
                }
            }
        }
    }
}

@Composable
internal fun rememberMscsVolumeSignal(used: Boolean, visible: Boolean, controller: MediaVolumeController): MscsVolumeSignal {
    val active = mscsVolumeSignalActive(used, visible)
    val signal = remember(controller) {
        MscsVolumeSignal(controller, if (used) controller.level().fraction else 0f)
    }
    DisposableEffect(signal, active) {
        signal.setActive(active)
        onDispose { signal.setActive(false) }
    }
    LaunchedEffect(signal, active) {
        if (active) signal.animate()
    }
    return signal
}
