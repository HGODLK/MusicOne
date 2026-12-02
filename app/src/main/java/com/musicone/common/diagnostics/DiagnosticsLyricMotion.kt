package com.musicone

import android.os.SystemClock

/**
 * 歌词滚动逐帧记录：歌词统一帧循环每推进一帧记一条（帧时间、步长、本帧请求与实际滚动像素、当前句图层偏移），
 * 歌词行每次重组记一个时间点。用于判断“抖一下”是掉帧还是动画本身位移不连续。
 * 写入都在主线程，读取在诊断线程；全部预分配数组，不逐帧分配对象。
 */
internal object DiagnosticsLyricMotion {
    private const val CAP = 16384

    class Sample(val frameNs: Long, val elapsedUs: Int, val requested: Float, val consumed: Float,
        val running: Int, val rowOffset: Float, val line: Int)

    private val frameNs = LongArray(CAP)
    private val elapsedUs = IntArray(CAP)
    private val requested = FloatArray(CAP)
    private val consumed = FloatArray(CAP)
    private val running = IntArray(CAP)
    private val rowOffset = FloatArray(CAP)
    private val line = IntArray(CAP)
    private var head = 0
    private var count = 0

    private val compositions = LongArray(CAP)
    private var compHead = 0
    private var compCount = 0

    /** 歌词帧循环每帧调用；requested/consumed 为 NaN 表示本帧没有滚动请求，只推进行内动画。 */
    @Synchronized
    fun frame(frameTimeNs: Long, elapsedNs: Long, requestedPx: Float, consumedPx: Float, runningRows: Int,
              currentRowOffset: Float, currentLine: Int) {
        if (!MusicOneDiagnostics.recording) return
        val i = head
        frameNs[i] = frameTimeNs
        elapsedUs[i] = (elapsedNs / 1000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        requested[i] = requestedPx
        consumed[i] = consumedPx
        running[i] = runningRows
        rowOffset[i] = currentRowOffset
        line[i] = currentLine
        head = (head + 1) % CAP
        if (count < CAP) count++
    }

    /** 歌词行重组（SideEffect，主线程）。 */
    @Synchronized
    fun composed() {
        if (!MusicOneDiagnostics.recording) return
        compositions[compHead] = SystemClock.uptimeMillis()
        compHead = (compHead + 1) % CAP
        if (compCount < CAP) compCount++
    }

    @Synchronized
    fun between(fromMs: Long, toMs: Long): List<Sample> {
        val out = ArrayList<Sample>()
        val start = (head - count + CAP) % CAP
        for (k in 0 until count) {
            val i = (start + k) % CAP
            val ms = frameNs[i] / 1_000_000L
            if (ms < fromMs) continue
            if (ms > toMs) break
            out += Sample(frameNs[i], elapsedUs[i], requested[i], consumed[i], running[i], rowOffset[i], line[i])
        }
        return out
    }

    @Synchronized
    fun compositionsBetween(fromMs: Long, toMs: Long): LongArray {
        var n = 0
        val start = (compHead - compCount + CAP) % CAP
        val tmp = LongArray(compCount)
        for (k in 0 until compCount) {
            val t = compositions[(start + k) % CAP]
            if (t in fromMs..toMs) tmp[n++] = t
        }
        return tmp.copyOf(n)
    }

    /** 最近若干秒的歌词滚动逐帧原始数据（dumpsys motion）。 */
    fun recentText(seconds: Int): List<String> {
        val to = SystemClock.uptimeMillis()
        val list = between(to - seconds * 1000L, to)
        val out = ArrayList<String>(list.size + 1)
        out += "帧时刻 | 步长ms | 请求px | 实际px | 当前句偏移px | 运动行数 | 当前句"
        list.forEach {
            out += "${MusicOneDiagnostics.rel(it.frameNs / 1_000_000L)} | ${"%.1f".format(it.elapsedUs / 1000f)} | " +
                "${if (it.requested.isNaN()) "-" else "%.2f".format(it.requested)} | ${if (it.consumed.isNaN()) "-" else "%.2f".format(it.consumed)} | " +
                "${"%.1f".format(it.rowOffset)} | ${it.running} | ${it.line}"
        }
        return out
    }

    @Synchronized
    fun clear() { head = 0; count = 0; compHead = 0; compCount = 0 }
}
