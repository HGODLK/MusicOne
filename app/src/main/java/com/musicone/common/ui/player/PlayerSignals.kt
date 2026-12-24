package com.musicone
import com.musicone.playerpage.*

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.asin
import kotlin.math.exp

/** 平滑后的律动数值，绘制阶段直接读取；上升快、回落慢，鼓点清楚又不闪。 */
@Stable
internal class AudioLevelsState : PlayerAudioLevels {
    var available by androidx.compose.runtime.mutableStateOf(false)
        private set
    private val shown = FloatArray(AUDIO_LEVEL_VALUES)
    private val target = FloatArray(AUDIO_LEVEL_VALUES)
    private var revision by mutableIntStateOf(0)

    internal fun at(index: Int): Float { revision; return shown[index] }
    override val level get() = at(AudioLevelIndex.LEVEL)
    override val bass get() = at(AudioLevelIndex.BASS)
    override val mid get() = at(AudioLevelIndex.MID)
    override val treble get() = at(AudioLevelIndex.TREBLE)
    override val bandCount get() = AUDIO_LEVEL_BANDS
    override fun band(index: Int): Float = if (index in 0 until AUDIO_LEVEL_BANDS) at(AudioLevelIndex.BANDS + index) else 0f

    /** 返回 true 表示画面已经静止，可以停止逐帧更新。 */
    fun advance(nowNanos: Long, elapsedMs: Float): Boolean {
        available = AudioLevels.read(nowNanos, target)
        if (!available) target.fill(0f)
        val rise = 1f - exp(-elapsedMs / 22f)
        val fall = 1f - exp(-elapsedMs / 150f)
        var moving = false
        for (index in shown.indices) {
            val next = if (index >= AUDIO_WAVE) target[index] else shown[index] + (target[index] - shown[index]) * if (target[index] > shown[index]) rise else fall
            val settled = if (next < .002f && target[index] == 0f) 0f else next
            if (settled != shown[index]) moving = true
            shown[index] = settled
        }
        if (moving) revision++
        return !moving
    }
}

/** active 为 false、暂停或开了“减少动态效果”时不分析、不逐帧更新。 */
@Composable
internal fun rememberAudioLevels(active: Boolean, playing: Boolean): AudioLevelsState {
    val state = remember { AudioLevelsState() }
    val listening = active && playing && !ExperiencePreferences.options.reduceMotion
    DisposableEffect(listening) {
        if (listening) AudioLevels.listen()
        onDispose { if (listening) AudioLevels.release() }
    }
    val latest by rememberUpdatedState(listening)
    LaunchedEffect(listening) {
        var previous = 0L
        while (true) {
            val frame = withFrameNanos { it }
            val still = state.advance(System.nanoTime(), if (previous == 0L) 16f else (frame - previous) / 1_000_000f)
            previous = frame
            if (still && !latest) break
        }
    }
    return state
}

/** 手机倾斜量，-1～1；长时间保持一个姿势会慢慢回到中间。 */
@Stable
internal class DeviceTiltState : PlayerTilt {
    override var x by mutableFloatStateOf(0f)
        private set
    override var y by mutableFloatStateOf(0f)
        private set
    private val filter = DeviceTiltFilter()

    fun update(gravityX: Float, gravityY: Float, gravityZ: Float, rotation: Int, timestampNanos: Long) {
        filter.update(gravityX, gravityY, gravityZ, rotation, timestampNanos)
        x = filter.x
        y = filter.y
    }

    fun reset() { filter.reset(); x = 0f; y = 0f }
}

/** 把重力方向换算成屏幕左右、前后的倾角，再减去最近的持握姿势。 */
internal class DeviceTiltFilter {
    var x = 0f; private set
    var y = 0f; private set
    private var restX = 0f
    private var restY = 0f
    private var last = 0L

    fun reset() { last = 0L; x = 0f; y = 0f }

    /** rotation 是画面相对手机自然方向的角度：0、90、180、-90。 */
    fun update(gravityX: Float, gravityY: Float, gravityZ: Float, rotation: Int, timestampNanos: Long) {
        val length = kotlin.math.sqrt(gravityX * gravityX + gravityY * gravityY + gravityZ * gravityZ)
        if (length < 1f) return
        val (right, up) = when (((rotation % 360) + 360) % 360) {
            90 -> -gravityY to gravityX
            180 -> -gravityX to -gravityY
            270 -> gravityY to -gravityX
            else -> gravityX to gravityY
        }
        // 右边压低为正；顶部向后倒为正。
        val angleX = -degrees(right / length)
        val angleY = -degrees(up / length)
        if (last == 0L) { restX = angleX; restY = angleY; last = timestampNanos; return }
        val elapsed = ((timestampNanos - last) / 1_000_000_000f).coerceIn(0f, .25f)
        last = timestampNanos
        val settle = 1f - exp(-elapsed / REST_SECONDS)
        restX += (angleX - restX) * settle
        restY += (angleY - restY) * settle
        val smooth = 1f - exp(-elapsed / .09f)
        x += (((angleX - restX) / FULL_DEGREES).coerceIn(-1f, 1f) - x) * smooth
        y += (((angleY - restY) / FULL_DEGREES).coerceIn(-1f, 1f) - y) * smooth
    }

    private fun degrees(value: Float) = (asin(value.coerceIn(-1f, 1f).toDouble()) * 180.0 / Math.PI).toFloat()

    private companion object { const val REST_SECONDS = 5f; const val FULL_DEGREES = 25f }
}

@Composable
internal fun rememberDeviceTilt(active: Boolean, rotation: Int = LocalPhonePlayerRotation.current): DeviceTiltState {
    val state = remember { DeviceTiltState() }
    val context = LocalContext.current
    val view = LocalView.current
    val canvasRotation by rememberUpdatedState(rotation)
    val listening = active && !ExperiencePreferences.options.reduceMotion
    LifecycleResumeEffect(listening) {
        val manager = if (listening) context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager else null
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val display = when (view.display?.rotation) {
                    Surface.ROTATION_90 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_270 -> 270
                    else -> 0
                }
                state.update(event.values[0], event.values[1], event.values[2], display + canvasRotation, event.timestamp)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) manager?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onPauseOrDispose { if (sensor != null) manager?.unregisterListener(listener); state.reset() }
    }
    return state
}
