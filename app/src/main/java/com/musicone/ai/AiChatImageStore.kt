package com.musicone

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.musicone.playerstyle.draft.PlayerWorkspace
import java.io.ByteArrayOutputStream
import java.io.File
import org.json.JSONObject

/** 用户单次最多选择的图片张数。 */
internal const val AI_MAX_PICK_IMAGES = 9
/** 用户上传图片缩放后的长边像素上限。 */
internal const val AI_UPLOAD_MAX_LONG_SIDE = 2048
private const val AI_UPLOAD_JPEG_QUALITY = 85

/**
 * 在后台线程把照片选择器返回的 Uri 缩放压缩成 JPEG 字节流。
 * 先读边界算采样率，再按 EXIF 方向纠偏，最后把长边收到 [AI_UPLOAD_MAX_LONG_SIDE] 以内。
 */
internal fun compressAiUploadImage(context: Context, uri: Uri): ByteArray {
    val resolver = context.applicationContext.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    // inJustDecodeBounds = true 时 decodeStream 按规范恒返回 null，只能校验流是否成功打开。
    val opened = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
        true
    } == true
    require(opened) { "无法读取所选图片" }
    val sourceWidth = bounds.outWidth
    val sourceHeight = bounds.outHeight
    require(sourceWidth > 0 && sourceHeight > 0) { "所选文件不是有效图片" }
    val orientation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL) ?: ExifInterface.ORIENTATION_NORMAL
    } else ExifInterface.ORIENTATION_NORMAL
    val sample = aiImageSampleSize(sourceWidth, sourceHeight, AI_UPLOAD_MAX_LONG_SIDE)
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: throw IllegalArgumentException("解码所选图片失败")
    val oriented = applyExifOrientation(decoded, orientation)
    val scaled = scaleToLongSide(oriented, AI_UPLOAD_MAX_LONG_SIDE)
    val flattened = flattenAlphaIfNeeded(scaled)
    return try {
        ByteArrayOutputStream().also { out ->
            check(flattened.compress(Bitmap.CompressFormat.JPEG, AI_UPLOAD_JPEG_QUALITY, out)) { "压缩图片失败" }
        }.toByteArray()
    } finally {
        if (flattened !== scaled) flattened.recycle()
        if (scaled !== oriented) scaled.recycle()
        if (oriented !== decoded) oriented.recycle()
        decoded.recycle()
    }
}

/** 计算 2 的幂次降采样率，尽量把解码后的图片控制在目标长边附近以节省内存。 */
internal fun aiImageSampleSize(width: Int, height: Int, maxLongSide: Int): Int {
    var sample = 1
    var longSide = maxOf(width, height)
    while (longSide / 2 >= maxLongSide) {
        sample *= 2
        longSide /= 2
    }
    return sample
}

private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun scaleToLongSide(bitmap: Bitmap, maxLongSide: Int): Bitmap {
    val longSide = maxOf(bitmap.width, bitmap.height)
    if (longSide <= maxLongSide) return bitmap
    val ratio = maxLongSide.toFloat() / longSide.toFloat()
    val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
    val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, width, height, true)
}

/** 带透明通道的图片转 JPEG 前铺一层白底，避免透明区域压成纯黑。 */
private fun flattenAlphaIfNeeded(bitmap: Bitmap): Bitmap {
    if (!bitmap.hasAlpha()) return bitmap
    val target = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    Canvas(target).apply {
        drawColor(Color.WHITE)
        drawBitmap(bitmap, 0f, 0f, null)
    }
    return target
}

/** 统一按图片编号读出 data URL，同时支持用户上传图片和播放器截图。 */
internal fun aiChatImageDataUrl(context: Context, id: String): String? = PlayerWorkspace.get(context).imageBytes(id)
    ?.let { "data:image/jpeg;base64," + Base64.encodeToString(it, Base64.NO_WRAP) }

/** 提取一组协议消息中引用的所有图片编号。 */
internal fun aiCollectImageRefs(messages: Iterable<JSONObject>): Set<String> {
    val ids = HashSet<String>()
    messages.forEach { message ->
        val refs = message.optJSONArray(AI_IMAGE_REFS) ?: return@forEach
        for (index in 0 until refs.length()) refs.optString(index).takeIf(String::isNotBlank)?.let(ids::add)
    }
    return ids
}

/** 从单个会话数据库读取当前上下文窗口与界面展示中引用的图片编号（用于保护仍在用的截图）。 */
internal fun aiReadContextImageRefs(dbFile: File): Set<String> {
    if (!dbFile.isFile) return emptySet()
    return runCatching {
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val metadata = db.rawQuery("SELECT data FROM metadata WHERE id=1", null).use { cursor ->
                if (cursor.moveToFirst()) JSONObject(cursor.getString(0)) else JSONObject()
            }
            val window = db.aiProtocolWindow(metadata)
            val ids = aiCollectImageRefs(window.rows.map { it.second }).toMutableSet()
            db.rawQuery("SELECT data FROM ui_messages", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = JSONObject(cursor.getString(0))
                    row.optJSONArray("images")?.let { list ->
                        for (i in 0 until list.length()) list.optString(i).takeIf(String::isNotBlank)?.let(ids::add)
                    }
                    row.optJSONObject("draftCard")?.optJSONArray("images")?.let { list ->
                        for (i in 0 until list.length()) list.optString(i).takeIf(String::isNotBlank)?.let(ids::add)
                    }
                    ids += aiExtractMarkdownImageIds(row.optString("text"))
                }
            }
            ids
        }
    }.getOrDefault(emptySet())
}

/** 从单个会话数据库读取全部聊天记录与协议历史引用的用户上传图片编号（用于删对话时一起清理）。 */
internal fun aiReadConversationUploadIds(dbFile: File): Set<String> {
    if (!dbFile.isFile) return emptySet()
    val ids = HashSet<String>()
    runCatching {
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT data FROM ui_messages", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val images = JSONObject(cursor.getString(0)).optJSONArray("images") ?: continue
                    for (index in 0 until images.length()) images.optString(index).takeIf(String::isNotBlank)?.let(ids::add)
                }
            }
            db.rawQuery("SELECT data FROM protocol", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val refs = JSONObject(cursor.getString(0)).optJSONArray(AI_IMAGE_REFS) ?: continue
                    for (index in 0 until refs.length()) {
                        val id = refs.optString(index)
                        if (id.startsWith("u-")) ids += id
                    }
                }
            }
        }
    }
    return ids
}
