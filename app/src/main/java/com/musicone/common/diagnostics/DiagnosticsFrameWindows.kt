package com.musicone

import androidx.annotation.RequiresApi
import java.util.Locale
import kotlin.math.abs

/**
 * 事件前后逐帧窗口：切句、开合歌词、换歌、过渡交接、播放页开合等事件发生时，取前 [BEFORE_MS] 到后 [AFTER_MS] 的帧，
 * 统计迟到／慢帧／跳拍、歌词滚动步长与位移是否连续、同期主线程消息与重组，每个事件一行摘要；
 * 有异常的窗口另存完整逐帧明细。统计在帧记录线程上做，不占主线程。
 */
@RequiresApi(24)
internal object DiagnosticsFrameWindows {
    private const val BEFORE_MS = 300L
    private const val AFTER_MS = 800L
    private const val JUMP_MIN_PX = 3f

    private class Totals { var windows = 0; var late = 0; var slow = 0; var skip = 0; var motion = 0; var anomalous = 0
        var lateFrames = 0; var skips = 0 }

    private val summaries = DiagnosticsRing<String>(1500)
    private val details = DiagnosticsRing<Pair<String, String>>(120)
    private val totals = LinkedHashMap<String, Totals>()
    private var seq = 0

    /** 事件文本映射为窗口类型；不需要窗口的事件返回 null。 */
    fun kindOf(category: String, message: String): String? = when (category) {
        "歌词" -> when {
            message.startsWith("切句") -> "切句"
            message.startsWith("打开歌词") -> "打开歌词"
            message.startsWith("收起歌词") -> "收起歌词"
            message.startsWith("跨句跟随") -> "跨句跟随"
            message.startsWith("双窗口交接") -> "双窗口交接"
            message.startsWith("进度跳转") -> "进度跳转"
            else -> null
        }
        "自然过渡" -> if ("交接点" in message) "过渡交接" else null
        "播放" -> when {
            message.startsWith("切歌") -> "切歌"
            message.startsWith("跳转") -> "播放跳转"
            else -> null
        }
        "播放页" -> message.takeIf { it == "打开播放页" || it == "收起播放页" }
        else -> null
    }

    fun mark(kind: String, uptime: Long) {
        DiagnosticsFrameRecorder.handler.postDelayed({ runCatching { capture(kind, uptime) } }, AFTER_MS + 400L)
    }

    fun clear() = DiagnosticsFrameRecorder.handler.post { summaries.clear(); details.clear(); totals.clear() }

    fun recent(limit: Int, kind: String?): List<String> =
        summaries.snapshot().filter { kind == null || " $kind " in it }.takeLast(limit)

    fun anomalies(limit: Int, kind: String?): List<String> =
        details.snapshot().filter { kind == null || it.first == kind }.takeLast(limit).map { it.second }

    fun totalsLines(): List<String> = DiagnosticsFrameRecorder.onRecorderThread {
        val out = ArrayList<String>()
        out += "类型 | 窗口数 | 有迟到 | 有慢帧 | 有跳拍 | 位移不连续 | 异常窗口 | 迟到帧合计 | 漏刷新合计"
        totals.forEach { (k, t) ->
            fun pct(v: Int) = if (t.windows == 0) "0" else "${v}（${v * 100 / t.windows}%）"
            out += "$k | ${t.windows} | ${pct(t.late)} | ${pct(t.slow)} | ${pct(t.skip)} | ${pct(t.motion)} | ${pct(t.anomalous)} | ${t.lateFrames} | ${t.skips}"
        }
        out
    } ?: listOf("读取超时")

    private class Motion(val frames: Int, val stepJumps: Int, val moveJumps: Int, val maxStepPx: Float, val maxElapsedMs: Float)

    private fun analyse(samples: List<DiagnosticsLyricMotion.Sample>, intervalUs: Int): Motion {
        if (samples.isEmpty()) return Motion(0, 0, 0, 0f, 0f)
        val dy = FloatArray(samples.size)
        for (k in samples.indices) {
            val s = samples[k]
            val scrolled = if (s.consumed.isNaN()) 0f else s.consumed
            val prev = samples.getOrNull(k - 1)
            val offsetDelta = if (prev != null && prev.line == s.line) s.rowOffset - prev.rowOffset else 0f
            dy[k] = -scrolled + offsetDelta
        }
        var stepJumps = 0
        var moveJumps = 0
        var maxElapsed = 0
        for (k in samples.indices) {
            val s = samples[k]
            val moving = abs(dy[k]) > 0.05f || s.running > 0
            if (moving && k > 0 && s.elapsedUs > intervalUs * 3 / 2) stepJumps++
            if (moving) maxElapsed = maxOf(maxElapsed, s.elapsedUs)
            if (k in 1 until samples.size - 1) {
                val around = maxOf(abs(dy[k - 1]), abs(dy[k + 1]))
                if (abs(dy[k]) > JUMP_MIN_PX && abs(dy[k]) > around * 2f) moveJumps++
            }
        }
        return Motion(samples.size, stepJumps, moveJumps, dy.maxOf { abs(it) }, maxElapsed / 1000f)
    }

    private fun capture(kind: String, t: Long) {
        if (!MusicOneDiagnostics.recording) return
        val from = t - BEFORE_MS
        val to = t + AFTER_MS
        val st = DiagnosticsFrameRecorder.stats(from, to)
        val intervalUs = (1_000_000f / DiagnosticsFrameRecorder.refreshRate().coerceAtLeast(1f)).toInt()
        val samples = DiagnosticsLyricMotion.between(from, to)
        val motion = analyse(samples, intervalUs)
        val comps = DiagnosticsLyricMotion.compositionsBetween(from, to).size
        val msgs = DiagnosticsMainThreadSampler.messagesBetween(from, to)
        val misses = MusicOneDiagnostics.rasterMissesBetween(from, to)
        seq++
        val anomalous = st.late > 0 || st.skips > 0 || motion.stepJumps > 0 || motion.moveJumps > 0
        val ms = DiagnosticsFrameRecorder::ms
        val line = String.format(Locale.US,
            "#%d t=%s %s | 帧 %d 迟到 %d 慢 %d 掉 %d 漏刷新 %d | 最长 %s（主线程 %s 开始前延迟 %s 渲染线程 %s GPU %s）| " +
                "歌词帧 %d 步长超 1.5 周期 %d 位移突变 %d 最大单帧位移 %.1fpx 最长步长 %.1fms | 歌词行重组 %d | 主线程≥4ms 消息 %d 条 最长 %s | 位图生成 %d%s",
            seq, MusicOneDiagnostics.rel(t), " $kind ", st.frames, st.late, st.slow, st.jank, st.skips,
            ms(st.maxTotal), ms(st.maxUi), ms(st.maxDelay), ms(st.maxRt), ms(maxOf(st.maxGpu, 0)),
            motion.frames, motion.stepJumps, motion.moveJumps, motion.maxStepPx, motion.maxElapsedMs, comps,
            msgs.size, ms(msgs.maxOfOrNull { it.durationUs } ?: 0), misses.size, if (anomalous) " ◆异常" else "")
        summaries.add(line)
        val total = totals.getOrPut(kind) { Totals() }
        total.windows++
        if (st.late > 0) total.late++
        if (st.slow > 0) total.slow++
        if (st.skips > 0) total.skip++
        if (motion.stepJumps > 0 || motion.moveJumps > 0) total.motion++
        if (anomalous) total.anomalous++
        total.lateFrames += st.late
        total.skips += st.skips
        if (!anomalous) return
        val sb = StringBuilder(24 * 1024)
        sb.append("===== 事件窗口 ").append(line).append(" =====\n")
        sb.append(DiagnosticsFrameRecorder.ROW_HEADER).append('\n')
        DiagnosticsFrameRecorder.appendRows(sb, from, to)
        appendMotion(sb, samples)
        appendContext(sb, from, to)
        val text = sb.toString()
        details.add(kind to text)
        DiagnosticsFileSink.write(text)
    }

    private fun appendMotion(sb: StringBuilder, samples: List<DiagnosticsLyricMotion.Sample>) {
        sb.append("-- 歌词滚动逐帧（帧时刻 | 步长ms | 请求px | 实际px | 当前句偏移px | 本帧位移px | 运动行数 | 当前句）--\n")
        if (samples.isEmpty()) { sb.append("（本窗口歌词帧循环未运行）\n"); return }
        var prev: DiagnosticsLyricMotion.Sample? = null
        samples.forEach { s ->
            val scrolled = if (s.consumed.isNaN()) 0f else s.consumed
            val offsetDelta = prev?.takeIf { it.line == s.line }?.let { s.rowOffset - it.rowOffset } ?: 0f
            sb.append(MusicOneDiagnostics.rel(s.frameNs / 1_000_000L)).append(" | ")
                .append(String.format(Locale.US, "%.1f | %s | %s | %.1f | %.2f | %d | %d",
                    s.elapsedUs / 1000f, px(s.requested), px(s.consumed), s.rowOffset, -scrolled + offsetDelta, s.running, s.line))
                .append('\n')
            prev = s
        }
    }

    private fun px(v: Float) = if (v.isNaN()) "-" else String.format(Locale.US, "%.2f", v)

    /** 窗口与掉帧事件共用的同期信息：事件、位图生成、歌词行重组、主线程消息与调用栈、内存。 */
    fun appendContext(sb: StringBuilder, from: Long, to: Long) {
        val events = MusicOneDiagnostics.eventsBetween(from - 2000L, to + 500L).filter { it.category != "帧" }
        sb.append("-- 同期事件（前 2 秒至后 0.5 秒）--\n")
        if (events.isEmpty()) sb.append("（无）\n") else events.forEach { sb.append(it.format()).append('\n') }
        val misses = MusicOneDiagnostics.rasterMissesBetween(from, to)
        sb.append("-- 同期歌词位图生成 ").append(misses.size).append(" 次")
        if (misses.isNotEmpty()) {
            sb.append("，合计 ").append(DiagnosticsFrameRecorder.ms((misses.sumOf { it.nanos } / 1000).toInt())).append("ms：")
            misses.takeLast(30).forEach {
                sb.append(' ').append(MusicOneDiagnostics.rel(it.uptime)).append('/').append(it.kind).append('/')
                    .append(DiagnosticsFrameRecorder.ms((it.nanos / 1000).toInt())).append("ms/").append(it.bytes / 1024).append("KB")
            }
        }
        val comps = DiagnosticsLyricMotion.compositionsBetween(from, to)
        sb.append("\n-- 同期歌词行重组 ").append(comps.size).append(" 次")
        if (comps.isNotEmpty()) {
            // 按 100ms 分桶，看重组是否集中在某几帧
            val buckets = comps.groupBy { (it - from) / 100 }.toSortedMap()
            sb.append("（每 100ms：")
            buckets.forEach { (b, list) -> sb.append(MusicOneDiagnostics.rel(from + b * 100)).append('×').append(list.size).append(' ') }
            sb.append('）')
        }
        val msgs = DiagnosticsMainThreadSampler.messagesBetween(from, to)
        sb.append("\n-- 同期主线程消息（≥4ms）").append(msgs.size).append(" 条 --\n")
        msgs.forEach {
            sb.append(MusicOneDiagnostics.rel(it.startUptime)).append(" | ").append(DiagnosticsFrameRecorder.ms(it.durationUs))
                .append("ms | ").append(DiagnosticsMainThreadSampler.messageTarget(it.target)).append('\n')
        }
        val longMessages = DiagnosticsMainThreadSampler.between(from, to)
        sb.append("-- 同期主线程长消息调用栈 ").append(longMessages.size).append(" 条（更晚落下的用 dumpsys stacks 查看）--\n")
        longMessages.forEach { sb.append(it.text) }
        sb.append("-- 内存 ").append(DiagnosticsMemorySampler.quickLine()).append('\n')
    }
}
