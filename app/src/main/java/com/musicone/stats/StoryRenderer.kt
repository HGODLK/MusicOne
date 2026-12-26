package com.musicone.stats

import kotlin.math.*

internal class StoryRenderer(val ink: StoryInk, calendar: Slide?, share: Slide?, newYear: Slide? = null) {
    private val year = ink.recap?.data?.period?.take(4)?.toIntOrNull() ?: 2001
    private val days = calendar?.let { DotField(it,year) }
    private val numerals = newYear?.let { NewYearField(it.stamp,calendar?.values?.size ?: 365) }
    private var sources = share?.let { DotField(it,year) }

    fun render(a: Slide,b: Slide,t: Float) = with(ink) {
        val tone = blend(tone(a),tone(b),glide(t))
        when {
            b.scene in introScenes -> features(a,b,t)
            a.scene == Scene.MARK && b.scene == Scene.NEW_YEAR -> numerals?.fireworks(ink,t)
            b.scene == Scene.NEW_YEAR || a.scene == Scene.NEXT_YEAR -> numerals?.rest(ink)
            a.scene == Scene.NEW_YEAR -> if (b.scene == Scene.CALENDAR && days != null) numerals?.morph(ink,days.spots(tone(b),pale),t) else {
                numerals?.leave(ink,t)
                val grow = glide((t-.3f)/.7f)
                c.save()
                c.scale(grow,grow)
                photos(b,b,1f)
                c.restore()
            }
            b.scene == Scene.NEXT_YEAR -> {
                chrome(a,1-smooth(t/.3f))
                numerals?.gather(ink,a.frames(),t)
            }
            a.scene == Scene.MARK && b.scene == Scene.CALENDAR -> days?.seed(ink,t,tone(b))
            b.scene == Scene.CALENDAR -> days?.seed(ink,1f,tone)
            b.scene == Scene.TREND -> days?.bars(ink,b,if (a.scene==Scene.CALENDAR) t else 1f,tone,old=a.selected,change=glide(t))
            a.scene == Scene.TREND && b.scene == Scene.SONG -> {
                days?.bars(ink,a,1f,tone,t)
                reveal(b,glide((t-.16f)/.84f))
            }
            b.scene == Scene.CAKE -> {
                val u = if (a.scene==Scene.MARK) glide(t/.65f) else 1f
                val grow = glide((t-.19f)/.81f)
                val x = mix(x0,0f,u)
                val y = mix(y0,-73.5f,u)
                c.save()
                c.translate(x,y)
                c.scale(grow,grow)
                c.translate(0f,73.5f)
                cake(0f)
                c.restore()
                dot(x,y,radius,blend(fg,tone(b),u),1-smooth((t-.47f)/.42f))
            }
            a.scene == Scene.CAKE && b.scene == Scene.WISH -> {
                if (b.tiles.isEmpty()) cake(0f,1-smooth(t/.235f)) else {
                    cake(t)
                    reveal(b,glide((t-.135f)/.865f))
                }
            }
            b.scene == Scene.WISH && b.tiles.isEmpty() -> cake(0f,0f)
            a.scene == Scene.SHARE || b.scene == Scene.SHARE -> {
                val grid = if (a.scene == Scene.SHARE) a else b
                if (sources?.slide != grid) sources = DotField(grid,year)
                if (a.scene == Scene.SHARE) {
                    sources?.share(ink,b,t,tone,b.scene != Scene.SHARE)
                    if (b.scene != Scene.SHARE) b.frames().forEach {
                        val f = glide((t-.32f)/.68f)
                        photo(it.tile,it.x*f,it.y*f,it.size*f,mix(1f,it.round,f))
                    }
                } else if (a.tiles.isEmpty()) {
                    sources?.seed(ink,t,tone)
                } else if (t < .32f) {
                    val p = a.frames().first()
                    val f = smooth(t/.32f)
                    val size = mix(p.size,radius*2,f)
                    val round = mix(p.round,1f,glide(f/.68f))
                    c.drawRoundRect(-size/2,-size/2,size/2,size/2,size*round/2,size*round/2,brush(tone))
                    photo(p.tile,0f,0f,size,round,1-smooth((f-.45f)/.55f))
                } else sources?.seed(ink,(t-.32f)/.68f,tone)
            }
            else -> photos(a,b,t)
        }
    }
}

private fun StoryInk.reveal(s: Slide,u: Float) {
    photo(s.tiles.first(),0f,0f,264*u,mix(1f,.24f,u))
}

private fun StoryInk.cake(q: Float,flame: Float = 1-smooth(q/.235f)) {
    c.save()
    c.scale(300f,300f)
    val gold = 0xffed9c24.toInt()
    fun curve(base: Float,depth: Float,delay: Float,top: Boolean = false) {
        val f = glide((q-delay)/.76f)
        val w = mix(.346f,.44f,f)
        val bend = mix(.097f,.1056f,f)
        val reach = mix(.346f,.1056f,f)
        val axis = mix(base,depth,f)
        val edge = axis + if (top) -bend else bend
        path.rewind()
        path.moveTo(-w,axis)
        path.cubicTo(-w,mix(axis,edge,.552f),-w+reach*.448f,edge,-w+reach,edge)
        path.lineTo(w-reach,edge)
        path.cubicTo(w-reach*.448f,edge,w,mix(axis,edge,.552f),w,axis)
        c.drawPath(path,brush(fg,.011f,1-smooth((f-.58f)/.42f)))
    }
    curve(.04f,-.3344f,.12f,true)
    for (j in 0..3) curve(floatArrayOf(.04f,.112f,.176f,.24f)[j],floatArrayOf(-.25f,-.085f,.085f,.3344f)[j],.12f+j*.035f)
    val edge = glide((q-.12f)/.76f)
    val bottom = glide((q-.225f)/.76f)
    for (sign in listOf(-1,1)) line(sign*mix(.346f,.44f,edge),mix(.04f,-.3344f,edge),
        sign*mix(.346f,.44f,bottom),mix(.24f,.3344f,bottom),.0055f,fg,1-smooth((edge-.6f)/.4f))
    val melt = glide((q-.045f)/.41f)
    c.drawOval(-.113f,.008f,.113f,.072f,brush(gold,.009f,1-melt))
    line(0f,.031f,0f,mix(-.146f,.031f,melt),.017f,fg,1-melt)
    for ((x,y,l) in listOf(Triple(-.25f,-.185f,.031f),Triple(.24f,-.25f,.021f),Triple(.43f,.022f,.015f),
        Triple(-.425f,.16f,.014f),Triple(.377f,-.13f,.009f),Triple(-.114f,-.354f,.009f))) {
        line(x-l,y,x+l,y,.004f,gold,1-melt)
        line(x,y-l,x,y+l,.004f,gold,1-melt)
    }
    if (flame > 0) {
        c.translate(.025f*sin(flame*PI.toFloat()),-.18f)
        c.scale(flame,flame)
        path.rewind()
        path.moveTo(0f,0f)
        path.cubicTo(-.087f,-.02f,0f,-.108f,.02f,-.15f)
        path.cubicTo(.025f,-.1f,.09f,-.015f,0f,0f)
        c.drawPath(path,brush(gold))
    }
    c.restore()
}
