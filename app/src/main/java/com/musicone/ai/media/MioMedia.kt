package com.musicone

import android.content.Context
import android.graphics.*
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaMetadataRetriever.*
import android.net.Uri
import android.os.Build
import com.musicone.playerstyle.draft.PlayerWorkspace
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal fun String.isMioVideo() = startsWith("u-mp4-") || startsWith("u-webm-")
internal fun mioMediaId(raw: String) = raw.trim().removePrefix("uploads/").removePrefix("workspace:").substringBeforeLast('.').also {
    require(Regex("[a-zA-Z0-9-]{1,64}").matches(it)) { "请使用工作区素材编号" }
}

internal fun mioAttachmentText(text: String, ids: List<String>): String = buildList {
    if (text.isNotBlank()) add(text)
    for (id in ids) {
        val fields = id.split('-')
        if (fields.size == 6) add("[${if (id.isMioVideo()) "视频" else "图片"} uploads/$id.${fields[1]} ${fields[2]}×${fields[3]} ${fields[4]} 字节，未查看]")
        else add("[图片 uploads/$id.jpg，未查看]")
    }
}.joinToString("\n")

internal inline fun <T> File.withMioVideo(block: (MediaMetadataRetriever) -> T): T {
    val reader = MediaMetadataRetriever()
    return try { reader.setDataSource(absolutePath); block(reader) } finally { reader.release() }
}

internal fun MediaMetadataRetriever.mioFrame(timeMs: Long, side: Int): Bitmap {
    require(timeMs in 0..Long.MAX_VALUE / 1000L)
    val at = timeMs * 1000L
    val frame = if (Build.VERSION.SDK_INT >= 27)
        getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST, side, side)
    else getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST)
    return scaleToLongSide(requireNotNull(frame) { "该时刻没有可解码的视频帧" }, side)
}

internal fun MediaMetadataRetriever.mioInfo(): JSONObject {
    fun value(key: Int) = extractMetadata(key)
    val swap = value(METADATA_KEY_VIDEO_ROTATION) in listOf("90", "270")
    return JSONObject().put("width", value(if (swap) METADATA_KEY_VIDEO_HEIGHT else METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0)
        .put("height", value(if (swap) METADATA_KEY_VIDEO_WIDTH else METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0)
        .put("durationMs", value(METADATA_KEY_DURATION)?.toLongOrNull() ?: 0).put("mime", value(METADATA_KEY_MIMETYPE))
        .put("hasAudio", value(METADATA_KEY_HAS_AUDIO) == "yes").put("rotation", value(METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0)
}

internal fun Bitmap.mioEncode(format: String = "jpg", quality: Int = 90): ByteArray {
    val codec = when (format) {
        "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
        "png" -> Bitmap.CompressFormat.PNG
        "webp" -> if (Build.VERSION.SDK_INT >= 30 && quality == 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP
        else -> error("输出格式支持 jpg、png、webp")
    }
    val out = if (codec == Bitmap.CompressFormat.JPEG) flattenAlphaIfNeeded(this) else this
    return ByteArrayOutputStream().also { check(out.compress(codec, quality.coerceIn(1, 100), it)) }.toByteArray()
}

internal fun File.mioBounds() = BitmapFactory.Options().also {
    it.inJustDecodeBounds = true
    BitmapFactory.decodeFile(path, it)
}

internal fun File.mioOrientation() = runCatching {
    ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
}.getOrDefault(1)

internal fun File.mioBitmap(side: Int): Bitmap {
    val bounds = mioBounds()
    val options = BitmapFactory.Options().apply { inSampleSize = aiImageSampleSize(bounds.outWidth, bounds.outHeight, side) }
    val bitmap = requireNotNull(BitmapFactory.decodeFile(path, options)) { "无法解码图片" }
    return scaleToLongSide(applyExifOrientation(bitmap, mioOrientation()), side)
}

internal suspend fun importMioMedia(context: Context, workspace: PlayerWorkspace, uri: Uri): String {
    val resolver = context.contentResolver
    val temp = File.createTempFile("mio-", ".media", context.cacheDir)
    try {
        requireNotNull(resolver.openInputStream(uri)).use { stream ->
            temp.outputStream().use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    require(out.channel.position() + n <= PlayerWorkspace.LIMIT_BYTES) { "附件超过工作区容量" }
                    out.write(buffer, 0, n)
                }
            }
        }
        if (resolver.getType(uri)?.startsWith("video/") == true) {
            return workspace.saveMioVideo(temp)
        }
        val bounds = temp.mioBounds()
        val format = bounds.outMimeType?.substringAfter('/')?.replace("jpeg", "jpg") ?: error("无法识别图片")
        val swap = temp.mioOrientation() in 5..8
        return workspace.addMedia(temp, format, if (swap) bounds.outHeight else bounds.outWidth,
            if (swap) bounds.outWidth else bounds.outHeight, temp.mioBitmap(2048).mioEncode())
    } finally { temp.delete() }
}

internal fun PlayerWorkspace.saveMioVideo(file: File): String = file.withMioVideo { reader ->
    val info = reader.mioInfo()
    val format = when (info.optString("mime")) {
        "video/webm", "video/x-matroska" -> "webm"
        "video/mp4", "video/quicktime" -> "mp4"
        else -> error("视频请选择 MP4 或 WebM")
    }
    addMedia(file, format, info.getInt("width"), info.getInt("height"), reader.mioFrame(0, 960).mioEncode())
}

internal fun PlayerWorkspace.mioSave(context: Context, bitmap: Bitmap, args: JSONObject): String {
    val temp = File.createTempFile("mio-", ".image", context.cacheDir)
    val format = args.optString("format", "png").lowercase()
    try {
        temp.writeBytes(bitmap.mioEncode(format, args.optInt("quality", 95)))
        return addMedia(temp, format, bitmap.width, bitmap.height, bitmap.mioEncode())
    } finally { temp.delete() }
}
