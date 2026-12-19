package com.musicone.playerstyle

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import com.musicone.customFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/** 用户在设置里选的图片，值以这个前缀加文件名保存。 */
internal const val MSCS_USER_IMAGE = "user:"
private const val DECODERS = 2
private const val MSCS_IMAGE_CACHE_BYTES = 96L * 1024 * 1024

internal fun mscsUserImageDirectory(context: Context, styleKey: String): File =
    File(context.filesDir, "mscs_images/${mscsDigest(styleKey.toByteArray())}")

internal fun mscsDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

/** 一个播放器自带的图片与字体，以及用户为它选的图片；图片按显示大小解码。 */
internal class MscsAssets(private val files: Map<String, ByteArray>, private val userImages: File?, private val fontCache: File?) {
    private class Decoded(val image: ImageBitmap, val bytes: Long)
    private val images = object : LinkedHashMap<Pair<String, Int>, Decoded>(16, .75f, true) {}
    private var imageBytes = 0L
    private val posterCache = lazy { MscsVideoPosters() }
    val posters by posterCache
    private val fonts = HashMap<String, FontFamily?>()
    private val decoding = Semaphore(DECODERS)
    /** 还有图片在解码，画面没有到齐。 */
    val isDecoding: Boolean get() = decoding.availablePermits < DECODERS

    fun bytes(ref: String): ByteArray? {
        if (!ref.startsWith(MSCS_USER_IMAGE)) return files[ref]
        val name = ref.removePrefix(MSCS_USER_IMAGE)
        if (!MSCS_SAFE_ID.matches(name)) return null
        return userImages?.let { File(it, name) }?.takeIf { it.isFile && it.length() <= MSCS_MAX_IMAGE_BYTES }
            ?.let { runCatching { it.readBytes() }.getOrNull() }
    }

    /** 系统只能从文件载入字体；在后台先落到缓存，绘制时不碰磁盘。 */
    fun prepareFonts() {
        val directory = fontCache ?: return
        files.filterKeys { it.endsWith(".ttf", true) || it.endsWith(".otf", true) }.forEach { (path, bytes) ->
            val file = File(directory, "${mscsDigest(bytes)}.${path.substringAfterLast('.').lowercase()}")
            runCatching {
                if (file.length() != bytes.size.toLong()) {
                    directory.mkdirs()
                    val partial = File.createTempFile("font", null, directory)
                    partial.writeBytes(bytes)
                    if (!partial.renameTo(file)) { file.delete(); check(partial.renameTo(file)) }
                }
                customFontFamily(file)
            }.getOrNull()?.let { synchronized(fonts) { fonts[path] = it } }
        }
    }

    fun font(path: String?): FontFamily? = path?.let { synchronized(fonts) { fonts[it] } }

    /** 已解码的里面取不小于需要尺寸的那张；没有时给最接近的，清晰版到了再换。 */
    private fun cached(ref: String, sample: Int): Pair<ImageBitmap, Boolean>? = synchronized(images) {
        val found = images.keys.filter { it.first == ref }.sortedBy { it.second }
        val exact = found.lastOrNull { it.second <= sample }
        (exact ?: found.firstOrNull())?.let { requireNotNull(images[it]).image to (exact != null) }
    }

    @Composable
    fun image(ref: String, width: Int, height: Int): ImageBitmap? {
        val size = imageSize(ref) ?: return null
        val sample = mscsImageSample(size.first, size.second, width, height)
        val ready = cached(ref, sample)
        val shown by produceState(ready?.first, ref, sample) {
            val current = cached(ref, sample)
            value = current?.first
            if (current?.second != true) withContext(Dispatchers.Default) { decoding.withPermit { decode(ref, sample) } }?.let { value = it }
        }
        return shown
    }

    private val sizes = HashMap<String, Pair<Int, Int>?>()

    /** 包内图片只读文件头；用户图片首次要读磁盘，放到后台。 */
    @Composable
    fun imageSize(ref: String): Pair<Int, Int>? {
        val known = synchronized(sizes) { sizes[ref] }
        if (known != null) return known
        if (!ref.startsWith(MSCS_USER_IMAGE)) return measure(ref)
        val size by produceState<Pair<Int, Int>?>(null, ref) { value = withContext(Dispatchers.IO) { measure(ref) } }
        return size
    }

    /** 动图交给系统按显示大小解码；静态图、旧系统或解码失败返回 null，由静态首帧顶上。 */
    suspend fun animated(ref: String, width: Int, height: Int): AnimatedImageDrawable? {
        if (Build.VERSION.SDK_INT < 28 || width <= 0 || height <= 0) return null
        return withContext(Dispatchers.Default) {
            val bytes = bytes(ref)?.takeIf(::mscsAnimatedImage) ?: return@withContext null
            runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    val sample = mscsImageSample(info.size.width, info.size.height, width, height)
                    if (sample > 1) decoder.setTargetSampleSize(sample)
                    // 动图逐帧在软件里解，硬件位图会让后续帧画不出来。
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                } as? AnimatedImageDrawable
            }.getOrNull()
        }
    }

    /** 页面出现之前先在后台解好，第一帧直接画；已经解过的不重复解。 */
    suspend fun warm(ref: String, width: Int, height: Int) {
        if (ref.isMscsVideo()) {
            files[ref]?.let { posters.load(it) }
            return
        }
        val size = withContext(Dispatchers.IO) { synchronized(sizes) { sizes[ref] } ?: measure(ref) } ?: return
        val sample = mscsImageSample(size.first, size.second, width, height)
        withContext(Dispatchers.Default) { decoding.withPermit { decode(ref, sample) } }
    }

    /** 内存紧张时放掉解好的图片，下次显示再解。 */
    fun trim() = synchronized(images) { images.clear(); imageBytes = 0L; if (posterCache.isInitialized()) posters.clear() }

    private fun measure(ref: String): Pair<Int, Int>? {
        val bytes = bytes(ref) ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val size = if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
        return size.also { synchronized(sizes) { sizes[ref] = it } }
    }

    private fun decode(ref: String, sample: Int): ImageBitmap? {
        cached(ref, sample)?.takeIf { it.second }?.let { return it.first }
        val bytes = bytes(ref) ?: return null
        val bitmap = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull() ?: return null
        // 提前送进显存，大图不用等第一次绘制时再上传。
        bitmap.prepareToDraw()
        val decoded = Decoded(bitmap.asImageBitmap(), bitmap.allocationByteCount.toLong())
        synchronized(images) {
            images.put(ref to sample, decoded)?.let { imageBytes -= it.bytes }
            imageBytes += decoded.bytes
            val entries = images.entries.iterator()
            while (imageBytes > MSCS_IMAGE_CACHE_BYTES && images.size > 1 && entries.hasNext()) {
                val oldest = entries.next()
                if (oldest.value === decoded) continue
                imageBytes -= oldest.value.bytes
                entries.remove()
            }
        }
        return decoded.image
    }
}

/** 按 2 的幂缩小，保证解出来仍不小于显示尺寸。 */
internal fun mscsImageSample(imageWidth: Int, imageHeight: Int, width: Int, height: Int): Int {
    if (width <= 0 || height <= 0) return 1
    var sample = 1
    while (imageWidth / (sample * 2) >= width && imageHeight / (sample * 2) >= height) sample *= 2
    return sample
}

/** GIF 或带动画标记的 WebP；静态图走普通解码。 */
internal fun mscsAnimatedImage(bytes: ByteArray): Boolean {
    fun tag(offset: Int, text: String) = bytes.size >= offset + text.length && text.indices.all { bytes[offset + it] == text[it].code.toByte() }
    return tag(0, "GIF8") || tag(0, "RIFF") && tag(8, "WEBP") && tag(12, "VP8X") && bytes.size > 20 && bytes[20].toInt() and 2 != 0
}
