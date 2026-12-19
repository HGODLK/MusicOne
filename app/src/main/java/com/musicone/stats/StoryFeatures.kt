package com.musicone.stats

import android.graphics.PathMeasure
import androidx.core.graphics.PathParser
import kotlin.math.*

private data class Part(val x: Float, val y: Float, val extent: Float, val r: Float, val color: Int) {
    fun toward(b: Part, t: Float) = Part(mix(x,b.x,t),mix(y,b.y,t),mix(extent,b.extent,t),mix(r,b.r,t),blend(color,b.color,t))
}

private val letters by lazy {
    listOf("M5 63 C10 40 18 5 26 6 C35 7 24 55 30 55 C34 55 49 3 58 6 C66 9 43 86 79 42",
        "M82 31 C69 76 87 67 102 42","M119 32 C98 25 87 69 109 64 C129 60 131 25 116 32 C108 36 125 55 140 39").map { d ->
        val m = PathMeasure(PathParser.createPathFromPathData(d),false)
        Array(101) { i -> FloatArray(2).apply {
            m.getPosTan(m.length*i/100,this,null)
            this[0] = (this[0]-72)*300/155
            this[1] = (this[1]-36)*300/155
        } }
    }
}

private fun StoryInk.parts(s: Slide) = buildMap<String,Part> {
    val ink = if (dark) fg else 0xff19202c.toInt()
    when (s.scene) {
        Scene.MARK -> put("bead",Part(x0,y0,0f,radius,fg))
        Scene.BRAND -> put("bead",Part(brandX,brandY,0f,5*dp,ink))
        Scene.MIO -> put("bead",Part(26.4f,-48f,0f,10.5f,blue))
        Scene.SOURCES, Scene.MIX -> {
            val sources = s.scene == Scene.SOURCES
            val list = !sources && s.selected == 0
            for (k in 0..2) {
                if (sources && k == 1) continue
                val x = if (list) -79.2f else (k-1)*(if (sources) 58.5f else 96f)
                val y = if (list) (k-1)*57f else 0f
                val chosen = k == s.selected*2
                val color = if (sources) { if (chosen) blue else ink } else listOf(blue,ink,0xff8497b9.toInt())[k]
                put("ring$k",Part(x,y,if (list) 18f else if (sources) 41.1f else 36f,
                    if (sources) 1.8f else 2.4f,if (sources && !chosen) pale else color))
                for (j in 0..4) {
                    val len = if (list) 0f else if (sources) floatArrayOf(6.9f,15.3f,24f,12f,5.7f)[(j+k/2)%5] else 6.6f+10.8f*sin(j*.78f)
                    put("wave$k$j",Part(x+if (list) 0f else (j-2)*9.3f,y,len,if (!list) 2.7f else if (j==2) 4.2f else 0f,color))
                }
                if (list) {
                    val w = floatArrayOf(64.5f,48f,58.5f)[k]
                    put("row$k",Part(w-37.8f,y,w,3.3f,color))
                }
            }
        }
        Scene.PLAYER -> {
            val x = if (s.selected == 1) 70.5f else -70.5f
            put("ring0",Part(x,-19.5f,49.5f,2.4f,ink))
            put("bead",Part(x,-19.5f,0f,12.9f,blue))
            for (j in 0..3) {
                val w = floatArrayOf(41.25f,51.75f,47.25f,33f)[j]
                put("row$j",Part(w-x-52.5f,-57+j*24.6f,w,3.6f,if (j==1) blue else pale))
            }
            put("rail",Part(0f,61.5f,117f,1.8f,pale))
            put("progress",Part(-77.25f,61.5f,39.75f,1.8f,ink))
            put("cursor",Part(-37.5f,61.5f,0f,6.3f,blue))
        }
        else -> Unit
    }
}

private fun StoryInk.drawPart(key: String, v: Part) = with(v) {
    if (r < .02f) return@with
    when {
        extent < .04f -> dot(x,y,r,color)
        key.startsWith("ring") -> c.drawCircle(x,y,extent,brush(color,r*2))
        key.startsWith("wave") -> line(x,y-extent,x,y+extent,r,color)
        else -> line(x-extent,y,x+extent,y,r,color)
    }
}

// 每根横线按弧长连续弯成一个字母，蓝点单独沿弧线落到 i 上。
private fun StoryInk.writeMio(other: Map<String,Part>, bead: Part, q: Float) {
    val rows = "row0" in other
    val ink = if (dark) fg else 0xff19202c.toInt()
    letters.forEachIndexed { i, points ->
        val row = other[if (rows) "row$i" else "wave${i}2"] ?: Part(0f,0f,0f,0f,ink)
        val u = glide((q-i*.085f)/.83f)
        path.rewind()
        val lift = sin(PI.toFloat()*u)*19.5f*(1-i)
        points.forEachIndexed { j, point ->
            val offset = row.extent*(j/50f-1)
            val x = mix(row.x + if (rows) offset else 0f,point[0],u)
            val y = mix(row.y + if (rows) 0f else offset,point[1],u)-lift
            if (j==0) path.moveTo(x,y) else path.lineTo(x,y)
        }
        c.drawPath(path,brush(blend(row.color,ink,u),2*mix(row.r,7.8f,u)))
    }
    val dotKey = if ("rail" in other) "bead" else if (rows) "wave02" else "wave01"
    other.forEach { (key,v) ->
        if (key in listOf("row0","row1","row2") || !rows && key.startsWith("wave") && key.endsWith("2")) return@forEach
        val dot = key == dotKey
        val u = if (dot) glide((q-.07f)/.84f) else glide(q/.61f)
        val target = if (dot) bead else Part(letters[(key.last().digitToIntOrNull() ?: 1)%3][0][0],51f,0f,0f,ink)
        val p = v.toward(target,u)
        drawPart(key,if (dot) p.copy(y = p.y - 72*sin(PI.toFloat()*u)) else p)
    }
}

internal fun StoryInk.features(a: Slide,b: Slide,t: Float) {
    val left = parts(a)
    val right = parts(b)
    if (a.scene == Scene.MIO || b.scene == Scene.MIO) {
        if (a.scene == Scene.MIO) writeMio(right,left.getValue("bead"),if (b.scene == Scene.MIO) 1f else 1-t)
        else writeMio(left,right.getValue("bead"),t)
        return
    }
    for (key in left.keys + right.keys) {
        val l = left[key]
        val r = right[key]
        fun rest(v: Part, map: Map<String,Part>): Part {
            val anchor = map["ring"+key.getOrNull(4)] ?: map["bead"] ?: map["ring1"] ?: map["ring0"] ?: v
            return Part(anchor.x,anchor.y,0f,0f,v.color)
        }
        val j = key.last().digitToIntOrNull() ?: 0
        val delay = when {
            key.startsWith("row") -> .14f+.039f*j
            key.startsWith("wave") -> .075f+.035f*abs(j-2)
            else -> .045f
        }
        val u = glide(if (l!=null && r!=null) t else if (l!=null) t/.88f else (t-delay)/(1-delay))
        drawPart(key,(l ?: rest(r!!,left)).toward(r ?: rest(l!!,right),u))
    }
}
