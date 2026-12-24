package com.musicone

import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 预览读完清单即停止，合并时再顺序解码，不在缓存目录展开整包。 */
internal suspend fun readArchiveEntries(input: InputStream, visit: suspend (String, InputStream) -> Boolean) {
    ZipInputStream(input.buffered()).use { zip ->
        val names = hashSetOf<String>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val entry = zip.nextEntry ?: break
            val name = entry.name
            require(names.add(name)) { "归档中存在重复条目" }
            if (entry.isDirectory) continue
            require(name.split('/').none { it.isEmpty() || it == "." || it == ".." } && '\\' !in name) { "归档路径无效" }
            if (!visit(name, zip)) break
            zip.closeEntry()
        }
    }
}
