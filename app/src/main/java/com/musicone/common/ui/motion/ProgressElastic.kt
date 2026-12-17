package com.musicone

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 滑条拉过头时的弹性，全部可由播放页作者调整。 */
@Immutable
internal data class PlayerOverscrollStyle(
    /** 拉到底时轨道最多伸长的比例。 */
    val stretch: Float = .04f,
    /** 越大越容易拉长，越小越费力。 */
    val follow: Float = 3f,
    val stiffness: Float = PHONE_PLAYER_TURN_STIFFNESS,
    /** 1 直接收回，小于 1 会来回弹。 */
    val damping: Float = 1f,
)

/** 越拉越费力的橡皮筋：输入超出两端的比例，返回 -1～1 的拉伸程度。 */
internal fun playerOverscrollPull(raw: Float, style: PlayerOverscrollStyle = PlayerOverscrollStyle()): Float {
    if (!raw.isFinite() || raw == 0f) return 0f
    val force = abs(raw) * style.follow
    return (if (raw > 0f) 1f else -1f) * force / (1f + force)
}

/** 直线横向拉伸的固定端点：拖过右端（正）左端不动，拖过左端（负）右端不动。 */
internal fun playerProgressOverscrollAnchorX(direction: Float): Float = if (direction >= 0f) 0f else 1f

/** 竖向拉伸的固定端点：非 inverted 拖过顶端（正）固定底端，拖过底端（负）固定顶端；inverted 相反。 */
internal fun playerProgressOverscrollAnchorY(direction: Float, inverted: Boolean): Float {
    val towardEnd = direction >= 0f
    return if (inverted) { if (towardEnd) 0f else 1f } else { if (towardEnd) 1f else 0f }
}

/** 进度条与音量条共用的拉过头状态；回弹冲过头时朝同一端压缩，不会换到另一端伸长。 */
@Stable
internal class PlayerOverscrollState(private val scope: CoroutineScope) {
    private var amount by mutableFloatStateOf(0f)
    private var style by mutableStateOf(PlayerOverscrollStyle())
    private var job: Job? = null
    var direction by mutableFloatStateOf(1f)
        private set

    val scale: Float get() = (1f + amount * style.stretch).coerceAtLeast(.05f)

    /** [style] 为空表示作者没有开启。 */
    fun pull(raw: Float, style: PlayerOverscrollStyle?) {
        job?.cancel()
        if (style == null) { amount = 0f; return }
        this.style = style
        val value = playerOverscrollPull(raw, style)
        if (value != 0f) direction = if (value > 0f) 1f else -1f
        amount = abs(value)
    }

    fun release() {
        job?.cancel()
        val start = amount
        if (start == 0f) return
        val spec: FiniteAnimationSpec<Float> = if (ExperiencePreferences.options.reduceMotion)
            musicSpring(style.stiffness) else spring(style.damping, style.stiffness, .0125f)
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            Animatable(start).animateTo(0f, spec) { amount = value }
        }
    }

    fun dispose() { job?.cancel() }
}

/** 真正提交给播放器的进度始终夹在 0～1，越界只影响画面。 */
internal fun playerProgressClamp(value: Float): Float = value.coerceIn(0f, 1f)
