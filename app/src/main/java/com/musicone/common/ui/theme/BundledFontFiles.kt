package com.musicone

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.util.Log
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 内置字体改从私有目录里的解压文件加载。
 *
 * APK 里的字体是压缩存放的（不压缩会让 APK 超过网盘 100MB 限制），系统按资源加载时无法内存映射，
 * 会把整份字体读进 Java 堆里的直接缓冲并一直持有：更纱黑体每个字重约 12MB，光字体就能占 50MB 以上，
 * 192MB 堆的设备（WSA、老设备）会因此 OOM 闪退。从文件加载走内存映射，由系统按文件缓存管理，不占 Java 堆。
 *
 * 文件还没解压时本次照旧按资源加载，同时在后台按需解压用到的那个字体，下次启动起改用文件；
 * 解压失败、空间不足都退回资源加载。目录按 APK 文件的修改时间与大小区分，覆盖安装后重新解压并清掉旧目录。
 */
internal object BundledFontFiles {
    private const val TAG = "MusicOneFonts"
    const val DIRECTORY = "bundled_fonts"
    /** 剩余空间低于这个值就不解压，继续按资源加载。 */
    private const val MIN_FREE_BYTES = 256L * 1024 * 1024

    @Volatile private var dir: File? = null
    @Volatile private var resources: Resources? = null
    // ConcurrentHashMap.newKeySet 需要 API 24，minSdk 23 上会直接闪退，改用等价写法。
    private val scheduled: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "MusicOneFontUnpack").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    fun initialize(context: Context) {
        if (dir != null) return
        synchronized(this) {
            if (dir != null) return
            val app = context.applicationContext
            val apk = File(app.applicationInfo.sourceDir)
            val root = File(app.noBackupFilesDir, DIRECTORY)
            val current = File(root, "${apk.lastModified()}-${apk.length()}")
            resources = app.resources
            dir = current
            val outdated = root.listFiles()?.filter { it != current }.orEmpty()
            // 宋体先挪走再安排清理，清理线程碰不到它们。
            outdated.forEach { KeptClassicFonts.rescue(it, ClassicFontStore.keptDirectory(app)) }
            worker.execute {
                current.mkdirs()
                outdated.forEach { it.deleteRecursively() }
            }
        }
    }

    /** Compose 用的内置字体：已解压就从文件加载，否则本次按资源加载并安排后台解压。 */
    fun font(resId: Int, weight: FontWeight = FontWeight.Normal): Font =
        file(resId)?.let { Font(it, weight) } ?: Font(resId, weight)

    /** 平台 Typeface 版本，供桌面歌词等不走 Compose 的地方使用。 */
    @androidx.annotation.RequiresApi(26)
    fun typeface(context: Context, resId: Int): Typeface {
        initialize(context)
        return file(resId)?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
            ?: context.resources.getFont(resId)
    }

    /** 已解压好的字体文件；没有就安排后台解压并返回 null。 */
    fun file(resId: Int): File? {
        val base = dir ?: return null
        val res = resources ?: return null
        val name = runCatching { res.getResourceEntryName(resId) }.getOrNull() ?: return null
        val target = File(base, "$name.font")
        if (target.isFile && target.length() > 0L) return target
        if (scheduled.add(resId)) worker.execute { unpack(res, resId, target) }
        return null
    }

    private fun unpack(res: Resources, resId: Int, target: File) {
        if (target.isFile && target.length() > 0L) return
        val parent = target.parentFile ?: return
        val temp = File(parent, target.name + ".part")
        runCatching {
            parent.mkdirs()
            if (parent.usableSpace < MIN_FREE_BYTES) return
            res.openRawResource(resId).use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output, 64 * 1024) }
            }
            if (!temp.renameTo(target)) error("重命名失败")
        }.onFailure {
            temp.delete()
            Log.w(TAG, "内置字体解压失败，继续按资源加载：${target.name}", it)
        }
    }
}
