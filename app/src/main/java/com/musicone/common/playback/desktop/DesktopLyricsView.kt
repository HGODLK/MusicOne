package com.musicone

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewConfiguration
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.ceil

/**
 * 桌面歌词画布：只承载独立画面并处理触摸，内容由 [DesktopLyricsRenderer] 在渲染线程绘制，
 * 主线程不再逐帧重绘，避免拖慢同进程的应用页面。
 */
@RequiresApi(31)
@SuppressLint("ViewConstructor")
internal class DesktopLyricsView(
    context: Context,
    private val onDrag: (gesture: DesktopLyricsGesture, dx: Float, dy: Float, finished: Boolean) -> Unit,
    private val onDoubleTap: () -> Unit,
    private val onConfigurationChange: () -> Unit,
) : SurfaceView(context), SurfaceHolder.Callback2 {
    private val renderer = DesktopLyricsRenderer()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // 独立画面放在悬浮窗内容之上，悬浮窗自身不画任何东西。
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
    }

    fun desiredHeight(style: DesktopLyricStyle): Int = ceil(style.height + VERTICAL_PADDING_DP * 2f * style.density).toInt()

    fun applyStyle(value: DesktopLyricStyle, reduceMotion: Boolean, fps: Int) = renderer.applyStyle(value, reduceMotion, fps)

    fun present(value: SystemPlaybackPresentation) = renderer.present(value)

    /** 停止更新内容，保留最后一帧画面等窗口淡出。 */
    fun suspendContent() = renderer.suspendContent()

    fun show() = renderer.show()

    fun hideNow() = renderer.hideNow()

    fun fadeOut() = renderer.fadeOut()

    /** 窗口移除后调用，结束渲染线程；之后不能再使用。 */
    fun release() = renderer.release()

    override fun surfaceCreated(holder: SurfaceHolder) = renderer.attachSurface(holder.surface)

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = renderer.resize(width, height)

    override fun surfaceDestroyed(holder: SurfaceHolder) = renderer.detachSurface()

    // 同步重绘由下方异步版本代替，画完由渲染线程通知。
    override fun surfaceRedrawNeeded(holder: SurfaceHolder) = Unit

    override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, drawingFinished: Runnable) = renderer.redraw(drawingFinished)

    override fun onDetachedFromWindow() {
        renderer.resetDrag()
        super.onDetachedFromWindow()
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        renderer.setScreenOn(screenState == SCREEN_STATE_ON)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onConfigurationChange()
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var lastX = 0f
    private var lastY = 0f
    private var startX = 0f
    private var dragging = false
    private var gesture = DesktopLyricsGesture.MOVE
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    /** 移动和调宽直接跟手，不加缓动；按住时显出淡底，提示窗口范围。 */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.rawX
                lastY = event.rawY
                startX = event.x
                dragging = false
                renderer.drag(1f)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastX
                val dy = event.rawY - lastY
                if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                    dragging = true
                    gesture = desktopLyricsGesture(startX, width.toFloat(), dx, dy)
                    lastX = event.rawX
                    lastY = event.rawY
                } else if (dragging) {
                    lastX = event.rawX
                    lastY = event.rawY
                    onDrag(gesture, dx, dy, false)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == 0 && event.pointerCount > 1) {
                // 第一根手指先抬起时换用余下的手指，窗口不跳动。
                lastX = event.getRawX(1)
                lastY = event.getRawY(1)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val doubleTap = !dragging && event.actionMasked == MotionEvent.ACTION_UP && tapped(event)
                if (dragging) onDrag(gesture, 0f, 0f, true)
                dragging = false
                if (doubleTap) {
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    renderer.flash()
                    onDoubleTap()
                } else renderer.drag(0f)
            }
        }
        return true
    }

    /** 记录一次单击；与上一次足够近时视为双击，并清掉记录避免三连击再触发。 */
    private fun tapped(event: MotionEvent): Boolean {
        if (event.eventTime - event.downTime > ViewConfiguration.getLongPressTimeout()) {
            lastTapTime = 0L
            return false
        }
        val double = lastTapTime != 0L && event.downTime - lastTapTime <= ViewConfiguration.getDoubleTapTimeout() &&
            abs(event.rawX - lastTapX) <= doubleTapSlop && abs(event.rawY - lastTapY) <= doubleTapSlop
        lastTapTime = if (double) 0L else event.eventTime
        lastTapX = event.rawX
        lastTapY = event.rawY
        return double
    }

    companion object {
        const val DESKTOP_MAX_FPS = 60
        // 上下留白，渲染线程按同一数值排版。
        const val VERTICAL_PADDING_DP = 8f
    }
}
