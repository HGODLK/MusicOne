package com.musicone.playerstyle

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.musicone.LYRIC_FAR_OPACITY
import com.musicone.lyricRaisedOpacity
import com.musicone.softMarqueeLeadingFade
import com.musicone.sourceintegration.HostElementStyle
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 数据播放器跟手、转屏和换色的规则。 */
class MscsPlayerPolishTest {
    @Test fun directionLocksOnlyWhenItClearlyLeans() {
        assertNull(mscsLockedSwipe(Offset(6f, 4f), 8f))
        // 斜着划先观察，不抢封面切歌，也不误开歌词。
        assertNull(mscsLockedSwipe(Offset(20f, 22f), 8f))
        assertEquals(MscsGesture.SWIPE_UP, mscsLockedSwipe(Offset(10f, -20f), 8f))
        assertEquals(MscsGesture.SWIPE_LEFT, mscsLockedSwipe(Offset(-20f, 10f), 8f))
    }

    @Test fun dismissStartsAwayFromLyricsAndControls() {
        assertTrue(mscsCanDismissFrom(400f, 800f, null))
        assertFalse(mscsCanDismissFrom(700f, 800f, null))
        assertFalse(mscsCanDismissFrom(400f, 800f, MscsDragRouter().apply { onLyrics = true }))
        assertFalse(mscsCanDismissFrom(400f, 800f, MscsDragRouter().apply { onControls = true }))
    }

    @Test fun visibleButtonsWorkOnTheWakingTouch() {
        assertFalse(mscsWakesOnly("queue", 1f, emptyList()))
        assertTrue(mscsWakesOnly("queue", 0f, listOf("idle+playing")))
        // 作者有意做成透明的点按区不受影响。
        assertFalse(mscsWakesOnly("image", 0f, listOf("lyrics")))
        assertTrue(mscsWakesOnly("lyrics", 1f, emptyList()))
    }

    @Test fun lyricsHiddenByTheLayoutNeverTakeTheBackKey() {
        val page = MscsPageState(emptyList(), null, { null }, {})
        page.set("lyrics", true)
        assertEquals("lyrics", page.topPanel(emptySet()))
        assertNull(page.topPanel(setOf("lyrics"), lyrics = false))
        assertFalse(mscsFollowsLyrics(JSONObject("""{"elements":[{"id":"a","type":"artwork","states":{"paused":{"scale":0.9}}}]}""")))
    }

    @Test fun lyricWindowFollowsTheTurnAndReversesFromWhereItIs() {
        val turn = MscsLyricWindowTurn()
        fun frame(width: Float, height: Float) = mscsLyricFrame(Size(width, height), Offset(10f, height * .4f), null, 1f)
        val portrait = frame(300f, 500f)
        val landscape = frame(400f, 200f)
        turn.frame(portrait, false, 1f)
        turn.capture()
        assertEquals(portrait, turn.frame(landscape, true, 0f))
        val half = turn.frame(landscape, true, .5f)
        assertEquals(340f, half.right, .01f)
        turn.capture()
        assertEquals(half, turn.frame(portrait, true, 0f))
        assertEquals(portrait, turn.frame(portrait, true, 1f))
        assertEquals(landscape, turn.frame(landscape, false, 1f))
    }

    @Test fun coverCornerLooksTheSameWhileTheCoverIsScaled() {
        val fixed = MscsCornerShape(20f, 0f)
        assertEquals(20f, fixed.turningCorner(300f, 1f, 1f), .01f)
        // 画面还放大着 1.6 倍，圆角先按倍数折小，看到的仍是 20。
        assertEquals(12.5f, fixed.turningCorner(300f, 1.6f, 1f), .01f)
        assertEquals(150f, MscsCornerShape(20f, 1f).turningCorner(300f, 1.6f, 1f), .01f)
    }

    @Test fun coverBackgroundHidesTheLayerBelow() {
        val cover = MscsBackgroundSpec(MscsBackgroundType.COVER, null, null, null, extras = MscsElementExtras(scaleX = 1.2f, scaleY = 1.2f))
        assertTrue(cover.coversPage())
        assertFalse(cover.copy(extras = MscsElementExtras(scaleX = .8f, scaleY = .8f)).coversPage())
        assertFalse(MscsBackgroundSpec(MscsBackgroundType.GRADIENT, Color.Black.copy(alpha = .5f), null, null).coversPage())
    }

    @Test fun onlySingleColorElementsAreTinted() {
        fun only(type: String, style: HostElementStyle = HostElementStyle(color = Color.Red), extras: MscsElementExtras = MscsElementExtras.None,
            favorite: Boolean = false) = mscsOnlyColor(type, style, extras, Color.White, favorite)
        assertEquals(Color.Red, only("title"))
        assertEquals(Color.White, only("title", HostElementStyle.None))
        assertNull(only("queue", HostElementStyle(color = Color.Red, background = Color.Black)))
        assertNull(only("title", extras = MscsElementExtras(shadow = MscsShadow(4f, Color.Black, 0f, 0f))))
        assertNull(only("progress"))
        assertEquals(Color.Blue, only("favorite", HostElementStyle(color = Color.Red, activeColor = Color.Blue), favorite = true))
    }

    @Test fun farLinesKeepTheRequestedOpacity() {
        assertEquals(.3f, lyricRaisedOpacity(.3f, null), 0f)
        assertEquals(.6f, lyricRaisedOpacity(LYRIC_FAR_OPACITY, .6f), .001f)
        assertEquals(1f, lyricRaisedOpacity(1f, .6f), .001f)
        assertTrue(lyricRaisedOpacity(.5f, .6f) > lyricRaisedOpacity(.3f, .6f))
        val style = parseMscsStyle(JSONObject("""{"farOpacity":0.6}"""), emptyMap(), extended = true)
        assertEquals(.6f, style.lyrics!!.farOpacity!!, .001f)
        assertNull(parseMscsStyle(JSONObject("""{"farOpacity":0.6}"""), emptyMap()).lyrics)
    }

    @Test fun marqueeShowsTheFullBeginning() {
        assertEquals(0f, softMarqueeLeadingFade(0f, 200f, 18f), 0f)
        assertEquals(1f, softMarqueeLeadingFade(100f, 200f, 18f), 0f)
        assertEquals(0f, softMarqueeLeadingFade(200f, 200f, 18f), 0f)
    }
}
