package com.musicone

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/**
 * 内存采样：每 2 秒记 Java 堆、原生堆与 GC 增量（廉价），每 30 秒再读一次完整 PSS 分项与各缓存占用。
 * 完整 PSS 要遍历进程内存映射，期间打上“诊断采样”标记，掉帧时可据此排除采样本身的干扰。
 */
internal object DiagnosticsMemorySampler {
    private const val TICK_MS = 2_000L
    private const val FULL_EVERY = 15
    private const val JUMP_BYTES = 24L * 1024 * 1024

    private val thread by lazy { HandlerThread("MusicOneDiagMemory").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private val samples = DiagnosticsRing<String>(1800)
    private val fullSamples = DiagnosticsRing<String>(240)
    private var ticks = 0
    private var prevUsed = -1L
    private var prevGc = -1L
    private var prevGcTime = -1L
    private var prevBlocking = -1L
    private var prevBlockingTime = -1L
    private var peakUsed = 0L
    private var peakNative = 0L
    private var peakPss = 0L
    @Volatile private var latest = ""
    @Volatile private var latestFull = ""

    private val tick = object : Runnable {
        override fun run() {
            runCatching { sample() }
            handler.postDelayed(this, TICK_MS)
        }
    }

    fun start() { handler.post(tick) }

    fun clear() = handler.post { samples.clear(); fullSamples.clear(); peakUsed = 0L; peakNative = 0L; peakPss = 0L }

    fun recent(limit: Int): List<String> = samples.snapshot().takeLast(limit)
    fun recentFull(limit: Int): List<String> = fullSamples.snapshot().takeLast(limit)
    fun latestLine(): String = latest
    fun latestFullLine(): String = latestFull
    fun peakLine(): String = "峰值：Java ${MusicOneDiagnostics.mb(peakUsed)}，原生 ${MusicOneDiagnostics.mb(peakNative)}，" +
        "PSS ${if (peakPss > 0) MusicOneDiagnostics.mb(peakPss) else "未采"}"

    /** 任意线程可调的即时概况（不读 PSS）。 */
    fun quickLine(): String {
        val rt = Runtime.getRuntime()
        return "Java ${MusicOneDiagnostics.mb(rt.totalMemory() - rt.freeMemory())}/${MusicOneDiagnostics.mb(rt.maxMemory())}，" +
            "原生 ${MusicOneDiagnostics.mb(Debug.getNativeHeapAllocatedSize())}" +
            if (latestFull.isNotEmpty()) "；最近完整采样 $latestFull" else ""
    }

    private fun sample() {
        if (!MusicOneDiagnostics.recording) return
        val now = SystemClock.uptimeMillis()
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        val native = Debug.getNativeHeapAllocatedSize()
        val gc = gcStat("art.gc.gc-count")
        val gcTime = gcStat("art.gc.gc-time")
        val blocking = gcStat("art.gc.blocking-gc-count")
        val blockingTime = gcStat("art.gc.blocking-gc-time")
        peakUsed = maxOf(peakUsed, used)
        peakNative = maxOf(peakNative, native)
        val first = prevGc < 0
        val dGc = if (first) 0 else gc - prevGc
        val dGcTime = if (first) 0 else gcTime - prevGcTime
        val dBlocking = if (first) 0 else blocking - prevBlocking
        val dBlockingTime = if (first) 0 else blockingTime - prevBlockingTime
        prevGc = gc; prevGcTime = gcTime; prevBlocking = blocking; prevBlockingTime = blockingTime
        val line = "${MusicOneDiagnostics.rel(now)} Java ${MusicOneDiagnostics.mb(used)}/${MusicOneDiagnostics.mb(rt.maxMemory())} " +
            "原生 ${MusicOneDiagnostics.mb(native)} GC +$dGc(${dGcTime}ms) 阻塞GC +$dBlocking(${dBlockingTime}ms) " +
            "[${DiagFlag.describe(MusicOneDiagnostics.flagMask())}]"
        latest = line
        samples.add(line)
        DiagnosticsFileSink.write("内存 $line")
        if (prevUsed >= 0 && used - prevUsed > JUMP_BYTES) {
            MusicOneDiagnostics.event("内存", "Java 堆 2 秒内上涨 ${MusicOneDiagnostics.mb(used - prevUsed)}，现 ${MusicOneDiagnostics.mb(used)}")
        }
        if (dBlocking > 0) MusicOneDiagnostics.event("内存", "阻塞 GC +$dBlocking 次，耗时 ${dBlockingTime}ms（分配触发，会卡住发起分配的线程）")
        prevUsed = used
        if (ticks++ % FULL_EVERY == 0) fullSample(now)
    }

    private fun fullSample(now: Long) {
        val info = Debug.MemoryInfo()
        MusicOneDiagnostics.flag(DiagFlag.DIAG_SAMPLING, true)
        val started = SystemClock.uptimeMillis()
        try { Debug.getMemoryInfo(info) } finally { MusicOneDiagnostics.flag(DiagFlag.DIAG_SAMPLING, false) }
        val cost = SystemClock.uptimeMillis() - started
        fun stat(name: String): String = info.getMemoryStat(name)?.toLongOrNull()?.let { MusicOneDiagnostics.mb(it * 1024) } ?: "?"
        val pss = info.totalPss * 1024L
        peakPss = maxOf(peakPss, pss)
        val line = "${MusicOneDiagnostics.rel(now)} PSS ${MusicOneDiagnostics.mb(pss)}（Java ${stat("summary.java-heap")} " +
            "原生 ${stat("summary.native-heap")} 图形 ${stat("summary.graphics")} 代码 ${stat("summary.code")} " +
            "栈 ${stat("summary.stack")} 其他 ${stat("summary.private-other")} 系统 ${stat("summary.system")}，读取 ${cost}ms）" +
            "；${MusicOneDiagnostics.gaugeLine()}"
        latestFull = line
        fullSamples.add(line)
        DiagnosticsFileSink.write("完整内存 $line")
    }
}
