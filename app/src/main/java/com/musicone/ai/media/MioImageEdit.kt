package com.musicone

import android.graphics.*
import com.musicone.playerstyle.draft.PlayerWorkspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.*

internal data class MioRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun json() = JSONObject().put("x", x).put("y", y).put("width", width).put("height", height)
    fun rect() = Rect(x, y, x + width, y + height)
}

internal fun mioRegion(w: Int, h: Int, spec: JSONObject?): MioRect {
    if (spec == null) return MioRect(0, 0, w, h)
    if (spec.has("cell")) {
        val cols = spec.optInt("cols", 3)
        val rows = spec.optInt("rows", 3)
        val i = spec.getInt("cell") - 1
        require(cols in 1..min(1000, w) && rows in 1..min(1000, h) && i in 0 until cols * rows) { "网格编号越界" }
        val x = i % cols
        val y = i / cols
        return MioRect(x*w/cols, y*h/rows, (x+1)*w/cols-x*w/cols, (y+1)*h/rows-y*h/rows)
    }
    val percent = spec.optString("unit") == "percent"
    fun value(key: String, size: Int, fallback: Int) =
        if (!spec.has(key)) fallback else (spec.getDouble(key) * if (percent) size / 100.0 else 1.0).roundToInt()
    val x = value("x", w, 0)
    val y = value("y", h, 0)
    require(x in 0 until w && y in 0 until h) { "裁剪起点越界" }
    val width = value("width", w, w-x).coerceAtMost(w-x)
    val height = value("height", h, h-y).coerceAtMost(h-y)
    require(width > 0 && height > 0) { "裁剪范围为空" }
    return MioRect(x,y,width,height)
}

internal fun Bitmap.mioCrop(r: MioRect) = Bitmap.createBitmap(this, r.x, r.y, r.width, r.height)

internal fun Bitmap.mioResize(args: JSONObject): Bitmap {
    val w = args.optInt("width")
    val h = args.optInt("height")
    val targetW = if (w > 0) w else if (h > 0) (h * width.toDouble() / height).roundToInt() else width
    val targetH = if (h > 0) h else if (w > 0) (w * height.toDouble() / width).roundToInt() else height
    val scale = min(1.0, args.optInt("maxSide", 4096).coerceIn(1,4096).toDouble() / max(targetW, targetH))
    return Bitmap.createScaledBitmap(this, max(1,(targetW*scale).roundToInt()), max(1,(targetH*scale).roundToInt()), true)
}

internal fun Bitmap.mioBoundsOfContent(other: Bitmap?, tolerance: Int): MioRect? {
    require(other == null || width == other.width && height == other.height) { "差异裁剪要求尺寸相同" }
    val a = IntArray(width)
    val b = IntArray(width) { getPixel(0,0) }
    var l = width
    var t = height
    var r = -1
    var bottom = -1
    for (y in 0 until height) {
        getPixels(a,0,width,0,y,width,1)
        other?.getPixels(b,0,width,0,y,width,1)
        for (x in a.indices) {
            val c = a[x]
            val d = b[x]
            if (c == d || (c ushr 24 == 0 && d ushr 24 == 0)) continue
            if (abs(Color.alpha(c)-Color.alpha(d)) <= tolerance && abs(Color.red(c)-Color.red(d)) <= tolerance &&
                abs(Color.green(c)-Color.green(d)) <= tolerance && abs(Color.blue(c)-Color.blue(d)) <= tolerance) continue
            l = min(l,x); r = max(r,x); t = min(t,y); bottom = y
        }
    }
    return if (r < 0) null else MioRect(l,t,r-l+1,bottom-t+1)
}

internal fun Bitmap.mioAnalyze(args: JSONObject): JSONObject {
    val palette = HashMap<Int,Int>()
    var darkest = 1.0
    var brightest = 0.0
    var sum = 0.0
    var count = 0
    val step = max(1, max(width,height)/256)
    fun hex(c: Int) = "#%08X".format(c)
    for (y in 0 until height step step) for (x in 0 until width step step) {
        val c = getPixel(x,y)
        if (Color.alpha(c) == 0) continue
        val key = c and 0xfff0f0f0.toInt()
        palette[key] = (palette[key] ?: 0) + 1
        val lum = androidx.core.graphics.ColorUtils.calculateLuminance(c)
        sum += lum; count++
        brightest = max(brightest,lum); darkest = min(darkest,lum)
    }
    val points = args.optJSONArray("points")?.objects()?.take(100)?.map { hex(getPixel(it.getInt("x"), it.getInt("y"))) }.orEmpty()
    return JSONObject().put("palette", JSONArray(palette.entries.sortedByDescending { it.value }.take(8).map { hex(it.key) }))
        .put("colors", JSONArray(points.toList())).put("brightness", sum / max(count,1))
        .put("contrast", if (count == 0) 1.0 else (brightest+.05)/(darkest+.05))
        .put("contentBounds", mioBoundsOfContent(null, 6)?.json() ?: JSONObject.NULL)
}

/** 普通图片优先只解码目标区域，避免查看小图标时分配整张原图。 */
internal fun File.mioRegionImage(region: JSONObject?, side: Int = 4096): Bitmap {
    if (mioOrientation() == 1 && region != null) {
        val size = mioBounds()
        val r = mioRegion(size.outWidth, size.outHeight, region)
        val decoder = runCatching { BitmapRegionDecoder.newInstance(path, false) }.getOrNull()
        if (decoder != null) try {
            decoder.decodeRegion(r.rect(), BitmapFactory.Options().apply { inSampleSize = aiImageSampleSize(r.width,r.height,side) })
                ?.let { return scaleToLongSide(it, side) }
        } finally { decoder.recycle() }
    }
    val source = mioBitmap(side)
    if (region == null) return source
    val size = mioBounds()
    val swap = mioOrientation() in 5..8
    val w = if (swap) size.outHeight else size.outWidth
    val h = if (swap) size.outWidth else size.outHeight
    val r = mioRegion(w,h,region)
    return source.mioCrop(MioRect(r.x*source.width/w, r.y*source.height/h,
        max(1,r.width*source.width/w),max(1,r.height*source.height/h)))
}

internal fun PlayerWorkspace.mioFile(raw: String) = requireNotNull(original(mioMediaId(raw))) { "素材不存在或已清理" }

internal fun PlayerWorkspace.mioEdit(source: Bitmap, args: JSONObject): Bitmap? {
    var image = source
    val diff = args.optional("diffId")?.let { mioFile(it).mioRegionImage(args.optJSONObject("region")) }
    if (args.optBoolean("trim") || diff != null) {
        val bounds = image.mioBoundsOfContent(diff, args.optInt("tolerance", if (diff == null) 6 else 0).coerceIn(0,255))
        if (bounds != null) image = image.mioCrop(bounds) else if (diff != null) return null
    }
    val angle = args.optDouble("rotate", 0.0).toFloat()
    if (angle != 0f) image = Bitmap.createBitmap(image,0,0,image.width,image.height,Matrix().apply { postRotate(angle) },true)
    image = image.mioResize(args)
    val mask = args.optional("maskId")
    val layers = args.optJSONArray("layers")
    if (mask == null && layers == null) return image
    val target = image.copy(Bitmap.Config.ARGB_8888,true)
    val canvas = Canvas(target)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    layers?.objects()?.forEach { layer ->
        val overlay = mioFile(layer.getString("id")).mioBitmap(max(target.width,target.height))
        val x = layer.optInt("x")
        val y = layer.optInt("y")
        paint.alpha = (255*layer.optDouble("opacity",1.0).coerceIn(0.0,1.0)).roundToInt()
        canvas.drawBitmap(overlay,null,Rect(x,y,x+layer.optInt("width",overlay.width),y+layer.optInt("height",overlay.height)),paint)
    }
    if (mask != null) {
        paint.alpha = 255
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        canvas.drawBitmap(mioFile(mask).mioBitmap(max(target.width,target.height)),null,Rect(0,0,target.width,target.height),paint)
    }
    return target
}
