package com.musicone

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 播放诊断的落盘日志：只记少数关键节点（自然过渡交接、输出卡住恢复），不受部分机型过滤应用日志的影响。
 * 写在 Android/data/<包名>/files/diagnostics/playback.log，超过上限时把旧文件挪成 playback.old.log。
 * 写文件放到单独线程，调用方（含音频播放线程）不等磁盘。
 */
internal object PlaybackDiagnosticsFile {
    private const val MAX_BYTES = 256 * 1024L
    @Volatile private var file: File? = null
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "MusicOneDiagLog").apply { isDaemon = true } }

    fun init(context: Context) {
        if (file != null) return
        val dir = context.getExternalFilesDir("diagnostics") ?: File(context.filesDir, "diagnostics")
        file = File(dir, "playback.log")
    }

    /** 同时打到 logcat；未初始化（如单元测试）时只打 logcat。 */
    fun append(tag: String, message: String, priority: Int = Log.INFO) {
        Log.println(priority, tag, message)
        MusicOneDiagnostics.event(if (tag.contains("AutoMix")) "自然过渡" else "播放") { "[$tag] $message" }
        val target = file ?: return
        val at = System.currentTimeMillis()
        writer.execute {
            runCatching {
                target.parentFile?.mkdirs()
                if (target.length() > MAX_BYTES) {
                    val old = File(target.parentFile, "playback.old.log")
                    old.delete()
                    target.renameTo(old)
                }
                val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(at))
                target.appendText("$time [$tag] $message\n")
            }
        }
    }
}
