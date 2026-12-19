package com.musicone.stats

import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Test
import org.junit.Assert.assertTrue

class StoryRendererTest {
    @Test fun drawEveryRouteInBothDirections() {
        val output = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.translate(180f, 220f)
        val ink = StoryInk(false, null, null).apply {
            c = canvas
            sy = 140f
            brandX = -90f
            brandY = sy
        }
        val tiles = List(16) { Tile("歌$it", keys=listOf("cover$it"), count=18-it) }
        val mark = Slide(Scene.MARK)
        val sources = Slide(Scene.SHARE, values=List(100) { (it%2).toLong() })
        fun verify(renderer: StoryRenderer, pages: List<Slide>) {
            (listOf(mark)+pages).zipWithNext().forEach { (a,b) ->
                for (t in listOf(0f,.15f,.32f,.46f,.79f,1f,.68f,.24f,0f)) {
                    canvas.drawColor(ink.bg)
                    renderer.render(a,b,t)
                    assertTrue(canvas.saveCount==1)
                }
            }
        }
        val intro = StoryRenderer(ink,null,null)
        for (ms in listOf(0f,240f,499f,870f,944f)) ink.launch(ms)
        for (i in 0..1) verify(intro,introScenes.map { intro(it,i) })
        verify(intro,listOf(Slide(Scene.CAKE),Slide(Scene.WISH,tiles=tiles.take(1))))
        for (annual in listOf(false,true)) {
            val calendar = Slide(Scene.CALENDAR, values=List(if (annual) 365 else 31) { (it%2).toLong() },offset=if (annual) 0 else 4)
            val renderer = StoryRenderer(ink,calendar,sources)
            val pages = buildList {
                add(calendar)
                add(Slide(Scene.TREND,values=List(if (annual) 12 else 31) { it.toLong() }))
                add(Slide(Scene.SONG,tiles=tiles.take(1)))
                add(Slide(Scene.ARTIST,tiles=tiles.takeLast(1)))
                if (annual) add(Slide(Scene.ALBUMS,tiles=tiles.take(9)))
                add(Slide(Scene.RANK,tiles=tiles.take(5)))
                if (annual) {
                    add(Slide(Scene.DISCOVERY,tiles=tiles.takeLast(1)))
                    add(Slide(Scene.CLOCK,tiles=tiles.take(1)))
                    add(sources)
                    add(Slide(Scene.ENDS,tiles=listOf(tiles.first(),tiles.last())))
                }
                add(Slide(Scene.WALL,tiles=tiles))
                add(Slide(Scene.SUMMARY,tiles=tiles.take(4)))
            }
            verify(renderer,pages)
        }
    }
}
