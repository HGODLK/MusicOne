package com.musicone.stats

import android.graphics.Paint
import kotlin.math.*

internal data class FrameTile(val tile: Tile, val x: Float, val y: Float, val size: Float, val round: Float = .16f) {
    fun move(b: FrameTile,u: Float) = copy(x=mix(x,b.x,u),y=mix(y,b.y,u),size=mix(size,b.size,u),round=mix(round,b.round,u))
}

internal fun Slide.frames() = tiles.mapIndexed { i,t ->
    when (scene) {
        Scene.ALBUMS, Scene.WALL -> {
            val n = if (scene == Scene.ALBUMS) 3 else 4
            val step = 304.5f/n
            val slot = if (scene == Scene.WALL && i == tiles.lastIndex && i > 0 && pinEnds) 15 else i
            FrameTile(t,(slot%n-(n-1)/2f)*step,(slot/n-(n-1)/2f)*step,
                (step-4.5f)*(if (i==selected) .91f else 1f))
        }
        Scene.RANK -> FrameTile(t,-99f,(i-(tiles.size-1)/2f)*53,42f,if (t.face) 1f else .16f)
        Scene.ENDS -> FrameTile(t,(i-.5f)*150,0f,138f)
        Scene.SUMMARY -> FrameTile(t,(i-(tiles.size-1)/2f)*75.75f,-22f,72.75f)
        Scene.ARTIST, Scene.DISCOVERY -> FrameTile(t,0f,0f,234f,1f)
        else -> FrameTile(t,0f,0f,264f,.24f)
    }
}

internal fun StoryInk.chrome(s: Slide,a: Float) {
    if (a <= 0f) return
    when (s.scene) {
        Scene.RANK -> s.frames().forEachIndexed { i,v ->
            val color = if (i == s.selected) tone(s) else fg
            text((s.offset+i+1).toString().padStart(2,'0'),-149f,v.y,12f,color,a,25f,Paint.Align.LEFT)
            text(v.tile.title,-67f,v.y,14f,color,a,151f,Paint.Align.LEFT,true)
            text("${v.tile.count} 次",149f,v.y,12f,color,a,62f,Paint.Align.RIGHT)
        }
        Scene.SUMMARY -> {
            line(-150f,-123f,150f,-123f,.6f,fg,a)
            text("MusicOne",-150f,-93f,17f,fg,a,160f,Paint.Align.LEFT,true)
            text(s.stamp,150f,-93f,13f,fg,a,135f,Paint.Align.RIGHT)
            text(s.total,0f,59f,29f,fg,a,300f,bold=true)
            text(s.caption,0f,94f,12f,fg,a,300f)
            line(-150f,123f,150f,123f,.6f,fg,a)
        }
        else -> Unit
    }
}

private fun StoryInk.transform(l: FrameTile,r: FrameTile,u: Float,iris: Boolean = false) {
    val p = l.move(r,u)
    if (u < 1f) photo(l.tile,p.x,p.y,p.size,p.round)
    if (u <= 0f || l.tile == r.tile && u < 1f) return
    if (iris && u < 1f) {
        c.save()
        clip(p.x,p.y,p.size*smooth((u-.12f)/.82f),p.round)
    }
    photo(r.tile,p.x,p.y,p.size,p.round,if (iris) 1f else u)
    if (iris && u < 1f) c.restore()
}

private fun StoryInk.fold(grid: List<FrameTile>,row: List<FrameTile>,q: Float) {
    val unused = grid.toMutableList()
    val slots = row.map { target ->
        val match = unused.find { it.tile.keys.isNotEmpty() && it.tile.keys.any(target.tile.keys::contains) }
        unused.remove(match)
        match
    }.toMutableList()
    row.forEachIndexed { i,target ->
        if (slots[i] == null) {
            val nearest = unused.minByOrNull { hypot(it.x-target.x,it.y-target.y) }
            unused.remove(nearest)
            slots[i] = nearest
        }
    }
    for (v in unused) {
        val dest = row.minByOrNull { hypot(it.x-v.x,it.y-v.y) } ?: v
        val t = glide(q/.9f)
        photo(v.tile,mix(v.x,dest.x,t),mix(v.y,dest.y,t),v.size*(1-t),v.round)
    }
    row.forEachIndexed { i,target ->
        val origin = slots[i] ?: target.copy(size=0f,x=0f,y=0f)
        val delay = i*.035f
        transform(origin,target,glide((q-delay)/(1-delay)))
    }
}

internal fun StoryInk.photos(a: Slide,b: Slide,t: Float) {
    val left = a.frames()
    val right = b.frames()
    val u = glide(t)
    if (a == b) chrome(b,1f) else {
        chrome(a,1-smooth(t/.42f))
        chrome(b,smooth((t-.54f)/.46f))
    }
    when {
        a.scene == Scene.ENDS && b.scene == Scene.WALL && right.size >= 2 -> {
            val p = smooth(t)
            for (i in 1 until right.lastIndex) {
                val v = right[i]
                val delay = .035f+.066f*abs(i%4+i/4-3)
                val f = glide((t-delay)/(1-delay))
                val spread = mix(.45f*p,1f,f)
                photo(v.tile,v.x*spread,v.y*spread,v.size*f,v.round)
            }
            transform(left.first(),right.first(),p)
            transform(left.last(),right.last(),p)
        }
        a.scene == Scene.WALL && b.scene == Scene.SUMMARY ||
        a.scene == Scene.ALBUMS && b.scene == Scene.RANK -> fold(left,right,t)
        a.scene == Scene.RANK && b.scene == Scene.WALL -> fold(right,left,1-t)
        left.size == 1 && right.size > 1 || right.size == 1 && left.size > 1 -> {
            val forward = left.size == 1
            val hero = if (forward) left.first() else right.first()
            val grid = if (forward) right else left
            val q = if (forward) t else 1-t
            val center = grid.indices.minBy { hypot(grid[it].x,grid[it].y) }
            grid.forEachIndexed { i,tile ->
                if (i != center) {
                    val corner = abs(tile.y)>60 && abs(tile.x)>60
                    val delay = if (corner) .19f else .055f
                    val f = glide((q-delay)/(1-delay))
                    val follow = if (corner) glide((q-.055f)/.945f)*(1-f) else 0f
                    photo(tile.tile,tile.x*f,tile.y*(f+follow),tile.size*mix(.74f,1f,f),tile.round,smooth(f/.28f))
                }
            }
            transform(hero,grid[center],glide(q),true)
        }
        else -> for (i in 0 until max(left.size,right.size)) {
            val l = left.getOrNull(i)
            val r = right.getOrNull(i)
            if (l!=null && r!=null) transform(l,r,u,left.size==1 && a.scene!=b.scene)
            else if (r!=null) photo(r.tile,r.x*u,r.y*u,r.size*u,r.round)
            else if (l!=null) photo(l.tile,l.x*(1-u),l.y*(1-u),l.size*(1-u),l.round)
        }
    }
}
