package com.musicone.stats

import android.graphics.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.ColorUtils
import com.musicone.HomeLaunchMark
import com.musicone.HomeLaunchTimeline
import kotlin.math.*

internal fun Float.unit() = coerceIn(0f, 1f)
internal fun smooth(v: Float) = v.unit().let { it * it * (3 - 2 * it) }
internal fun glide(v: Float) = v.unit().let { smooth(it) + 1.55f * it * it * (1 - it) * (1 - it) }
internal fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
internal fun blend(a: Int, b: Int, t: Float) = ColorUtils.blendARGB(a,b,t.unit())

internal class StoryInk(val dark: Boolean, val recap: PreparedRecap?, val gift: Bitmap?) {
    val fg = if (dark) 0xfff5f5f5.toInt() else 0xff191919.toInt()
    val bg = if (dark) 0xff141414.toInt() else Color.WHITE
    val blue = if (dark) 0xff92acff.toInt() else 0xff4165ee.toInt()
    val pale = blend(fg,bg,.85f)
    lateinit var c: Canvas
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val path = Path()
    private val mask = Path()
    private val box = RectF()
    private val crop = Rect()
    private val mark = PathMeasure(androidx.core.graphics.PathParser.createPathFromPathData(HomeLaunchMark.MarkPath),false)
    private val colors = mutableMapOf<Bitmap,Int>()
    private val photos = mutableMapOf<Tile,Bitmap?>()
    var sx = 0f
    var sy = 0f
    var dp = 1f
    var brandX = 0f
    var brandY = 0f
    val radius get() = 8.5f * 60 / 55.5f * dp
    val x0 get() = sx + 8 * 120 / 55.5f * dp
    val y0 get() = sy + 12 * 120 / 55.5f * dp
    fun beginTransition() {
        photos.entries.removeAll { it.value == null }
    }
    fun image(tile: Tile): Bitmap? {
        if (!photos.containsKey(tile)) photos[tile] = gift ?: (recap?.image(tile.keys) as? RecapImage.Available)?.bitmap?.asAndroidBitmap()
        return photos[tile]
    }
    fun tone(slide: Slide): Int {
        if (slide.scene == Scene.CAKE || slide.scene == Scene.NEW_YEAR || slide.scene == Scene.NEXT_YEAR) return 0xffea9c23.toInt()
        val bitmap = (slide.tiles.getOrNull(slide.selected) ?: slide.tiles.firstOrNull())?.let(::image)
            ?: recap?.data?.topTracks?.firstOrNull()?.tile()?.let(::image) ?: return fg
        return colors.getOrPut(bitmap) {
            val hsv = FloatArray(3)
            var score = 0f
            var result = fg
            for (x in 1..7) for (y in 1..7) {
                Color.colorToHSV(bitmap.getPixel(bitmap.width*x/8,bitmap.height*y/8),hsv)
                val weight = hsv[1] * hsv[2]
                if (weight > score && weight > .18f) {
                    score = weight
                    hsv[1] = hsv[1].coerceIn(.4f, if (dark) .54f else .84f)
                    hsv[2] = if (dark) .99f else .61f
                    result = Color.HSVToColor(hsv)
                }
            }
            while (ColorUtils.calculateContrast(result,bg) < 4.5) result = blend(result,fg,.14f)
            result
        }
    }
    fun brush(color: Int, width: Float = 0f, alpha: Float = 1f): Paint = paint.apply {
        style = if (width > 0f) Paint.Style.STROKE else Paint.Style.FILL
        this.color = color
        this.alpha = (alpha.unit()*255).roundToInt()
        strokeWidth = width
    }
    fun dot(x: Float, y: Float, r: Float, color: Int, alpha: Float = 1f) {
        if (r > .001f && alpha > 0f) c.drawCircle(x,y,r,brush(color,alpha = alpha))
    }
    fun line(x: Float,y: Float,u: Float,v: Float,r: Float,color: Int,a: Float = 1f) {
        if (r <= 0f || a <= 0f) return
        if (x == u && y == v) dot(x,y,r,color,a) else c.drawLine(x,y,u,v,brush(color,r*2,a))
    }
    fun text(value: String, x: Float, y: Float, size: Float, color: Int, a: Float, width: Float,
             align: Paint.Align = Paint.Align.CENTER, bold: Boolean = false) {
        if (a <= 0f || width <= 0f) return
        brush(color,alpha = a)
        paint.textSize = size
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textAlign = align
        val label = if (paint.measureText(value) <= width) value else value.take(paint.breakText(value,true,(width-size).coerceAtLeast(0f),null)) + "…"
        c.drawText(label,x,y-(paint.ascent()+paint.descent())/2,paint)
    }
    fun clip(x: Float,y: Float,size: Float,round: Float) {
        val r = size/2
        box.set(x-r,y-r,x+r,y+r)
        mask.rewind()
        mask.addRoundRect(box,round*r,round*r,Path.Direction.CW)
        c.clipPath(mask)
    }
    fun photo(tile: Tile,x: Float,y: Float,size: Float,round: Float,a: Float = 1f) {
        if (size < .1f || a <= 0) return
        val bitmap = image(tile)
        c.save()
        clip(x,y,size,round)
        if (bitmap != null) {
            val w = bitmap.width
            val h = bitmap.height
            val s = min(w,h)
            crop.set((w-s)/2,(h-s)/2,(w-s)/2+s,(h-s)/2+s)
            c.drawBitmap(bitmap,crop,box,brush(fg,alpha = a))
        } else {
            c.drawRect(box,brush(pale,alpha = a))
            text(tile.title.take(1).ifEmpty { "♪" },x,y,size*.34f,fg,a,size)
        }
        c.restore()
    }
    fun launch(ms: Float) {
        c.save()
        c.translate(sx,sy)
        c.scale(dp*120/55.5f,dp*120/55.5f)
        c.translate(-54f,-54f)
        fun trace(start: Float,end: Float,a: Float) {
            path.rewind()
            if (mark.getSegment(start*mark.length,end.unit()*mark.length,path,true))
                c.drawPath(path,brush(fg,8.5f,a))
            else if (start > .99f) dot(62f,66f,4.25f,fg)
        }
        if (ms < 490) {
            trace(0f,1f,.3f)
            val light = HomeLaunchTimeline.light((ms*700/490).toLong())
            for (j in 4 downTo 1) trace(0f,light+j*.018f*(light/.06f).unit(),HomeLaunchMark.HeadAlphas[j-1])
            trace(0f,light,1f)
        } else trace(smooth((ms-545)/395),1f,1f)
        c.restore()
    }
}
