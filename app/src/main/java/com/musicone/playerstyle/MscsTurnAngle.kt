package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.musicone.PhonePlayerTurn
import com.musicone.motionLerp

/** 角度按转屏进度从起点插到终点；落在区间外时收在端点。 */
internal fun mscsTurnAngleAt(start: Float, end: Float, progress: Float): Float =
    motionLerp(start, end, progress.coerceIn(0f, 1f))

/** 固定手机物理方向时元素在画布里的等效角度：物理角度减去页面旋转，静止外观与写互补 rotate 一致。 */
internal fun mscsFixedLocalAngle(physical: Float, pageRotation: Int): Float = physical - pageRotation

/** 前后两份布局的角度、缩放、透明度或模糊不同，才需要转屏图层参与插值。 */
internal fun mscsTurnNeedsLayer(previous: MscsElementSpec?, next: MscsElementSpec?): Boolean {
    if (previous == null || next == null) return false
    val before = previous.extras ?: return false
    val after = next.extras ?: return false
    return before.rotate != after.rotate || before.scaleX != after.scaleX || before.scaleY != after.scaleY ||
        previous.opacity != next.opacity || previous.blurDp != next.blurDp
}

/** 跨组合保留的转向起点，避免元素重建时丢掉上一份布局的角度。 */
internal class MscsAngleStart {
    var source: Float? = null
}

/**
 * 横竖屏布局写了不同角度时，角度跟着转屏的进度走。两边写成互补的角度，
 * 元素在手机上的实际朝向就始终不变，看上去是平移进来的。
 */
internal class MscsTurnAngle(private val target: State<Float>, private val raw: State<Float>,
    private val turning: () -> Boolean, private val active: () -> Boolean, private val progress: () -> Float,
    private val start: MscsAngleStart) : State<Float> {
    private fun interpolated(end: Float, from: Float): Float = mscsTurnAngleAt(from, end, progress())

    /** 在开启新一轮转屏前记下眼前的角度；途中反向时从当前插值位置接着走。 */
    fun capture() {
        start.source = if (turning()) {
            start.source?.let { interpolated(raw.value, it) } ?: target.value
        } else target.value
    }

    override val value: Float get() {
        val live = active()
        val from = if (live) start.source else null
        val angle = if (turning() && from != null) interpolated(raw.value, from) else target.value
        // 转向结束后才丢掉起点；中途偶发读取不能把起点清掉。
        if (!live) start.source = null
        return angle
    }
}

@Composable
internal fun rememberMscsTurnAngle(angle: State<Float>, raw: Float, turn: PhonePlayerTurn?, key: String): State<Float> {
    if (turn == null) return angle
    val latestRaw = rememberUpdatedState(raw)
    val origin = remember(turn, key) { MscsAngleStart() }
    val turning = remember(angle, turn, key) {
        MscsTurnAngle(angle, latestRaw, { turn.isTurning && turn.orientationChanging }, { turn.isTurning },
            { turn.drawingProgress(key) }, origin)
    }
    DisposableEffect(turning) {
        turn.beforeLayoutChange(turning, turning::capture)
        onDispose { turn.removeLayoutChangeListener(turning) }
    }
    return turning
}
