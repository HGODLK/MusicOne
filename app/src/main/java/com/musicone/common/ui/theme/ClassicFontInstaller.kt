package com.musicone

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 除字体本身外再多留一些，装完不会把手机塞满。 */
internal const val CLASSIC_FONT_SPARE_BYTES = 32L * 1024 * 1024

/**
 * 把经典字体逐个下载到 [dir]：先写临时文件，大小和 SHA-256 都对上才改名落位，所以目录里的正式文件总是完整可用的。
 * 中断后重来只下缺的；正式文件只会新增或删除，从不覆写，正在映射的字体不受影响。
 */
internal class ClassicFontInstaller(
    private val dir: File,
    private val files: List<ClassicFontFile> = ClassicFontPack.files,
    private val freeBytes: () -> Long = { dir.usableSpace },
    private val fetch: suspend (file: ClassicFontFile, target: File, onBytes: (Long) -> Unit) -> Unit,
) {
    fun complete() = files.all(::ready)

    private fun ready(file: ClassicFontFile) = File(dir, file.name).length() == file.size

    suspend fun install(onProgress: (done: Long, total: Long) -> Unit) = withContext(Dispatchers.IO) {
        check(dir.isDirectory || dir.mkdirs()) { "无法创建字体目录" }
        dir.listFiles { file -> file.name.endsWith(PART) }?.forEach { it.delete() }
        val total = files.sumOf { it.size }
        var done = files.filter(::ready).sumOf { it.size }
        val need = total - done + CLASSIC_FONT_SPARE_BYTES
        val free = freeBytes()
        check(free >= need) { "存储空间不足：需要 ${formatFontFileSize(need)}，当前剩余 ${formatFontFileSize(free.coerceAtLeast(1L))}" }
        onProgress(done, total)
        for (file in files) {
            if (ready(file)) continue
            val part = File(dir, "${file.name}.${UUID.randomUUID().toString().take(8)}$PART")
            try {
                fetch(file, part) { bytes -> onProgress(done + bytes.coerceIn(0L, file.size), total) }
                coroutineContext.ensureActive()
                check(part.length() == file.size) { "${file.name} 大小不符，文件可能不完整，请重试或更换线路" }
                check(sha256Of(part).equals(file.sha256, ignoreCase = true)) { "${file.name} 校验不通过，请更换线路后重试" }
                val target = File(dir, file.name)
                // 大小不对的文件不会被加载，先删掉再落位。
                if (target.exists()) target.delete()
                check(part.renameTo(target)) { "无法保存 ${file.name}" }
                done += file.size
                onProgress(done, total)
            } finally {
                part.delete()
            }
        }
    }

    private companion object { const val PART = ".part" }
}

/** 分块计算，不把文件读进内存。 */
internal suspend fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    FileInputStream(file).use { input ->
        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
