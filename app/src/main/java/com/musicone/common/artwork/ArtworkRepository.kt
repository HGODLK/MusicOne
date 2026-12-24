package com.musicone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

internal object ArtworkRepository {
    internal const val MAX_ARTWORK_SIDE = 768
    private const val LOG_TAG = "MusicOneArtwork"
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val locks = ConcurrentHashMap<String, Mutex>()
    fun clearMemory() { synchronized(cache) { cache.evictAll() }; ArtistAvatarCache.clear() }
    /** 诊断用：内存缓存当前占用字节数。 */
    fun memoryCacheBytes(): Long = synchronized(cache) { cache.size().toLong() * 1024L }

    fun peek(imageUrl: String?, maxSide: Int = MAX_ARTWORK_SIDE): Bitmap? {
        val source = imageUrl.normalizedArtworkUrl() ?: return null
        val key = memoryKey(source, maxSide)
        return synchronized(cache) { cache.get(key) }
    }

    /** 首次进歌单只读本地已有的封面缓存，不发网络请求，也不强制刷新。 */
    suspend fun cached(imageUrl: String?, context: android.content.Context, maxSide: Int = MAX_ARTWORK_SIDE): Bitmap? {
        val source = imageUrl.normalizedArtworkUrl() ?: return null
        peek(source, maxSide)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bytes = MusicDiskCache.get(context).read("artwork:$source")
            val bitmap = bytes?.let { decodeArtwork(it, maxSide) }
            if (bitmap != null) {
                bitmap.prepareToDraw()
                return@withContext synchronized(cache) {
                    val key = memoryKey(source, maxSide)
                    cache.get(key) ?: bitmap.also { cache.put(key, it) }
                }
            }
            bitmap
        }
    }

    suspend fun load(
        imageUrl: String?,
        forceRefresh: Boolean = false,
        maxSide: Int = MAX_ARTWORK_SIDE,
    ): Bitmap? {
        val source = imageUrl.normalizedArtworkUrl() ?: return null
        val key = memoryKey(source, maxSide)
        if (!forceRefresh) synchronized(cache) { cache.get(key) }?.let { return it }
        val lock = locks.getOrPut(key) { Mutex() }
        return lock.withLock {
            if (!forceRefresh) synchronized(cache) { cache.get(key) }?.let { return@withLock it }
            val bitmap = withContext(Dispatchers.IO) {
                if (source.startsWith("file:")) {
                    loadLocalFile(source, maxSide)
                } else {
                    val stored = if (forceRefresh) null else MusicDiskCache.available()?.read("artwork:$source")
                    stored?.let { decodeArtwork(it, maxSide) }
                        ?: download(source, maxSide, artworkPlainHttpFallback(imageUrl, source))
                }
            }
            if (bitmap != null) synchronized(cache) { cache.put(key, bitmap) }
            locks.remove(key, lock)
            bitmap
        }
    }

    /**
     * 取图片原始字节，不解码、不进内存缓存：给需要自己压缩和长期保存的调用方（如回顾图片库）。
     * 先读本地文件或磁盘缓存，没有再按与封面相同的请求头下载，下载成功顺手写入磁盘缓存。
     */
    suspend fun fetchBytes(imageUrl: String?): ByteArray? {
        val source = imageUrl.normalizedArtworkUrl() ?: return null
        return withContext(Dispatchers.IO) {
            if (source.startsWith("file:")) return@withContext runCatchingCancellable { File(URI.create(source)).readBytes() }.getOrNull()
            MusicDiskCache.available()?.read("artwork:$source")?.let { return@withContext it }
            (artworkDownloadCandidates(source) + listOfNotNull(artworkPlainHttpFallback(imageUrl, source))).distinct().forEach { candidate ->
                val bytes = runCatchingCancellable { downloadBytes(candidate) }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    MusicDiskCache.available()?.write("artwork:$source", bytes)
                    return@withContext bytes
                }
            }
            null
        }
    }

    private fun loadLocalFile(imageUrl: String, maxSide: Int): Bitmap? = runCatchingCancellable {
        val uri = URI.create(imageUrl)
        decodeArtwork(File(uri).readBytes(), maxSide)
    }.onFailure { error ->
        Log.w(LOG_TAG, "本地背景加载失败", error)
    }.getOrNull()

    private fun download(imageUrl: String, maxSide: Int, plainHttpFallback: String? = null): Bitmap? {
        var lastFailure: Throwable? = null
        (artworkDownloadCandidates(imageUrl) + listOfNotNull(plainHttpFallback)).distinct().forEach { candidate ->
            val bitmap = runCatchingCancellable { downloadCandidate(candidate, maxSide, imageUrl) }
                .onFailure { lastFailure = it }
                .getOrNull()
            if (bitmap != null) return bitmap
            if (lastFailure == null) lastFailure = IOException("图片内容无法解码")
        }
        val uri = runCatching { URI.create(imageUrl) }.getOrNull()
        Log.w(LOG_TAG, "封面加载失败：${uri?.host.orEmpty()}${uri?.path.orEmpty()}", lastFailure)
        return null
    }

    /** 备用地址下载的图片也按原始键写入磁盘缓存，下次直接命中。 */
    private fun downloadCandidate(imageUrl: String, maxSide: Int, cacheUrl: String): Bitmap? {
        val bytes = downloadBytes(imageUrl)
        return decodeArtwork(bytes, maxSide)?.also { MusicDiskCache.available()?.write("artwork:$cacheUrl", bytes) }
    }

    private fun downloadBytes(imageUrl: String): ByteArray {
        val uri = URI.create(imageUrl)
        return uri.toURL().openConnection().apply {
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MusicOne/0.1")
            if (uri.host?.endsWith("music.126.net") == true || uri.host?.endsWith("music.163.com") == true) {
                setRequestProperty("Referer", "https://music.163.com/")
            }
            if (uri.host?.endsWith("gtimg.cn") == true ||
                uri.host?.endsWith("y.qq.com") == true && uri.path.startsWith("/music/photo_new/")) {
                setRequestProperty("Referer", "https://y.qq.com/")
            }
            // 自建服务器音源（如反向代理后的 Subsonic）可能要求封面请求也带鉴权头。
            com.musicone.sourceintegration.sourceRequestHeaders(imageUrl).forEach { (name, value) -> setRequestProperty(name, value) }
        }.getInputStream().use { it.readBytes() }
    }

    private fun decodeArtwork(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide * 2) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val largestSide = maxOf(decoded.width, decoded.height)
        if (largestSide <= maxSide) return decoded
        val ratio = maxSide.toFloat() / largestSide
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * ratio).toInt().coerceAtLeast(1),
            (decoded.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun memoryKey(source: String, maxSide: Int): String = "$maxSide|$source"
}

@Composable
internal fun rememberArtworkBitmap(
    imageUrl: String?,
    refreshKey: Any? = null,
    maxSide: Int = 768,
): State<Bitmap?> {
    val context = LocalContext.current.applicationContext
    val policy = LocalArtworkEntrancePolicy.current
    return produceState(
        initialValue = ArtworkRepository.peek(imageUrl, maxSide),
        key1 = imageUrl.normalizedArtworkUrl(),
        key2 = refreshKey to maxSide,
        key3 = policy.loadingAllowed to policy.cacheOnly,
    ) {
        // 内存里已经有的直接显示；需要读磁盘或下载的等入场动画放行后再拉。
        if (!policy.loadingAllowed) return@produceState
        if (policy.cacheOnly) {
            value = ArtworkRepository.cached(imageUrl, context, maxSide)
            return@produceState
        }
        // 先准备磁盘缓存，避免冷启动时背景图因初始化竞态重新走网络。
        withContext(Dispatchers.IO) { MusicDiskCache.get(context) }
        value = ArtworkRepository.load(imageUrl, forceRefresh = refreshKey != null, maxSide = maxSide)
    }
}

private fun String?.normalizedArtworkUrl(): String? = this
    ?.trim()
    ?.takeIf(String::isNotBlank)
    ?.let { url -> if (url.keepsPlainHttp()) url else url.replaceFirst(PLAIN_HTTP, "https://") }

private val PLAIN_HTTP = Regex("^http://", RegexOption.IGNORE_CASE)

/**
 * 公网图片统一升级为 https；局域网、本机和自带端口的地址（自建服务器常见）通常只有 http，保持原样。
 */
internal fun String.keepsPlainHttp(): Boolean {
    if (!PLAIN_HTTP.containsMatchIn(this)) return false
    val uri = runCatching { URI.create(this) }.getOrNull() ?: return false
    if (uri.port != -1) return true
    val host = uri.host?.trim('[', ']')?.lowercase() ?: return false
    return host == "localhost" || '.' !in host && ':' !in host ||
        host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa") || host.isPrivateAddress()
}

private fun String.isPrivateAddress(): Boolean {
    if (':' in this) return this == "::1" || startsWith("fc") || startsWith("fd") || startsWith("fe80")
    val parts = split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    val (a, b) = parts
    return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b in 16..31 ||
        a == 169 && b == 254 || a == 100 && b in 64..127
}

/** 由 http 升级来的公网地址在 https 失败时退回原地址，兼容只开 http 的公网服务器。 */
internal fun artworkPlainHttpFallback(original: String?, normalized: String): String? =
    original?.trim()?.takeIf { PLAIN_HTTP.containsMatchIn(it) && it != normalized }
