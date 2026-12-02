package com.musicone

import android.os.Looper
import android.os.SystemClock
import android.util.Printer

/**
 * 主线程卡顿采样：用主线程消息分发的打印回调记下每条消息的起止。
 * - 执行超过 [MIN_MESSAGE_US] 的消息都记进消息环（起点、耗时、消息目标），用于解释帧回报里“开始前延迟”被谁占用；
 * - 单条消息超过 [slowMs] 时，采样线程每 [SAMPLE_MS] 抓一次主线程调用栈，消息结束后汇总成一条“主线程长消息”。
 * 门槛可经 dumpsys `sampler <毫秒>|off|on` 调整；抓栈会让主线程停顿不到 1ms，门槛越低干扰越大。
 * 正式包类名经过混淆，读回后用同版本的 mapping 文件还原。
 */
internal object DiagnosticsMainThreadSampler {
    private const val SAMPLE_MS = 4L
    private const val IDLE_MS = 8L
    private const val TOP_FRAMES = 160
    private const val HOT_LIMIT = 24
    private const val STACK_LIMIT = 3
    private const val MIN_MESSAGE_US = 4_000L
    const val DEFAULT_SLOW_MS = 16L

    class LongMessage(val startUptime: Long, val endUptime: Long, val text: String)
    class Message(val startUptime: Long, val durationUs: Int, val target: String)

    /** 超过此时长的长消息另存一份，不被大量 16～30ms 的普通帧挤出缓冲。 */
    const val LONG_KEEP_MS = 40L

    private val records = DiagnosticsRing<LongMessage>(200)
    private val longRecords = DiagnosticsRing<LongMessage>(100)
    private val messages = DiagnosticsRing<Message>(8192)
    @Volatile private var messageStart = 0L
    @Volatile private var messageSeq = 0
    @Volatile private var installed = false
    @Volatile var slowMs = DEFAULT_SLOW_MS
    @Volatile var stacksEnabled = true
    private var startNanos = 0L
    private var startLine: String? = null

    private val printer = Printer { line ->
        // Looper 只在开始与结束各回调一次：">>>>> Dispatching ..." / "<<<<< Finished ..."
        if (line.startsWith(">")) {
            messageSeq++
            startNanos = System.nanoTime()
            startLine = line
            messageStart = SystemClock.uptimeMillis()
        } else {
            val start = messageStart
            messageStart = 0L
            val us = (System.nanoTime() - startNanos) / 1000L
            if (us >= MIN_MESSAGE_US && start != 0L && MusicOneDiagnostics.recording) {
                messages.add(Message(start, us.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), startLine ?: ""))
            }
        }
    }

    fun start() {
        if (installed) return
        installed = true
        Looper.getMainLooper().setMessageLogging(printer)
        Thread(::loop, "MusicOneDiagMainSampler").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
        MusicOneDiagnostics.event("帧", "主线程采样已开启：记录超过 ${MIN_MESSAGE_US / 1000}ms 的每条消息；" +
            "单条消息超过 ${slowMs}ms 时每 ${SAMPLE_MS}ms 抓一次调用栈")
    }

    fun between(fromUptime: Long, toUptime: Long): List<LongMessage> =
        (longRecords.snapshot() + records.snapshot()).distinct()
            .filter { it.endUptime >= fromUptime && it.startUptime <= toUptime }.sortedBy { it.startUptime }

    /** 最近 n 条超过 [LONG_KEEP_MS] 的长消息调用栈（单独缓冲）。 */
    fun recentLong(limit: Int): List<String> = longRecords.snapshot().takeLast(limit).map { it.text }

    fun messagesBetween(fromUptime: Long, toUptime: Long): List<Message> =
        messages.snapshot().filter { it.startUptime + it.durationUs / 1000 >= fromUptime && it.startUptime <= toUptime }

    fun recent(limit: Int): List<String> = records.snapshot().takeLast(limit).map { it.text }

    /** 最近若干秒超过 4ms 的主线程消息，以及按消息目标汇总的次数与总耗时。 */
    fun recentMessages(seconds: Int): List<String> {
        val from = SystemClock.uptimeMillis() - seconds * 1000L
        val list = messages.snapshot().filter { it.startUptime >= from }
        val out = ArrayList<String>(list.size + 40)
        val byTarget = HashMap<String, LongArray>()
        list.forEach {
            val key = messageTarget(it.target)
            val acc = byTarget.getOrPut(key) { LongArray(3) }
            acc[0]++; acc[1] += it.durationUs.toLong(); acc[2] = maxOf(acc[2], it.durationUs.toLong())
        }
        out += "-- 按消息目标汇总（次数 / 合计 ms / 最长 ms）--"
        byTarget.entries.sortedByDescending { it.value[1] }.take(30).forEach {
            out += "  ${it.value[0]} / ${"%.1f".format(it.value[1] / 1000.0)} / ${"%.1f".format(it.value[2] / 1000.0)}  ${it.key}"
        }
        out += "-- 逐条（相对秒 | 耗时 ms | 目标）--"
        list.forEach { out += "${MusicOneDiagnostics.rel(it.startUptime)} | ${"%.1f".format(it.durationUs / 1000.0)} | ${messageTarget(it.target)}" }
        return out
    }

    fun describeSettings(): String =
        "主线程采样：消息记录门槛 ${MIN_MESSAGE_US / 1000}ms；调用栈 ${if (stacksEnabled) "开启，门槛 ${slowMs}ms，间隔 ${SAMPLE_MS}ms" else "关闭"}"

    fun clear() { records.clear(); longRecords.clear(); messages.clear() }

    /** ">>>>> Dispatching to Handler (类) {哈希} 回调: what" 去掉前缀与对象哈希，便于汇总。 */
    fun messageTarget(line: String): String =
        line.removePrefix(">>>>> Dispatching to ").replace(Regex("\\{[0-9a-f]+\\}|@[0-9a-f]+"), "")

    private fun loop() {
        val main = Looper.getMainLooper().thread
        var samples = ArrayList<Array<StackTraceElement>>()
        var sampledSeq = -1
        var sampledStart = 0L
        var sampledTarget = ""
        while (true) {
            try {
                val start = messageStart
                val seq = messageSeq
                val now = SystemClock.uptimeMillis()
                // 上一条被采样的消息已结束（或已换成下一条）：汇总落盘
                if (sampledSeq >= 0 && (start == 0L || seq != sampledSeq)) {
                    if (MusicOneDiagnostics.recording) finish(sampledStart, now, sampledTarget, samples)
                    samples = ArrayList()
                    sampledSeq = -1
                }
                if (stacksEnabled && start != 0L && now - start >= slowMs && MusicOneDiagnostics.recording) {
                    if (sampledSeq != seq) { sampledSeq = seq; sampledStart = start; sampledTarget = startLine ?: "" }
                    val stack = main.stackTrace
                    // 抓栈期间消息可能刚结束，栈已是空闲等待，丢弃
                    if (messageSeq == seq && messageStart != 0L) samples.add(stack)
                    Thread.sleep(SAMPLE_MS)
                } else {
                    Thread.sleep(if (start != 0L) SAMPLE_MS else IDLE_MS)
                }
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) {
                samples = ArrayList()
                sampledSeq = -1
            }
        }
    }

    /** 主线程消息循环外壳，每个采样都有，不计入热点。 */
    private val shell = listOf("android.os.Looper.", "android.app.ActivityThread.main", "android.app.ActivityThread.loopProcess",
        "java.lang.reflect.Method.invoke", "com.android.internal.os.", "android.os.Handler.dispatchMessage",
        "android.os.Handler.handleCallback")

    private fun finish(start: Long, end: Long, target: String, samples: List<Array<StackTraceElement>>) {
        if (samples.isEmpty()) return
        // 每个调用帧在多少个采样里出现（同一采样内去重）
        val hot = HashMap<String, Int>()
        val stacks = HashMap<String, Int>()
        for (stack in samples) {
            val seen = HashSet<String>()
            val top = stack.take(TOP_FRAMES)
            for (frame in top) {
                val key = frame.toString()
                if (shell.any { key.startsWith(it) }) continue
                if (seen.add(key)) hot[key] = (hot[key] ?: 0) + 1
            }
            val signature = top.joinToString("\n") { "    at $it" }
            stacks[signature] = (stacks[signature] ?: 0) + 1
        }
        val sb = StringBuilder(16 * 1024)
        sb.append("== 主线程长消息 t=").append(MusicOneDiagnostics.rel(start)).append("～").append(MusicOneDiagnostics.rel(end))
            .append(" 约 ").append(end - start).append("ms，采样 ").append(samples.size).append(" 次，状态 [")
            .append(DiagFlag.describe(MusicOneDiagnostics.flagMask())).append("] ==\n")
        sb.append("消息：").append(messageTarget(target)).append('\n')
        sb.append("-- 出现次数最多的调用帧（次数/采样数，已去掉消息循环外壳）--\n")
        hot.entries.sortedByDescending { it.value }.take(HOT_LIMIT).forEach {
            sb.append("  ").append(it.value).append('/').append(samples.size).append("    at ").append(it.key).append('\n')
        }
        stacks.entries.sortedByDescending { it.value }.take(STACK_LIMIT).forEachIndexed { index, entry ->
            sb.append("-- 典型调用栈 ").append(index + 1).append("（").append(entry.value).append(" 次）--\n").append(entry.key).append('\n')
        }
        val text = sb.toString()
        val record = LongMessage(start, end, text)
        records.add(record)
        if (end - start >= LONG_KEEP_MS) longRecords.add(record)
        DiagnosticsFileSink.write(text)
    }
}
