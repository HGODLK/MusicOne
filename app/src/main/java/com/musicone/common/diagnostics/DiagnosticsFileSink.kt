package com.musicone

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 诊断落盘：Android 10 起写到公共目录 Download/MusicOne/诊断/（不需要存储权限，华为也能直接在文件管理里找到），
 * 更早的系统写到应用私有外部目录。每次进程一个会话文件，单个分片 4MB，只保留最近 12 个文件。
 * 写盘在单独线程，调用方不等磁盘。
 */
internal object DiagnosticsFileSink {
    private const val PART_BYTES = 4L * 1024 * 1024
    private const val KEEP_FILES = 12
    private const val RELATIVE_DIR = "MusicOne/诊断"

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "MusicOneDiagFile").apply { isDaemon = true } }
    private var context: Context? = null
    private var out: OutputStream? = null
    private var written = 0L
    private var part = 0
    private val session = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    @Volatile var location: String = "未打开"
        private set

    fun start(app: Context) = writer.execute {
        context = app
        prune(app)
        open(app)
    }

    fun write(text: String) {
        if (!MusicOneDiagnostics.enabled) return
        writer.execute {
            val stream = out ?: return@execute
            runCatching {
                val bytes = (if (text.endsWith('\n')) text else text + "\n").toByteArray(Charsets.UTF_8)
                stream.write(bytes)
                stream.flush()
                written += bytes.size
                if (written > PART_BYTES) context?.let { runCatching { stream.close() }; open(it) }
            }
        }
    }

    /** 抓取 Java 堆快照：会冻结整个进程数秒，只在 dumpsys 明确要求时执行。完成后复制到公共下载目录。 */
    fun dumpHeap(app: Context) = writer.execute {
        val dir = app.getExternalFilesDir("diagnostics") ?: File(app.filesDir, "diagnostics")
        dir.mkdirs()
        val name = "MusicOne堆快照-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.hprof"
        val file = File(dir, name)
        MusicOneDiagnostics.event("内存", "开始抓取堆快照（进程会冻结数秒）")
        val result = runCatching {
            Debug.dumpHprofData(file.absolutePath)
            val target = if (Build.VERSION.SDK_INT >= 29) copyToDownloads(app, file, name, "application/octet-stream") else null
            if (target != null) { file.delete(); "Download/$RELATIVE_DIR/$name" } else file.absolutePath
        }
        MusicOneDiagnostics.event("内存", result.fold({ "堆快照已保存：$it" }, { "堆快照失败：${it.javaClass.simpleName} ${it.message}" }))
    }

    private fun open(app: Context) {
        part++
        val name = "MusicOne诊断-$session-$part.txt"
        out = null
        written = 0L
        if (Build.VERSION.SDK_INT >= 29) {
            val opened = runCatching {
                val uri = insertDownload(app, name, "text/plain") ?: return@runCatching null
                app.contentResolver.openOutputStream(uri, "w")
            }.getOrNull()
            if (opened != null) {
                out = opened
                location = "Download/$RELATIVE_DIR/$name"
                return
            }
        }
        val dir = app.getExternalFilesDir("diagnostics") ?: File(app.filesDir, "diagnostics")
        runCatching {
            dir.mkdirs()
            val file = File(dir, name)
            out = file.outputStream()
            location = file.absolutePath
        }
    }

    private fun insertDownload(app: Context, name: String, mime: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$RELATIVE_DIR")
        }
        return app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }

    private fun copyToDownloads(app: Context, file: File, name: String, mime: String): Uri? {
        val uri = insertDownload(app, name, mime) ?: return null
        app.contentResolver.openOutputStream(uri, "w")?.use { sink -> FileInputStream(file).use { it.copyTo(sink) } }
        return uri
    }

    /** 只删本应用写的旧诊断文本，堆快照由用户自行清理。 */
    private fun prune(app: Context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = app.contentResolver
                val ids = ArrayList<Long>()
                resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                    arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$RELATIVE_DIR/", "MusicOne诊断-%"),
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                    while (c.moveToNext()) ids.add(c.getLong(0))
                }
                ids.drop(KEEP_FILES).forEach { id ->
                    resolver.delete(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString()), null, null)
                }
            }
            val dir = app.getExternalFilesDir("diagnostics") ?: return@runCatching
            dir.listFiles { f -> f.name.startsWith("MusicOne诊断-") }?.sortedByDescending { it.lastModified() }
                ?.drop(KEEP_FILES)?.forEach { it.delete() }
        }
    }
}
