package com.musicone.playerstyle

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 直接读取包内字节，不写临时文件，也不接受外部地址。 */
private class VideoBytes(private val data: ByteArray) : MediaDataSource() {
    override fun getSize() = data.size.toLong()
    override fun close() = Unit
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= data.size) return -1
        val count = minOf(size, data.size - position.toInt())
        data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}

/** 预热和展开共用同一次取帧，按包缓存，避免收起再展开时重复启动解码器。 */
internal class MscsVideoPosters {
    private val lock = Mutex()
    private val frames = object : android.util.LruCache<ByteArray, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: ByteArray, value: ImageBitmap) = value.width * value.height * 4
    }

    fun cached(bytes: ByteArray): ImageBitmap? = frames.get(bytes)
    fun clear() = frames.evictAll()

    suspend fun load(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            cached(bytes) ?: runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(VideoBytes(bytes))
                    val frame = if (Build.VERSION.SDK_INT >= 27)
                        retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1920, 1920)
                    else retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    frame?.apply { prepareToDraw() }?.asImageBitmap()
                } finally {
                    retriever.release()
                }
            }.getOrNull()?.also { frames.put(bytes, it) }
        }
    }
}
