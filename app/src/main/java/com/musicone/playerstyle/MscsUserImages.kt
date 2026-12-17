package com.musicone.playerstyle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.musicone.SourceBackdropStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 把用户选的图片存进应用，返回设置里保存的写法。小图原样保存（动图、透明图不受影响），
 * 大照片按屏幕够用的尺寸重新压缩，顺便按拍摄方向摆正。
 */
internal suspend fun saveMscsUserImage(context: Context, styleKey: String, source: Uri): String? = withContext(Dispatchers.IO) {
    val raw = runCatching { context.contentResolver.openInputStream(source)?.use { it.readNBytesUpTo(MSCS_MAX_IMAGE_BYTES + 1) } }.getOrNull()
        ?: return@withContext null
    val keepsOriginal = raw.size <= MSCS_MAX_IMAGE_BYTES && (mscsAnimatedImage(raw) || isPngOrWebp(raw)) && measures(raw)
    val bytes = if (keepsOriginal) raw else {
        val bitmap = SourceBackdropStore.loadPreview(context, source) ?: return@withContext null
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }
    if (bytes.isEmpty() || bytes.size > MSCS_MAX_IMAGE_BYTES) return@withContext null
    val directory = mscsUserImageDirectory(context, styleKey)
    val name = mscsDigest(bytes)
    runCatching {
        check(directory.isDirectory || directory.mkdirs())
        val partial = File.createTempFile("image", ".part", directory)
        try { partial.writeBytes(bytes); check(partial.renameTo(File(directory, name)) || File(directory, name).isFile) }
        finally { partial.delete() }
        MSCS_USER_IMAGE + name
    }.getOrNull()
}

/** 换图或恢复默认后删掉不再使用的文件。 */
internal fun pruneMscsUserImages(context: Context, styleKey: String, values: Collection<Any>) {
    val used = values.filterIsInstance<String>().filter { it.startsWith(MSCS_USER_IMAGE) }.map { it.removePrefix(MSCS_USER_IMAGE) }.toSet()
    mscsUserImageDirectory(context, styleKey).listFiles()?.filter { it.name !in used && !it.name.endsWith(".part") }?.forEach { it.delete() }
}

/** 播放器被删除时，连同它的图片、设置与记住的开关一起清掉。 */
internal fun clearMscsUserData(context: Context, styleKey: String) {
    mscsUserImageDirectory(context, styleKey).deleteRecursively()
    mscsPreferences(context).edit().remove(mscsStorageKey(styleKey)).remove("states:$styleKey").apply()
}

internal fun mscsUserImagePreview(context: Context, styleKey: String, value: String): Bitmap? {
    val file = File(mscsUserImageDirectory(context, styleKey), value.removePrefix(MSCS_USER_IMAGE))
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
        inSampleSize = mscsImageSample(options.outWidth, options.outHeight, 160, 160) })
}

private fun measures(bytes: ByteArray): Boolean = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    .also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }.let { it.outWidth in 1..4096 && it.outHeight in 1..4096 }

private fun isPngOrWebp(bytes: ByteArray): Boolean = bytes.size > 12 && (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() ||
    bytes[0] == 'R'.code.toByte() && bytes[8] == 'W'.code.toByte())

private fun java.io.InputStream.readNBytesUpTo(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (output.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (read < 0) break
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}
