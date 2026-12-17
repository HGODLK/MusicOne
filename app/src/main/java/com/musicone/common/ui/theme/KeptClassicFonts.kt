package com.musicone

import java.io.File

/**
 * 内置宋体的版本解压出来、更新后保留下来继续用的字体。它们是裁剪过的子集，中日韩各地区分文件，
 * 和下载的完整包不是同一批，单独放在经典字体目录的 kept 子目录里，下载完整包后删除。
 */
internal class KeptClassicFonts(private val dir: File) {
    fun file(name: String): File? = File(dir, "$name.font").takeIf { it.length() > 0L }

    val present: Boolean get() = dir.listFiles()?.any { it.length() > 0L } == true
    val bytes: Long get() = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun delete() { if (dir.exists()) dir.deleteRecursively() }

    companion object {
        const val DIRECTORY = "kept"
        private val prefixes = listOf("source_han_serif_", "source_serif_4_", "noto_naskh_arabic_")

        /** 把 [unpacked] 里的宋体改名挪进 [target]；同一分区只改目录项，不复制内容。 */
        fun rescue(unpacked: File, target: File) {
            unpacked.listFiles { file -> file.name.endsWith(".font") && prefixes.any(file.name::startsWith) }?.forEach { file ->
                val to = File(target, file.name)
                if (file.length() > 0L && !to.exists() && (target.isDirectory || target.mkdirs())) file.renameTo(to)
            }
        }
    }
}
