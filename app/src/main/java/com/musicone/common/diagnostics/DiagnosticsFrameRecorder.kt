package com.musicone

import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 逐帧耗时记录：系统帧回报在独立线程接收，写进预分配数组（约 3 分钟），不逐帧分配对象。
 * 每帧判定三档：
 * - 迟到 ▲：总耗时超过系统给的截止时长（按系统帧时间线这一帧赶不上原定刷新，屏幕会重复上一帧，肉眼是“抖一下”）；
 * - 慢帧 △ / 掉帧 ✗：超过截止 1.5 / 2 倍（JankStats 口径）；
 * - 跳拍 ⇢：与上一帧的计划刷新时刻相隔超过 1.5 个刷新周期（连续动画期间说明中间漏了刷新）。
 * 连续慢帧／掉帧整理成事件；切句、开合歌词等事件前后的逐帧窗口由 [DiagnosticsFrameWindows] 统计。
 * 注意：帧回报是渲染流水线耗时，不等于面板实际呈现，结论要结合“回报丢失”一起看。
 */
@RequiresApi(24)
internal object DiagnosticsFrameRecorder {
    private const val CAP = 16384
    private const val BURST_GAP_MS = 1000L
    private const val BURST_BEFORE_MS = 1000L
    private const val BURST_AFTER_MS = 300L
    private const val CONTINUOUS_GAP_NS = 250_000_000L

    private val thread by lazy { HandlerThread("MusicOneDiagFrames").apply { start() } }
    val handler by lazy { Handler(thread.looper) }

    // —— 帧环形缓冲（只在记录线程读写） ——
    private val vsync = LongArray(CAP)
    private val total = IntArray(CAP)      // 以下单位均为微秒
    private val delay = IntArray(CAP)
    private val input = IntArray(CAP)
    private val anim = IntArray(CAP)
    private val layout = IntArray(CAP)
    private val draw = IntArray(CAP)
    private val sync = IntArray(CAP)
    private val issue = IntArray(CAP)
    private val swap = IntArray(CAP)
    private val gpu = IntArray(CAP)
    private val deadline = IntArray(CAP)
    private val interval = IntArray(CAP)
    private val skipped = IntArray(CAP)
    private val mask = IntArray(CAP)
    private var head = 0
    private var count = 0
    private var lastVsync = 0L

    // —— 每秒汇总 ——
    private val seconds = DiagnosticsRing<String>(1800)
    private var bucketStart = 0L
    private var bFrames = 0
    private var bLate = 0
    private var bSlow = 0
    private var bJank = 0
    private var bSkip = 0
    private var bMax = 0
    private var bSum = 0L
    private var bUi = 0L
    private var bGpu = 0L
    private var bIssue = 0L
    private var bSync = 0L
    private var bDeadline = 0L
    private var bMask = 0
    private var lostReports = 0
    private var bLost = 0
    private var lastGc = -1L
    private var lastBlockingGc = -1L

    // —— 掉帧事件 ——
    private val bursts = DiagnosticsRing<String>(60)
    private var burstStart = -1L
    private var burstLast = -1L
    private var burstJanks = 0
    private var burstSlows = 0
    private var burstWorst = 0
    private var burstGc = 0L
    private var burstBlockingGc = 0L
    private var burstSeq = 0
    @Volatile private var refreshRate = 60f
    @Volatile private var attachedWindow: Window? = null

    class Stats {
        var frames = 0; var late = 0; var slow = 0; var jank = 0; var skips = 0
        var maxTotal = 0; var maxUi = 0; var maxDelay = 0; var maxRt = 0; var maxGpu = 0
        var worstAt = 0L
    }

    private val listener = Window.OnFrameMetricsAvailableListener { window, metrics, dropped ->
        onFrame(window, metrics, dropped)
    }
    private val closeCheck = Runnable { maybeCloseBurst(android.os.SystemClock.uptimeMillis()) }

    fun attach(activity: ComponentActivity) {
        val window = activity.window
        if (attachedWindow === window) return
        attachedWindow?.let { runCatching { it.removeOnFrameMetricsAvailableListener(listener) } }
        attachedWindow = window
        window.addOnFrameMetricsAvailableListener(listener, handler)
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
                if (attachedWindow === window) attachedWindow = null
            }
        })
        MusicOneDiagnostics.event("帧", "已挂上主界面帧记录")
    }

    fun clear() = handler.post {
        count = 0; head = 0; lastVsync = 0L; seconds.clear(); bursts.clear(); burstStart = -1L; lostReports = 0
    }

    fun recentSeconds(limit: Int): List<String> = seconds.snapshot().takeLast(limit)
    fun recentBursts(limit: Int): List<String> = bursts.snapshot().takeLast(limit)
    fun burstCount(): Int = burstSeq
    fun totalLostReports(): Int = lostReports
    fun refreshRate(): Float = refreshRate

    /** 在记录线程上执行并等待结果（供 dumpsys 后台线程读取逐帧缓冲）。 */
    fun <T> onRecorderThread(block: () -> T): T? {
        var result: T? = null
        val latch = CountDownLatch(1)
        handler.post { try { result = block() } finally { latch.countDown() } }
        return if (latch.await(5, TimeUnit.SECONDS)) result else null
    }

    private fun onFrame(window: Window, metrics: FrameMetrics, dropped: Int) {
        if (!MusicOneDiagnostics.recording) return
        lostReports += dropped
        bLost += dropped
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        val v = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val vMs = v / 1_000_000L
        if (bucketStart == 0L || vMs - bucketStart >= 1000L) closeBucket(window, vMs)
        val frameNs = (1_000_000_000L / refreshRate.coerceAtLeast(1f)).toLong()
        val deadlineNs = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE).takeIf { it > 0 } ?: frameNs else frameNs
        val totalNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val gap = if (lastVsync > 0) v - lastVsync else 0L
        val skip = if (gap > frameNs * 3 / 2 && gap < CONTINUOUS_GAP_NS) (gap.toDouble() / frameNs).roundToInt() - 1 else 0
        lastVsync = v
        val i = head
        vsync[i] = v
        total[i] = us(totalNs)
        delay[i] = us(metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION))
        input[i] = us(metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION))
        anim[i] = us(metrics.getMetric(FrameMetrics.ANIMATION_DURATION))
        layout[i] = us(metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION))
        draw[i] = us(metrics.getMetric(FrameMetrics.DRAW_DURATION))
        sync[i] = us(metrics.getMetric(FrameMetrics.SYNC_DURATION))
        issue[i] = us(metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION))
        swap[i] = us(metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION))
        gpu[i] = if (Build.VERSION.SDK_INT >= 31) us(metrics.getMetric(FrameMetrics.GPU_DURATION)) else -1
        deadline[i] = us(deadlineNs)
        interval[i] = us(frameNs)
        skipped[i] = skip
        val m = MusicOneDiagnostics.flagMask()
        mask[i] = m
        head = (head + 1) % CAP
        if (count < CAP) count++

        val late = totalNs > deadlineNs
        val slow = totalNs > deadlineNs * 3 / 2
        val jank = totalNs > deadlineNs * 2
        bFrames++
        bSum += totalNs / 1000
        bUi += uiUs(i)
        bGpu += maxOf(gpu[i], 0)
        bIssue += issue[i]
        bSync += sync[i]
        bDeadline += deadline[i]
        bMax = maxOf(bMax, total[i])
        bMask = bMask or m
        bSkip += skip
        if (late) bLate++
        if (slow) bSlow++
        if (jank) bJank++

        if (slow) {
            if (burstStart < 0) {
                burstStart = vMs
                burstJanks = 0
                burstSlows = 0
                burstWorst = 0
                burstGc = gcStat("art.gc.gc-count")
                burstBlockingGc = gcStat("art.gc.blocking-gc-count")
                handler.postDelayed(closeCheck, BURST_GAP_MS + 200L)
            }
            burstLast = vMs
            if (jank) burstJanks++ else burstSlows++
            burstWorst = maxOf(burstWorst, total[i])
        }
        maybeCloseBurst(vMs)
    }

    private fun uiUs(i: Int): Int = input[i] + anim[i] + layout[i] + draw[i]
    private fun rtUs(i: Int): Int = sync[i] + issue[i] + swap[i]

    private fun maybeCloseBurst(nowMs: Long) {
        if (burstStart < 0) return
        if (nowMs - burstLast < BURST_GAP_MS) {
            handler.removeCallbacks(closeCheck)
            handler.postDelayed(closeCheck, BURST_GAP_MS + 200L)
            return
        }
        handler.removeCallbacks(closeCheck)
        val start = burstStart
        val last = burstLast
        val janks = burstJanks
        val slows = burstSlows
        val worst = burstWorst
        burstStart = -1L
        // 只有一帧且不严重（不到 4 倍截止）只计入每秒汇总，不单独成段，避免刷屏
        val worstDeadline = lastDeadlineUs()
        if (janks + slows < 2 && worst < worstDeadline * 4) return
        val gc = gcStat("art.gc.gc-count") - burstGc
        val blocking = gcStat("art.gc.blocking-gc-count") - burstBlockingGc
        burstSeq++
        val kind = if (janks > 0) "掉帧事件" else "慢帧事件"
        val text = formatBurst(kind, burstSeq, start, last, janks, slows, worst, gc, blocking)
        bursts.add(text)
        DiagnosticsFileSink.write(text)
        MusicOneDiagnostics.event("帧", "$kind #$burstSeq：掉帧 $janks 帧、慢帧 $slows 帧，最长 ${ms(worst)}ms，持续 ${last - start}ms，GC +$gc（阻塞 +$blocking）")
    }

    /** 逐帧表头；行格式见 [appendRows]。 */
    const val ROW_HEADER = "标记 相对秒 | 距上帧 | 总耗时/截止 | 延迟 输入 动画 布局 绘制 同步 | 提交 交换 GPU | 状态\n" +
        "（✗ 超截止 2 倍  △ 超 1.5 倍  ▲ 超截止（迟到，屏幕重复上一帧）  ⇢n 与上一帧之间漏了 n 次刷新）"

    /** 只能在记录线程调用。 */
    fun appendRows(sb: StringBuilder, fromMs: Long, toMs: Long): Int {
        var prev = -1L
        var rows = 0
        val start0 = (head - count + CAP) % CAP
        for (k in 0 until count) {
            val i = (start0 + k) % CAP
            val vMs = vsync[i] / 1_000_000L
            if (vMs < fromMs) { prev = vsync[i]; continue }
            if (vMs > toMs) break
            val gap = if (prev > 0) (vsync[i] - prev) / 100_000L / 10.0 else 0.0
            prev = vsync[i]
            val mark = when {
                total[i] > deadline[i] * 2 -> "✗"
                total[i] > deadline[i] * 3 / 2 -> "△"
                total[i] > deadline[i] -> "▲"
                else -> " "
            }
            sb.append(mark).append(if (skipped[i] > 0) "⇢${skipped[i]}" else "  ").append(' ')
                .append(MusicOneDiagnostics.rel(vMs)).append(" | ")
                .append(String.format(Locale.US, "%5.1f", gap)).append(" | ")
                .append(ms(total[i])).append('/').append(ms(deadline[i])).append(" | ")
                .append(ms(delay[i])).append(' ').append(ms(input[i])).append(' ').append(ms(anim[i])).append(' ')
                .append(ms(layout[i])).append(' ').append(ms(draw[i])).append(' ').append(ms(sync[i])).append(" | ")
                .append(ms(issue[i])).append(' ').append(ms(swap[i])).append(' ')
                .append(if (gpu[i] < 0) "-" else ms(gpu[i])).append(" | ")
                .append(DiagFlag.describe(mask[i])).append('\n')
            rows++
        }
        return rows
    }

    /** 只能在记录线程调用。 */
    fun stats(fromMs: Long, toMs: Long): Stats {
        val s = Stats()
        val start0 = (head - count + CAP) % CAP
        for (k in 0 until count) {
            val i = (start0 + k) % CAP
            val vMs = vsync[i] / 1_000_000L
            if (vMs < fromMs) continue
            if (vMs > toMs) break
            s.frames++
            if (total[i] > deadline[i]) s.late++
            if (total[i] > deadline[i] * 3 / 2) s.slow++
            if (total[i] > deadline[i] * 2) s.jank++
            s.skips += skipped[i]
            if (total[i] > s.maxTotal) { s.maxTotal = total[i]; s.worstAt = vMs }
            s.maxUi = maxOf(s.maxUi, uiUs(i))
            s.maxDelay = maxOf(s.maxDelay, delay[i])
            s.maxRt = maxOf(s.maxRt, rtUs(i))
            s.maxGpu = maxOf(s.maxGpu, gpu[i])
        }
        return s
    }

    /** 最近若干秒的原始逐帧数据（dumpsys framesraw）。 */
    fun rawRows(secondsBack: Int): List<String> = onRecorderThread {
        val last = if (count == 0) 0L else vsync[(head - 1 + CAP) % CAP] / 1_000_000L
        val sb = StringBuilder(256 * 1024)
        sb.append(ROW_HEADER).append('\n')
        appendRows(sb, last - secondsBack * 1000L, last)
        sb.toString().split('\n')
    } ?: listOf("读取超时")

    private fun formatBurst(kind: String, seq: Int, start: Long, last: Long, janks: Int, slows: Int, worst: Int, gc: Long, blocking: Long): String {
        val from = start - BURST_BEFORE_MS
        val to = last + BURST_AFTER_MS
        val sb = StringBuilder(16 * 1024)
        sb.append("===== ").append(kind).append(" #").append(seq).append(" t=").append(MusicOneDiagnostics.rel(start))
            .append("～").append(MusicOneDiagnostics.rel(last)).append(" 掉帧 ").append(janks).append(" 帧、慢帧 ").append(slows)
            .append(" 帧，最长 ").append(ms(worst)).append("ms，屏幕 ").append(refreshRate.toInt()).append("Hz，GC +")
            .append(gc).append("（阻塞 +").append(blocking).append("）=====\n")
        sb.append(ROW_HEADER).append('\n')
        appendRows(sb, from, to)
        var union = 0
        val start0 = (head - count + CAP) % CAP
        for (k in 0 until count) {
            val i = (start0 + k) % CAP
            val vMs = vsync[i] / 1_000_000L
            if (vMs in from..to) union = union or mask[i]
        }
        DiagnosticsFrameWindows.appendContext(sb, from, to)
        sb.append("-- 涉及状态 ").append(DiagFlag.describe(union)).append('\n')
        return sb.toString()
    }

    private fun closeBucket(window: Window, nowMs: Long) {
        if (bucketStart != 0L && bFrames > 0) {
            val gcNow = gcStat("art.gc.gc-count")
            val blockingNow = gcStat("art.gc.blocking-gc-count")
            val gc = if (lastGc < 0) 0 else gcNow - lastGc
            val blocking = if (lastBlockingGc < 0) 0 else blockingNow - lastBlockingGc
            lastGc = gcNow
            lastBlockingGc = blockingNow
            val lyricCb = MusicOneDiagnostics.lyricFrameCallbacks.getAndSet(0)
            val rows = MusicOneDiagnostics.lyricRowCompositions.getAndSet(0)
            val misses = MusicOneDiagnostics.rasterMissCount.getAndSet(0)
            val missNs = MusicOneDiagnostics.rasterMissNanos.getAndSet(0L)
            val line = "${MusicOneDiagnostics.rel(bucketStart)} 帧 $bFrames 迟到 $bLate 慢 $bSlow 掉 $bJank 跳拍 $bSkip 最长 ${ms(bMax)}ms " +
                "均 ${ms((bSum / bFrames).toInt())}ms 主线程均 ${ms((bUi / bFrames).toInt())} GPU均 ${ms((bGpu / bFrames).toInt())} " +
                "提交均 ${ms((bIssue / bFrames).toInt())} 同步均 ${ms((bSync / bFrames).toInt())} 截止 ${ms((bDeadline / bFrames).toInt())} " +
                "${DiagnosticsGpuProbe.latestLine()} 回报丢失 $bLost 歌词回调 $lyricCb 歌词行重组 $rows " +
                "位图生成 $misses(${ms((missNs / 1000).toInt())}ms) GC +$gc 阻塞GC +$blocking ${refreshRate.toInt()}Hz [${DiagFlag.describe(bMask)}]"
            seconds.add(line)
            if (bJank > 0 || blocking > 0) DiagnosticsFileSink.write("每秒 $line")
        }
        bucketStart = nowMs
        bFrames = 0; bLate = 0; bSlow = 0; bJank = 0; bSkip = 0; bMax = 0; bSum = 0L; bMask = 0; bLost = 0
        bUi = 0L; bGpu = 0L; bIssue = 0L; bSync = 0L; bDeadline = 0L
        window.decorView.display?.refreshRate?.let {
            if (it > 1f && it != refreshRate) {
                if (refreshRate != 60f || it != 60f) MusicOneDiagnostics.event("帧", "屏幕刷新率 ${refreshRate.toInt()}Hz → ${it.toInt()}Hz")
                refreshRate = it
            }
        }
    }

    private fun lastDeadlineUs(): Int = deadline[(head - 1 + CAP) % CAP].coerceAtLeast(1)

    private fun us(ns: Long): Int = (ns / 1000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    fun ms(us: Int): String = String.format(Locale.US, "%.1f", us / 1000.0)
}

internal fun gcStat(name: String): Long = runCatching { Debug.getRuntimeStat(name)?.toLong() ?: 0L }.getOrDefault(0L)
