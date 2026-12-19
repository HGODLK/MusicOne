package com.musicone

import android.graphics.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Suppress("DEPRECATION")
internal fun File.mioAnimationDuration(): Long = Movie.decodeFile(path)?.duration()?.toLong()?.takeIf { it > 0 }
    ?: webpFrames(null).first

@Suppress("DEPRECATION")
internal fun File.mioAnimationFrame(ms: Long): Bitmap {
    require(ms >= 0)
    val movie = Movie.decodeFile(path) ?: return requireNotNull(webpFrames(ms).second) { "动图时间越界" }
    require(ms < movie.duration() && movie.width().toLong()*movie.height() <= 16777216)
    movie.setTime(ms.toInt())
    return Bitmap.createBitmap(movie.width(),movie.height(),Bitmap.Config.ARGB_8888).also { movie.draw(Canvas(it),0f,0f) }
}

/** 逐块还原动态 WebP。每帧解码为普通 WebP 后依照混合、清除标记在画布上合成。 */
private fun File.webpFrames(time: Long?): Pair<Long,Bitmap?> {
    require(length() <= 64L*1024*1024) { "动图过大" }
    val bytes = readBytes()
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun tag(i: Int) = String(bytes,i,4,Charsets.US_ASCII)
    fun u24(i: Int) = data.getInt(i) and 0xffffff
    require(bytes.size >= 30 && tag(8) == "WEBP" && tag(12) == "VP8X") { "请选择 GIF 或动态 WebP" }
    val width = 1+u24(24)
    val height = 1+(u24(26) ushr 8)
    require(width.toLong()*height <= 16777216)
    val bitmap = if (time != null) Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888) else null
    val canvas = bitmap?.let { Canvas(it) }
    val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    var i = 12
    var elapsed = 0L
    while (i <= bytes.size-8) {
        val n = data.getInt(i+4)
        require(n in 0..bytes.size-i-8)
        if (tag(i) == "ANMF") {
            require(n >= 24)
            elapsed += u24(i+20).coerceAtLeast(1)
            if (time != null && canvas != null) {
                val x = 2*u24(i+8)
                val y = 2*u24(i+11)
                val flags = bytes[i+23].toInt()
                val alpha = tag(i+24) == "ALPH"
                val payload = n-16 + if (alpha) 18 else 0
                val frame = ByteBuffer.allocate(12+payload).order(ByteOrder.LITTLE_ENDIAN)
                    .put("RIFF".toByteArray()).putInt(payload+4).put("WEBP".toByteArray())
                if (alpha) frame.put("VP8X".toByteArray()).putInt(10).putInt(16).put(bytes,i+14,6)
                frame.put(bytes,i+24,n-16)
                val image = requireNotNull(BitmapFactory.decodeByteArray(frame.array(),0,frame.capacity()))
                val area = Rect(x,y,x+image.width,y+image.height)
                if (flags and 2 != 0) canvas.drawRect(area,clear)
                canvas.drawBitmap(image,x.toFloat(),y.toFloat(),null)
                if (elapsed > time) return elapsed to bitmap
                if (flags and 1 != 0) canvas.drawRect(area,clear)
            }
        }
        i += 8+n+(n and 1)
    }
    require(elapsed > 0) { "没有动图帧" }
    return elapsed to null
}
