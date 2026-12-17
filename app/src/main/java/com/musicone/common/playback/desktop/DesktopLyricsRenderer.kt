package com.musicone

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.RenderNode
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.animation.PathInterpolator
import androidx.annotation.RequiresApi
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.floor

/**
 * 桌面歌词渲染线程。悬浮窗与应用界面同在一个进程，若在主线程绘制，两个窗口每帧都要轮流等渲染线程，
 * 主线程失去流水线并行，应用页面动画会被拖慢；这里改在独立线程录制并提交画面，主线程只转交状态。
 * 只在切句、逐字推进、长句滚动和淡入淡出时请求帧；暂停、等待下一句、息屏和隐藏时停帧。
 * 公开方法可在任意线程调用，其余状态只在渲染线程读写。
 */
@RequiresApi(31)
internal class DesktopLyricsRenderer {
    private class Layer(val block: DesktopLyricBlock, var fromOffset: Float, var toOffset: Float, var fromAlpha: Float,
        var toAlpha: Float, var startMs: Long, var moveMs: Long, var fadeMs: Long) {
        fun offset(now: Long) = lerp(fromOffset, toOffset, progress(now, moveMs))
        fun alpha(now: Long) = lerp(fromAlpha, toAlpha, progress(now, fadeMs))
        fun running(now: Long) = now - startMs < maxOf(moveMs, fadeMs)
        private fun progress(now: Long, duration: Long) =
            if (duration <= 0L) 1f else EASING.getInterpolation(((now - startMs).toFloat() / duration).coerceIn(0f, 1f))
        private fun lerp(from: Float, to: Float, value: Float) = from + (to - from) * value
    }

    private val thread = HandlerThread("MusicOneDesktopLyrics", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    // Choreographer 按线程取实例，必须在渲染线程上获取。
    private var choreographer: Choreographer? = null
    private var renderer: HardwareRenderer? = null
    private val root = RenderNode("桌面歌词")
    private val clock = DesktopLyricClock()
    private val resolver = DesktopLyricResolver()
    private val frames = AnimationFrameSchedule()
    private var style: DesktopLyricStyle? = null
    private var reduceMotion = false
    private var fps = DesktopLyricsView.DESKTOP_MAX_FPS
    private var snapshot: SystemPlaybackPresentation? = null
    private var wordLeadMs = 0L
    private var current: Layer? = null
    private var exiting: Layer? = null
    private var frameTime = SystemClock.elapsedRealtime()
    // 播放快照撤走后歌词停在最后一帧，只让淡出和按压底色继续走。
    private var contentTime = frameTime
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var screenOn = true
    private var framePosted = false
    private var shownTarget = false
    private val contentAlpha = DesktopTween(0f)
    private val dragLevel = DesktopTween(0f)
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        handler.post {
            choreographer = Choreographer.getInstance()
            renderer = HardwareRenderer().apply {
                setContentRoot(root)
                isOpaque = false
                setName("MusicOne 桌面歌词")
            }
        }
    }

    private val frameCallback = Choreographer.FrameCallback { nanos ->
        framePosted = false
        if (!canDraw()) return@FrameCallback
        if (!frames.accept(nanos, fps)) postFrame() else {
            // 把帧时间戳换算到和播放进度一致的单调时钟，避免回调延迟导致插值跳动。
            frameTime = SystemClock.elapsedRealtime() - (System.nanoTime() - nanos).coerceAtLeast(0L) / 1_000_000L
            if (snapshot != null) {
                contentTime = frameTime
                refresh(contentTime)
            }
            drawFrame(nanos)
            schedule()
        }
    }
    private val wake = Runnable { requestFrame() }

    private inline fun onThread(crossinline block: () -> Unit): Boolean = handler.post { block() }

    fun applyStyle(value: DesktopLyricStyle, reduceMotion: Boolean, fps: Int) {
        onThread {
            this.reduceMotion = reduceMotion
            this.fps = fps.coerceAtMost(DesktopLyricsView.DESKTOP_MAX_FPS)
            if (style != value) {
                style = value
                rebuild()
            }
            requestFrame()
        }
    }

    fun present(value: SystemPlaybackPresentation) {
        onThread {
            val now = SystemClock.elapsedRealtime()
            // 同一首歌换地址、重播的间隙保持原句，不闪回歌名。
            if (!value.readyForPresentation && snapshot?.key?.trackId == value.key.trackId && current != null) {
                clock.freeze(now)
                snapshot = snapshot?.copy(advancing = false)
            } else {
                snapshot = value
                wordLeadMs = value.wordLeadMs
                clock.rebase(value.key, value.positionAt(now), value.advancing, now)
            }
            requestFrame()
        }
    }

    /** 停止更新内容，保留最后一帧画面等窗口淡出。 */
    fun suspendContent() {
        onThread { snapshot = null }
    }

    /** 淡入显示；已在显示时不重复播放。 */
    fun show() {
        onThread {
            if (shownTarget) return@onThread
            shownTarget = true
            contentAlpha.animate(SystemClock.elapsedRealtime(), SHOW_MS, 1f)
            requestFrame()
        }
    }

    /** 立即清空画面并停帧，窗口和排版都保留，再显示时不用重建。 */
    fun hideNow() {
        onThread {
            shownTarget = false
            contentAlpha.snap(0f)
            stopFrames()
            frameTime = SystemClock.elapsedRealtime()
            drawFrame(System.nanoTime())
        }
    }

    fun fadeOut() {
        onThread {
            if (!shownTarget) return@onThread
            shownTarget = false
            contentAlpha.animate(SystemClock.elapsedRealtime(), HIDE_MS, 0f)
            requestFrame()
        }
    }

    /** 按住时显出淡底，提示窗口范围。 */
    fun drag(target: Float) {
        onThread {
            dragLevel.animate(SystemClock.elapsedRealtime(), DRAG_MS, target)
            requestFrame()
        }
    }

    /** 双击时底色闪一下。 */
    fun flash() {
        onThread {
            dragLevel.animate(SystemClock.elapsedRealtime(), FLASH_MS, 1f, 0f)
            requestFrame()
        }
    }

    fun resetDrag() {
        onThread { dragLevel.snap(0f) }
    }

    fun setScreenOn(on: Boolean) {
        onThread {
            screenOn = on
            if (canDraw()) requestFrame() else stopFrames()
        }
    }

    fun attachSurface(value: Surface) {
        onThread {
            surface = value
            renderer?.setSurface(value)
            requestFrame()
        }
    }

    fun resize(w: Int, h: Int) {
        onThread {
            // 改宽度只影响对齐、滚动和两侧渐隐，不重建文字排版。
            if (w != width) {
                current?.block?.width = w.toFloat()
                exiting?.block?.width = w.toFloat()
            }
            width = w
            height = h
            root.setPosition(0, 0, w, h)
            requestFrame()
        }
    }

    /** 首次出现或尺寸变化时立即按新尺寸补一帧，画完再通知窗口，避免拉伸的旧画面闪一下。 */
    fun redraw(done: Runnable) {
        val posted = onThread {
            frameTime = SystemClock.elapsedRealtime()
            if (snapshot != null) {
                contentTime = frameTime
                refresh(contentTime)
            }
            drawFrame(System.nanoTime())
            main.post(done)
            schedule()
        }
        if (!posted) done.run()
    }

    /** 系统要求回调返回前不再使用这块画布，这里同步等渲染线程放手。 */
    fun detachSurface() {
        val latch = CountDownLatch(1)
        val posted = onThread {
            stopFrames()
            surface = null
            renderer?.setSurface(null)
            latch.countDown()
        }
        // 渲染线程卡住时最多等一会儿，避免主线程无响应。
        if (posted && !latch.await(DETACH_WAIT_MS, TimeUnit.MILLISECONDS)) Log.w(TAG, "桌面歌词渲染线程未及时释放画布")
    }

    fun release() {
        onThread {
            stopFrames()
            current?.block?.release()
            current = null
            exiting?.block?.release()
            exiting = null
            renderer?.destroy()
            renderer = null
            root.discardDisplayList()
        }
        thread.quitSafely()
    }

    private fun replace(layer: Layer?) {
        current?.block?.release()
        current = layer
    }

    /** 外观或尺寸变化直接换成新排版，不播放切句动画。 */
    private fun rebuild() {
        exiting?.block?.release()
        exiting = null
        val content = current?.block?.content ?: return
        replace(block(content)?.let { settled(it) })
    }

    private fun settled(block: DesktopLyricBlock) = Layer(block, 0f, 0f, 1f, 1f, 0L, 0L, 0L)

    private fun block(content: DesktopLyricContent): DesktopLyricBlock? {
        val value = style ?: return null
        return if (width > 0) DesktopLyricBlock(content, value, width.toFloat()) else null
    }

    private fun refresh(now: Long) {
        val value = snapshot ?: return
        val content = resolver.resolve(value, clock.position(now), now)
        val shown = current?.block?.content
        if (shown?.key != content.key) advance(shown, content, now)
        // 同一句的翻译或注音晚到时原位更新。
        else if (shown != content) block(content)?.let { updated ->
            val motion = current
            replace(if (motion == null) settled(updated) else Layer(updated, motion.fromOffset, motion.toOffset,
                motion.fromAlpha, motion.toAlpha, motion.startMs, motion.moveMs, motion.fadeMs))
        }
        exiting?.takeIf { !it.running(now) }?.let {
            it.block.release()
            exiting = null
        }
    }

    /** 最多两层：旧的退场层立即让位，当前句从现有位置和透明度接着离开。 */
    private fun advance(from: DesktopLyricContent?, to: DesktopLyricContent, now: Long) {
        val next = block(to) ?: return
        val value = style ?: return
        val transition = desktopLyricTransition(from?.key, to.key, reduceMotion)
        val scale = desktopTransitionScale(to)
        fun duration(millis: Int) = (millis * scale).toLong()
        val distance = when (transition) {
            DesktopLyricTransition.FADE -> 0f
            DesktopLyricTransition.FORWARD -> value.mainHeight / 2f
            DesktopLyricTransition.BACKWARD -> -value.mainHeight / 2f
        }
        exiting?.block?.release()
        exiting = current?.also {
            val offset = it.offset(now)
            val alpha = it.alpha(now)
            it.fromOffset = offset
            it.toOffset = if (distance == 0f) offset else -distance
            it.fromAlpha = alpha
            it.toAlpha = 0f
            it.startMs = now
            it.moveMs = duration(300)
            it.fadeMs = duration(if (reduceMotion) 120 else 220)
        }
        current = Layer(next, distance, 0f, 0f, 1f, now, duration(360), duration(if (reduceMotion) 160 else 300))
    }

    private fun drawFrame(vsyncNanos: Long) {
        val target = renderer ?: return
        if (surface == null || width <= 0 || height <= 0) return
        val canvas = root.beginRecording(width, height)
        try { drawContent(canvas) } finally { root.endRecording() }
        target.createRenderRequest().setVsyncTime(vsyncNanos).syncAndDraw()
    }

    private fun drawContent(canvas: Canvas) {
        val value = style ?: return
        val alpha = contentAlpha.valueAt(frameTime)
        // 隐藏时提交一帧空画面，下次显示不会先闪出旧内容。
        if (alpha <= 0f) return
        val save = if (alpha >= 1f) canvas.save()
            else canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (alpha * 255).toInt())
        val drag = dragLevel.valueAt(frameTime)
        if (drag > 0f) {
            val radius = 16f * value.density
            backgroundPaint.color = Color.argb((drag * 84f).toInt(), 0, 0, 0)
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, backgroundPaint)
        }
        val position = clock.position(contentTime)
        val wordPosition = position + wordLeadMs
        exiting?.let { drawLayer(canvas, it, position, wordPosition, value) }
        current?.let { drawLayer(canvas, it, position, wordPosition, value) }
        canvas.restoreToCount(save)
    }

    private fun drawLayer(canvas: Canvas, layer: Layer, position: Long, wordPosition: Long, style: DesktopLyricStyle) {
        val alpha = layer.alpha(contentTime)
        if (alpha <= 0f) return
        val save = if (alpha >= 1f) canvas.save()
            else canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (alpha * 255).toInt())
        canvas.translate(0f, DesktopLyricsView.VERTICAL_PADDING_DP * style.density + layer.offset(contentTime))
        layer.block.draw(canvas, position, wordPosition)
        canvas.restoreToCount(save)
    }

    private fun canDraw() = surface != null && width > 0 && height > 0 && screenOn && style != null

    /** 外部触发的刷新：隐藏且淡出已结束时不再出帧。 */
    private fun requestFrame() {
        if (shownTarget || contentAlpha.running(SystemClock.elapsedRealtime())) postFrame()
    }

    private fun postFrame() {
        if (framePosted || !canDraw()) return
        val target = choreographer ?: return
        framePosted = true
        handler.removeCallbacks(wake)
        target.postFrameCallback(frameCallback)
    }

    private fun schedule() {
        handler.removeCallbacks(wake)
        if (!canDraw()) return
        // 以刚画出的这一帧判断，保证淡入淡出和按压底色停在终值上。
        if (contentAlpha.running(frameTime) || dragLevel.running(frameTime)) {
            postFrame()
            return
        }
        if (!shownTarget) return
        val value = snapshot ?: return
        val now = SystemClock.elapsedRealtime()
        val position = clock.position(now)
        val wordPosition = position + value.wordLeadMs
        val layer = current
        val moving = layer?.running(now) == true || exiting != null
        if (moving || layer == null || value.advancing && layer.block.animating(position, wordPosition)) {
            postFrame()
            return
        }
        val waits = ArrayList<Long>(3)
        resolver.loadingDeadlineMs?.let { waits += it - now }
        if (value.advancing) {
            value.lyrics.getOrNull(desktopLineIndex(value.lyrics, position) + 1)?.let { waits += it.timeMs - position }
            layer.block.nextStartMs(position, wordPosition)?.let { waits += it }
        }
        waits.minOrNull()?.let { handler.postDelayed(wake, it.coerceIn(16L, 1_000L)) }
    }

    private fun stopFrames() {
        handler.removeCallbacks(wake)
        if (framePosted) choreographer?.removeFrameCallback(frameCallback)
        framePosted = false
    }

    companion object {
        private const val TAG = "MusicOneDesktopLyrics"
        const val SHOW_MS = 220L
        const val HIDE_MS = 180L
        private const val DRAG_MS = 180L
        private const val FLASH_MS = 360L
        private const val DETACH_WAIT_MS = 500L
        val EASING = PathInterpolator(.2f, 0f, 0f, 1f)
    }
}

/** 渲染线程上的补间，代替只能在主线程跑的 ValueAnimator；多个目标值按等距关键帧依次经过。 */
@RequiresApi(31)
private class DesktopTween(initial: Float) {
    private var keys = floatArrayOf(initial)
    private var startMs = 0L
    private var durationMs = 0L

    fun animate(nowMs: Long, millis: Long, vararg targets: Float) {
        keys = floatArrayOf(valueAt(nowMs), *targets)
        startMs = nowMs
        durationMs = millis
    }

    fun snap(value: Float) {
        keys = floatArrayOf(value)
        durationMs = 0L
    }

    fun running(nowMs: Long) = durationMs > 0L && nowMs - startMs < durationMs

    fun valueAt(nowMs: Long): Float {
        if (keys.size == 1 || durationMs <= 0L) return keys.last()
        val fraction = ((nowMs - startMs).toFloat() / durationMs).coerceIn(0f, 1f)
        val scaled = DesktopLyricsRenderer.EASING.getInterpolation(fraction) * (keys.size - 1)
        val index = floor(scaled).toInt().coerceIn(0, keys.size - 2)
        return keys[index] + (keys[index + 1] - keys[index]) * (scaled - index)
    }
}
