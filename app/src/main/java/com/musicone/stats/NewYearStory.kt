package com.musicone.stats

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import java.time.LocalDate
import kotlin.math.*

/** 新年祝福：year 是刚开始的这一年，wish 在打开时抽定，翻页来回不变。 */
internal data class NewYearStory(val year: Int, val wish: String) {
    fun slide(scene: Scene, annual: Boolean): Slide =
        if (scene == Scene.NEW_YEAR) Slide(scene, "$year 年　 /　MusicOne", "新年快乐", wish,
            next = if (annual) "翻开 ${year - 1}" else "开始 $year", stamp = year.toString())
        else Slide(scene, "${year - 1} → $year", "下一首，新的一年", "愿你有新歌可期，也有旧歌可回。",
            next = "开始 $year", stamp = year.toString())
}

/** 只在元旦假期（1 月 1 日到 3 日）祝福，过后再看年度回顾就是普通版。 */
internal fun newYearOf(today: LocalDate): Int? = today.year.takeIf { today.monthValue == 1 && today.dayOfMonth <= 3 }

internal val newYearWishes = listOf(
    "新的一年，愿你常有好歌，也常有好心情。",
    "旧歌留在歌单里，新歌正在路上。",
    "愿新一年的每一天，都有一首刚刚好的歌。",
    "今年的第一首歌，由你来选。",
    "愿你想见的人常见，想听的歌常在。",
    "把去年轻轻放下，按下新一年的播放键。",
)

internal const val NEW_YEAR_MS = 2350
private const val GOLD = 0xffed9c24.toInt()
private const val RISE_MS = 500f

internal data class Spot(val x: Float, val y: Float, val r: Float, val color: Int)

private class Shell(val x: Float, val y: Float, val start: Float, val reach: Float)
private val shells = listOf(Shell(0f, -64f, 0f, 128f), Shell(-96f, -26f, 170f, 66f), Shell(96f, -44f, 320f, 74f))

/** 在 width × height 内按网格取落在字形里的点，取不超过 limit 个时最密的一档；返回点和网格间距。 */
internal fun samplePoints(width: Int, height: Int, limit: Int, inside: (Int, Int) -> Boolean): Pair<List<Pair<Int, Int>>, Float> {
    var step = 13f
    while (step < 60f) {
        val points = buildList {
            for (i in 0..(width / step).toInt()) for (j in 0..(height / step).toInt()) {
                val x = (i * step).roundToInt()
                val y = (j * step).roundToInt()
                if (x < width && y < height && inside(x, y)) add(x to y)
            }
        }
        if (points.size <= limit) return points to step
        step += .5f
    }
    return emptyList<Pair<Int, Int>>() to step
}

private fun noise(i: Int): Float = (sin(i * 127.1 + 11.7) * 43758.5453).let { (it - floor(it)).toFloat() }

/** 年份点阵与烟花。count 个光点从烟花落成数字，再散成日历；多出的点与同一格重合。 */
internal class NewYearField(year: String, private val count: Int) {
    private val digits: List<Spot> = run {
        val width = 900
        val height = 360
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textSize = 100f; color = Color.BLACK }
        paint.textSize = 100f * 822f / paint.measureText(year).coerceAtLeast(1f)
        val bounds = Rect().also { paint.getTextBounds(year, 0, year.length, it) }
        Canvas(bitmap).drawText(year, width / 2f - bounds.exactCenterX(), height / 2f - bounds.exactCenterY(), paint)
        val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        bitmap.recycle()
        val (points, step) = samplePoints(width, height, count) { x, y -> Color.alpha(pixels[y * width + x]) > 128 }
        val base = points.map { (x, y) -> Spot((x - width / 2) / 3f, (y - height / 2) / 3f, step / 3 * .41f, GOLD) }
        if (base.isEmpty()) List(count) { Spot(0f, 0f, 0f, GOLD) } else List(count) { base[(it.toLong() * base.size / count).toInt()] }
    }
    private val delays = FloatArray(count) { noise(it + 300) * 220 + abs(digits[it].x) * .5f }

    private fun shell(i: Int) = shells[when (i % 5) { 3 -> 1; 4 -> 2; else -> 0 }]

    fun rest(ink: StoryInk) = digits.forEach { ink.dot(it.x, it.y, it.r, it.color) }

    /** 从启动 M 的光点升空、炸开，再落成年份。 */
    fun fireworks(ink: StoryInk, t: Float) = with(ink) {
        if (t >= 1f) return@with rest(this)
        val ms = t * NEW_YEAR_MS
        for (shell in shells) {
            val u = (ms - shell.start) / RISE_MS
            if (u < 0f || u > 1f) continue
            for (j in 9 downTo 0) {
                val v = (u - j * .022f).unit()
                dot(mix(x0, shell.x, smooth(v)), mix(y0, shell.y, 1 - (1 - v) * (1 - v)), mix(radius, 3.2f, smooth(u * 1.6f)) * (1 - j * .085f),
                    blend(fg, GOLD, u * 2), if (j == 0) 1f else (1 - j / 10f) * .4f * (u * 8).unit())
            }
        }
        // 最后一路升空前，出发点一直留着，避免启动光点突然消失。
        val leave = ms / shells.last().start
        if (leave < 1f) dot(x0, y0, radius * (1 - leave * .6f), fg)
        val hot = if (dark) 0xfffff4d6.toInt() else 0xfffac775.toInt()
        for (i in 0 until count) {
            val burst = shell(i)
            val age = (ms - burst.start - RISE_MS) / 1000
            if (age < 0f) continue
            val angle = i * 2.399963f
            val reach = burst.reach * (sqrt(noise(i + 50)) * .94f + .06f)
            fun x(at: Float) = burst.x + cos(angle) * reach * (1 - exp(-4.6f * at))
            fun y(at: Float) = burst.y + sin(angle) * reach * (1 - exp(-4.6f * at)) + 34 * at * at
            val target = digits[i]
            val q = glide((ms - 1250 - delays[i]) / 780)
            val px = mix(x(age), target.x, q)
            val py = mix(y(age), target.y, q)
            if (q < .02f && age in .048f..<.7f) line(x(age - .048f), y(age - .048f), px, py, 1f, GOLD, .4f * (1 - age / .7f))
            val flicker = if (q < .5f) .72f + .28f * sin(ms * .02f + i * 1.7f) else 1f
            dot(px, py, mix(1.3f + noise(i + 70) * 1.5f, target.r, q), blend(GOLD, hot, 1 - (age / .28f).unit()), mix(flicker, 1f, q))
        }
    }

    /** 数字与另一组等量的点互相变形；fade 控制另一端是否淡出。 */
    fun morph(ink: StoryInk, other: List<Spot>, t: Float, fade: Boolean = false) = with(ink) {
        for (i in 0 until count) {
            val a = digits[i]
            val b = other[i]
            val lag = .22f * (hypot(a.x, a.y) / 170).unit()
            val u = glide((t - lag) / (1 - lag))
            val drift = sin(PI.toFloat() * u) * 10 * (noise(i) - .5f)
            dot(mix(a.x, b.x, u) + drift, mix(a.y, b.y, u) - drift, mix(a.r, b.r, u), blend(a.color, b.color, u),
                if (fade) 1 - smooth((t - .8f) / .2f) else 1f)
        }
    }

    /** 收尾：总结页的封面收小，化成光点重新拼出年份。 */
    fun gather(ink: StoryInk, covers: List<FrameTile>, t: Float) {
        val from = List(count) { i ->
            val cover = covers.getOrNull((i.toLong() * covers.size / count).toInt())
            if (cover == null) Spot(0f, 0f, 0f, GOLD)
            else Spot(cover.x + (noise(i) - .5f) * cover.size * .64f, cover.y + (noise(i + 900) - .5f) * cover.size * .64f, 4f, GOLD)
        }
        morph(ink, from, 1 - t, true)
        val left = 1 - glide(t / .45f)
        for (cover in covers) ink.photo(cover.tile, cover.x, cover.y, cover.size * left, mix(1f, cover.round, left))
    }

    /** 后面不是日历时，数字先散去，下一页再长出来。 */
    fun leave(ink: StoryInk, t: Float) = with(ink) {
        for (spot in digits) dot(spot.x, spot.y, spot.r * (1 - smooth(t / .4f)), spot.color)
    }
}
