package com.musicone

import android.os.Build
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import java.io.FileDescriptor
import java.io.IOException
import java.io.OutputStreamWriter
import java.io.PrintWriter

/**
 * dumpsys 输出：`adb shell dumpsys activity service <包名>/com.musicone.MusicPlaybackService [参数]`。
 * 系统在主线程调用，这里只拼接已整理好的文本，不做采样或磁盘读写。
 */
internal object DiagnosticsDump {
    /**
     * 系统在主线程回调 dump；这里复制一份管道写端交给后台线程输出，主线程立即返回。
     * 读取端要等所有写端关闭才结束，后台线程写完关闭即可，不会截断输出。
     */
    fun writeAsync(fd: FileDescriptor, args: Array<out String>) {
        val pipe = try { ParcelFileDescriptor.dup(fd) } catch (_: IOException) { return }
        val copy = args.copyOf()
        Thread({
            try {
                PrintWriter(OutputStreamWriter(ParcelFileDescriptor.AutoCloseOutputStream(pipe), Charsets.UTF_8)).use {
                    write(it, copy)
                }
            } catch (_: Throwable) {
                runCatching { pipe.close() }
            }
        }, "MusicOneDiagDump").apply { isDaemon = true }.start()
    }

    fun write(pw: PrintWriter, args: Array<out String>) {
        val cmd = args.firstOrNull()?.lowercase() ?: "summary"
        val n = args.getOrNull(1)?.toIntOrNull()
        // 第二、三个参数里非数字的那个当作窗口类型过滤（如 windows 50 切句）
        val kind = args.drop(1).firstOrNull { it.toIntOrNull() == null }
        MusicOneDiagnostics.event("系统", "dumpsys 读取：${args.joinToString(" ").ifEmpty { "summary" }}（后台线程输出，不占主线程）")
        when (cmd) {
            "summary" -> summary(pw)
            "jank" -> section(pw, "掉帧事件（最近 ${n ?: 5} 段）", bursts(n ?: 5))
            "frames" -> section(pw, "每秒帧汇总（最近 ${n ?: 120} 秒）", frames(n ?: 120))
            "mem" -> {
                pw.println(DiagnosticsMemorySampler.peakLine())
                section(pw, "完整内存采样（每 30 秒）", DiagnosticsMemorySampler.recentFull(n ?: 40))
                section(pw, "内存采样（每 2 秒，最近 ${n ?: 150} 条）", DiagnosticsMemorySampler.recent(n ?: 150))
            }
            "events" -> section(pw, "事件（最近 ${n ?: 300} 条）", MusicOneDiagnostics.recentEvents(n ?: 300).map { it.format() })
            "lyric" -> section(pw, "歌词事件", MusicOneDiagnostics.recentEvents(n ?: 300, "歌词").map { it.format() })
            "stacks" -> section(pw, "主线程长消息调用栈（最近 ${n ?: 20} 条，类名需用同版本 mapping 还原）",
                DiagnosticsMainThreadSampler.recent(n ?: 20))
            "longstacks" -> section(pw, "超过 ${DiagnosticsMainThreadSampler.LONG_KEEP_MS}ms 的主线程长消息调用栈（单独缓冲，最近 ${n ?: 30} 条）",
                DiagnosticsMainThreadSampler.recentLong(n ?: 30))
            "framesraw" -> section(pw, "原始逐帧（最近 ${n ?: 20} 秒）", if (newFrames()) DiagnosticsFrameRecorder.rawRows(n ?: 20) else emptyList())
            "windows" -> section(pw, "事件前后逐帧窗口摘要（最近 ${n ?: 100} 条${kind?.let { "，类型 $it" } ?: ""}，◆ 为异常）",
                if (newFrames()) DiagnosticsFrameWindows.recent(n ?: 100, kind) else emptyList())
            "anomalies" -> section(pw, "异常事件窗口逐帧明细（最近 ${n ?: 10} 个${kind?.let { "，类型 $it" } ?: ""}）",
                if (newFrames()) DiagnosticsFrameWindows.anomalies(n ?: 10, kind) else emptyList())
            "stepstats" -> section(pw, "各类事件窗口统计", if (newFrames()) DiagnosticsFrameWindows.totalsLines() else emptyList())
            "msgs" -> section(pw, "主线程 ≥4ms 消息（最近 ${n ?: 60} 秒）", DiagnosticsMainThreadSampler.recentMessages(n ?: 60))
            "motion" -> section(pw, "歌词滚动逐帧（最近 ${n ?: 20} 秒）", DiagnosticsLyricMotion.recentText(n ?: 20))
            "sampler" -> {
                when (val arg = args.getOrNull(1)?.lowercase()) {
                    "off" -> DiagnosticsMainThreadSampler.stacksEnabled = false
                    "on" -> DiagnosticsMainThreadSampler.stacksEnabled = true
                    null -> Unit
                    else -> arg.toLongOrNull()?.takeIf { it in 4..1000 }?.let {
                        DiagnosticsMainThreadSampler.slowMs = it
                        DiagnosticsMainThreadSampler.stacksEnabled = true
                    }
                }
                pw.println(DiagnosticsMainThreadSampler.describeSettings())
            }
            "automix" -> section(pw, "播放与自然过渡事件", (MusicOneDiagnostics.recentEvents(1000, "播放") +
                MusicOneDiagnostics.recentEvents(1000, "自然过渡")).sortedBy { it.uptime }.takeLast(n ?: 200).map { it.format() })
            "all" -> {
                summary(pw)
                section(pw, "掉帧事件", bursts(40))
                section(pw, "每秒帧汇总", frames(900))
                section(pw, "完整内存采样", DiagnosticsMemorySampler.recentFull(240))
                section(pw, "内存采样", DiagnosticsMemorySampler.recent(1800))
                section(pw, "全部事件", MusicOneDiagnostics.recentEvents(4000).map { it.format() })
                section(pw, "主线程长消息调用栈", DiagnosticsMainThreadSampler.recent(200))
                section(pw, "超过 40ms 的主线程长消息调用栈", DiagnosticsMainThreadSampler.recentLong(100))
                if (newFrames()) {
                    section(pw, "各类事件窗口统计", DiagnosticsFrameWindows.totalsLines())
                    section(pw, "事件前后逐帧窗口摘要", DiagnosticsFrameWindows.recent(1500, null))
                    section(pw, "异常事件窗口逐帧明细", DiagnosticsFrameWindows.anomalies(120, null))
                }
                section(pw, "主线程 ≥4ms 消息（最近 10 分钟）", DiagnosticsMainThreadSampler.recentMessages(600))
            }
            "clear" -> { MusicOneDiagnostics.clear(); pw.println("已清空内存中的诊断缓冲（文件不删）") }
            "off" -> { MusicOneDiagnostics.recording = false; pw.println("已暂停记录") }
            "on" -> { MusicOneDiagnostics.recording = true; pw.println("已恢复记录") }
            "hprof" -> {
                val app = MusicOneDiagnostics.appContext
                if (app == null) pw.println("诊断尚未初始化") else {
                    DiagnosticsFileSink.dumpHeap(app)
                    pw.println("已开始抓取堆快照，完成后用 events 查看保存位置")
                }
            }
            else -> help(pw)
        }
        pw.flush()
    }

    private fun summary(pw: PrintWriter) {
        val now = SystemClock.uptimeMillis()
        pw.println("== MusicOne 诊断 ${BuildConfig.VERSION_NAME} | ${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT} ==")
        pw.println("记录中=${MusicOneDiagnostics.recording}，已运行 ${MusicOneDiagnostics.rel(now)} 秒（起点 ${wallFormat(MusicOneDiagnostics.startedAtWall)}），当前状态 [${DiagFlag.describe(MusicOneDiagnostics.flagMask())}]")
        pw.println("落盘文件：${DiagnosticsFileSink.location}")
        pw.println("内存：${DiagnosticsMemorySampler.latestLine()}")
        pw.println("完整内存：${DiagnosticsMemorySampler.latestFullLine()}")
        pw.println(DiagnosticsMemorySampler.peakLine())
        pw.println(DiagnosticsMainThreadSampler.describeSettings())
        if (Build.VERSION.SDK_INT >= 24) {
            pw.println("掉帧事件累计 ${DiagnosticsFrameRecorder.burstCount()} 段，帧回报丢失累计 ${DiagnosticsFrameRecorder.totalLostReports()}")
            section(pw, "各类事件窗口统计", DiagnosticsFrameWindows.totalsLines())
        }
        section(pw, "最近 30 秒每秒帧汇总", frames(30))
        section(pw, "最近 40 条事件", MusicOneDiagnostics.recentEvents(40).map { it.format() })
        pw.println("（参数：jank [n] | frames [秒] | mem [n] | events [n] | lyric | automix | stacks [n] | longstacks [n] | windows [n] [类型] | anomalies [n] [类型] | stepstats | framesraw [秒] | msgs [秒] | motion [秒] | sampler [毫秒|off|on] | all | clear | on | off | hprof | help）")
    }

    private fun help(pw: PrintWriter) {
        pw.println("""
            summary        概况（默认）
            jank [n]       最近 n 段掉帧／慢帧事件的逐帧明细（默认 5）
            stacks [n]     最近 n 条主线程长消息（默认超过 16ms）的调用栈汇总
            longstacks [n] 超过 40ms 的长消息调用栈（单独缓冲，不被普通慢帧挤掉）
            windows [n] [类型]   事件前后逐帧窗口摘要（类型：切句 打开歌词 收起歌词 跨句跟随 双窗口交接 进度跳转 过渡交接 切歌 播放跳转 打开播放页 收起播放页）
            anomalies [n] [类型] 有迟到／跳拍／位移不连续的事件窗口逐帧明细（含歌词滚动逐帧、主线程消息、调用栈）
            stepstats      各类事件窗口统计（多少比例有迟到、跳拍、位移不连续）
            framesraw [秒] 最近若干秒原始逐帧（默认 20，缓冲约 3 分钟）
            msgs [秒]      主线程 ≥4ms 的每条消息及按目标汇总（默认 60）
            motion [秒]    歌词滚动逐帧原始数据（默认 20）
            sampler [毫秒|off|on]  查看或调整调用栈采样门槛（默认 16ms）
            frames [秒]    每秒帧汇总（默认 120）
            mem [n]        内存采样（2 秒一条）与完整 PSS 分项、各缓存占用
            events [n]     全部事件时间线（默认 300）
            lyric          只看歌词事件
            automix        只看播放与自然过渡事件
            all            全部输出
            clear          清空内存里的缓冲
            on / off       恢复 / 暂停记录
            hprof          抓 Java 堆快照到 Download/MusicOne/诊断/（进程冻结数秒）
        """.trimIndent())
    }

    private fun newFrames(): Boolean = Build.VERSION.SDK_INT >= 24

    private fun bursts(n: Int): List<String> =
        if (Build.VERSION.SDK_INT >= 24) DiagnosticsFrameRecorder.recentBursts(n) else listOf("Android 7 以下无帧记录")

    private fun frames(n: Int): List<String> =
        if (Build.VERSION.SDK_INT >= 24) DiagnosticsFrameRecorder.recentSeconds(n) else listOf("Android 7 以下无帧记录")

    private fun section(pw: PrintWriter, title: String, lines: List<String>) {
        pw.println("---- $title ----")
        if (lines.isEmpty()) pw.println("（无）") else lines.forEach(pw::println)
    }
}
