package com.musicone

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 角度收束阈值，和原生转向共用同一弹簧刚度，保证自建页正反横屏切换沿用同一运动语言。 */
private const val PHONE_CUSTOM_ROTATION_THRESHOLD = .05f

/** 自建播放页目标角度变化时保留当前位置与速度，动画途中可随时反向或锁定竖屏。 */
@Stable
internal class PhoneCustomPlayerRotation(
    private val scope: CoroutineScope,
    initialRotation: Int = 0,
) {
    private val angle = Animatable(initialRotation.toFloat())
    private var velocity = 0f
    private var generation = 0
    private var job: Job? = null

    var targetRotation by mutableIntStateOf(initialRotation)
        private set

    /** 当前绘制角度只在图层属性阶段读取，避免逐帧触发重组。 */
    val currentAngle: Float get() = angle.value

    val moving: Boolean get() = job?.isActive == true

    /** 目标改变时取消旧任务，用保存的速度从当前角度继续，不瞬移也不等待旧动画收尾。 */
    fun retarget(rotation: Int) {
        if (rotation == targetRotation && (job?.isActive == true || angle.value == rotation.toFloat())) return
        targetRotation = rotation
        val initialVelocity = velocity
        val token = ++generation
        job?.cancel()
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                angle.animateTo(rotation.toFloat(),
                    musicSpring(stiffness = PHONE_PLAYER_TURN_STIFFNESS,
                        visibilityThreshold = PHONE_CUSTOM_ROTATION_THRESHOLD),
                    initialVelocity = initialVelocity) {
                    if (token == generation) this@PhoneCustomPlayerRotation.velocity = this.velocity
                }
                // 弹簧阈值收敛后贴齐端点，保证静止时旋转角和覆盖缩放精确回到 0／±90。
                if (token == generation) angle.snapTo(rotation.toFloat())
            } finally {
                if (token == generation) velocity = 0f
            }
        }
    }
}

/** 目标横屏（正反两个方向）时与物理竖屏窗口交换宽高；竖屏沿用原窗口尺寸。 */
internal fun phoneCustomPlayerChildSize(hostWidth: Int, hostHeight: Int, rotation: Int): IntSize =
    if (rotation != 0) IntSize(hostHeight, hostWidth) else IntSize(hostWidth, hostHeight)

/**
 * 旋转途中按当前角度放大目标形态内容，保证物理窗口四角始终落在内容内部。
 * 内容尺寸是目标形态下的测量尺寸；横屏内容的物理窗口宽高与内容互换。端点角度返回 1。
 */
internal fun phoneCustomPlayerCoverScale(angleDegrees: Float, contentWidth: Float, contentHeight: Float,
    landscape: Boolean): Float {
    if (!angleDegrees.isFinite() || contentWidth <= 0f || contentHeight <= 0f) return 1f
    val hostWidth = if (landscape) contentHeight else contentWidth
    val hostHeight = if (landscape) contentWidth else contentHeight
    val radians = angleDegrees * Math.PI / 180.0
    val c = abs(cos(radians)).toFloat()
    val s = abs(sin(radians)).toFloat()
    val scale = maxOf((hostWidth * c + hostHeight * s) / contentWidth,
        (hostWidth * s + hostHeight * c) / contentHeight)
    return scale.coerceAtLeast(1f)
}

/**
 * 自建播放页的旋转宿主：替换自建页分支里的 PhonePlayerWindowHost 使用。
 * animated 为 false 时画布直接停在目标方向，由页面内的元素各自转向。
 * 目标形态立即测量，视觉角度用弹簧连续过渡，正反横屏互转和途中反向都可打断；仅包裹自建页内容，不改变原生播放页。
 */
@Composable
internal fun PhoneCustomPlayerRotationHost(rotationDegrees: Int, modifier: Modifier = Modifier, animated: Boolean = true,
    content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    // 首次挂载直接停在目标角度，开合首帧与原来的静态旋转一致。
    val rotation = remember(scope) { PhoneCustomPlayerRotation(scope, rotationDegrees) }
    LaunchedEffect(rotationDegrees) { rotation.retarget(rotationDegrees) }
    val landscape = rotationDegrees != 0
    Layout(
        modifier = modifier.fillMaxSize().clipToBounds(),
        content = {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val angle = if (animated) rotation.currentAngle else rotationDegrees.toFloat()
                val scale = phoneCustomPlayerCoverScale(angle, size.width.toFloat(), size.height.toFloat(), landscape)
                transformOrigin = TransformOrigin.Center
                rotationZ = angle
                scaleX = scale
                scaleY = scale
            }) { content() }
        },
    ) { children, limits ->
        val width = limits.maxWidth
        val height = limits.maxHeight
        val childSize = phoneCustomPlayerChildSize(width, height, rotationDegrees)
        val child = children.single().measure(Constraints.fixed(childSize.width, childSize.height))
        layout(width, height) {
            child.place((width - child.width) / 2, (height - child.height) / 2)
        }
    }
}
