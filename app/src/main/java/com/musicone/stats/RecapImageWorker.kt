package com.musicone.stats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.musicone.ArtworkRepository
import com.musicone.ArtworkSizing
import com.musicone.MusicSource
import com.musicone.runCatchingCancellable
import com.musicone.source.sdk.SourceArtworkKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * 后台补回顾图片：先读本地已有缓存，缺了再下载；同时最多 3 个请求，失败退避重试。
 * 全程在后台协程里跑，不阻塞启动和回顾播放；拿到的图压到长边 1600 存进回顾图片库。
 */
internal object RecapImageWorker {
    const val TARGET_SIDE = 1600
    private const val CONCURRENCY = 3
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = Mutex()
    @Volatile private var again = false
    @Volatile private var foregroundRequested = false

    /** 回顾生成后或回到前台时调用；已在跑时只记一笔，跑完再来一轮。 */
    fun kick(context: Context, foreground: Boolean = false) {
        val app = context.applicationContext
        if (foreground) foregroundRequested = true
        again = true
        if (running.isLocked) return
        scope.launch {
            running.withLock {
                while (again) {
                    again = false
                    val retryForeground = foregroundRequested.also { foregroundRequested = false }
                    runCatchingCancellable { drain(app, retryForeground) }
                        .onFailure { Log.w("RecapImageWorker", "补图失败：${it.javaClass.simpleName}") }
                }
            }
            // 还有退避中的图：进程活着就等到点再跑一轮，最多等 1 小时。
            val next = RecapImageStore.get(app).nextRetry() ?: return@launch
            val wait = (next - System.currentTimeMillis()).coerceIn(1_000L, 3_600_000L)
            delay(wait)
            kick(app)
        }
    }

    private suspend fun drain(context: Context, foreground: Boolean) {
        val images = RecapImageStore.get(context)
        val permits = Semaphore(CONCURRENCY)
        var retryMissing = foreground
        while (true) {
            val due = images.due(System.currentTimeMillis(), retryMissing)
            retryMissing = false
            if (due.isEmpty()) return
            coroutineScope {
                due.forEach { row -> launch { permits.withPermit { fetch(context, images, row) } } }
            }
            // 每张图处理后要么可用、要么推迟到以后，下一轮不会再拿到同一批，循环必然结束。
            ListeningStore.get(context).bump()
        }
    }

    private suspend fun fetch(context: Context, images: RecapImageStore, row: RecapImageRow) {
        val now = System.currentTimeMillis()
        val bytes = candidates(context, row).firstNotNullOfOrNull { url -> ArtworkRepository.fetchBytes(url) }
        val stored = bytes?.let { store(images.directory, it) }
        if (stored != null) images.markReady(row.key, stored) else images.markFailed(row, now)
    }

    /** 候选地址依次尝试：音源按尺寸换算的高清图优先，失败退回记录里的原图。 */
    private suspend fun candidates(context: Context, row: RecapImageRow): List<String> {
        val ref = storedEntityRef(row.ref)
        if (row.source == MusicSource.LOCAL.id) return listOfNotNull(row.url.takeIf(String::isNotBlank))
        val sized = when (row.kind) {
            SourceArtworkKind.ARTIST -> ref?.let { ArtworkSizing.resolveEntity(context, row.source, row.kind, it, TARGET_SIDE) }
            SourceArtworkKind.ALBUM -> ArtworkSizing.resolve(context, row.source, row.kind, row.url.ifBlank { null }, ref, TARGET_SIDE)
                ?: ref?.let { ArtworkSizing.resolveEntity(context, row.source, row.kind, it, TARGET_SIDE) }
            else -> ArtworkSizing.resolve(context, row.source, row.kind, row.url.ifBlank { null }, null, TARGET_SIDE)
        }
        return listOfNotNull(sized, row.url.takeIf(String::isNotBlank)).distinct()
    }

    /** 压到长边 1600 的 JPEG，按内容哈希命名；同一张图只存一份。 */
    internal fun store(directory: File, bytes: ByteArray): String? {
        val encoded = compress(bytes) ?: return null
        val name = MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) } + ".jpg"
        val target = File(directory, name)
        if (!target.exists()) {
            val temp = File(directory, "$name.tmp")
            temp.writeBytes(encoded)
            if (!temp.renameTo(target)) { temp.delete(); if (!target.exists()) return null }
        }
        return name
    }

    private fun compress(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TARGET_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val largest = maxOf(decoded.width, decoded.height)
        val bitmap = if (largest <= TARGET_SIDE) decoded else Bitmap.createScaledBitmap(decoded,
            (decoded.width * TARGET_SIDE / largest).coerceAtLeast(1), (decoded.height * TARGET_SIDE / largest).coerceAtLeast(1), true)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
            out.toByteArray()
        }
    }
}
