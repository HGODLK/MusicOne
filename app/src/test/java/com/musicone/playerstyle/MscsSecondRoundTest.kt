package com.musicone.playerstyle

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.musicone.MotionPhase
import com.musicone.MusicSource
import com.musicone.MusicTrack
import com.musicone.RapidTrackSwitch
import com.musicone.RapidTrackSwitchPhase
import com.musicone.SoftMarqueeState
import com.musicone.SoftMarqueeTurnSnapshot
import com.musicone.TrackTransitionDirection
import com.musicone.pageCutout
import com.musicone.screenCutout
import com.musicone.softMarqueeTrailingFade
import com.musicone.softMarqueeTurnWindow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.musicone.sourceintegration.hostClockTurn
import com.musicone.sourceintegration.hostFlightFill
import com.musicone.sourceintegration.hostFlightRadius
import com.musicone.sourceintegration.sourcePlayerDismissStartable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自定义播放器第二轮反馈：手势行程、飞行圆角、跑马灯、屏幕外形与时钟。 */
class MscsSecondRoundTest {
    private fun read(elements: String, extra: String = "") = MscsArchive.read("""{"format":"musicone-player","schemaVersion":1,"id":"t",
        "name":"t","version":"1","layouts":{"phonePortrait":{"background":{"type":"flow"},$extra"elements":[$elements]}}}""".byteInputStream())
    private val play = """{"id":"p","type":"playPause","x":0.5,"y":0.9,"widthDp":64,"heightDp":64}"""

    @Test fun nonSquareCoverKeepsRoundCornersWhileFlying() {
        val stretch = Offset(.2f, .25f)
        val radius = hostFlightRadius(40f, stretch)
        // 缩放以后横竖看到的半径相同，画面两个方向的总缩放也相同。
        assertEquals(radius.x * stretch.x, radius.y * stretch.y, .001f)
        val fill = hostFlightFill(stretch)
        assertEquals(fill.x * stretch.x, fill.y * stretch.y, .001f)
        assertTrue(fill.x >= 1f && fill.y >= 1f)
        assertEquals(40f, hostFlightRadius(40f, null).x, 0f)
    }

    @Test fun peekingTheLyricWindowDoesNotMoveIt() {
        val small = mscsLyricFrame(Size(100f, 100f), Offset(0f, 40f), null, 1f)
        val large = mscsLyricFrame(Size(100f, 400f), Offset(0f, 160f), null, 1f)
        val turn = MscsLyricWindowTurn()
        turn.frame(small, false, 1f)
        turn.capture()
        assertEquals(small.mix(large, .5f), turn.peek(large, true, .5f))
        assertEquals(small.mix(large, 0f), turn.frame(large, true, 0f))
        assertEquals(large, turn.peek(large, false, 0f))
    }

    @Test fun marqueeKeepsItsPlaceWhenOnlyTheWindowChanges() {
        val state = SoftMarqueeState(keeps = true)
        state.resize(400, 200)
        state.advance(50f)
        state.resize(400, 300)
        assertEquals(50f, state.offset, 0f)
        state.resize(200, 150)
        assertEquals(25f, state.offset, 0f)
        state.resize(200, 200)
        assertFalse(state.overflows)
        repeat(200) { state.settle(.016f) }
        assertEquals(0f, state.offset, 0f)
        assertFalse(state.layered)
    }

    @Test fun marqueeStartsOverWithoutATextIdentity() {
        val state = SoftMarqueeState(keeps = false)
        state.resize(400, 200)
        state.advance(50f)
        state.resize(380, 200)
        assertEquals(0f, state.offset, 0f)
    }

    @Test fun trailingFadeAppearsGradually() {
        assertEquals(0f, softMarqueeTrailingFade(200, 200, 0f, 20f), 0f)
        assertEquals(.4f, softMarqueeTrailingFade(202, 200, 0f, 20f), .001f)
        assertEquals(1f, softMarqueeTrailingFade(206, 200, 0f, 20f), .001f)
        assertEquals(1f, softMarqueeTrailingFade(400, 200, 0f, 20f), 0f)
    }

    @Test fun lyricDragFollowsTheMeasuredDistance() {
        val spec = MscsDragSpec("lyrics", "up", fraction = .42f, hostDefault = true)
        val travel = MscsTravel(spec, false, 300f, 1f)
        travel.move(60f)
        travel.fit(600f)
        assertEquals(.1f, travel.progress, .001f)
        // 行程只按第一次量到的算，途中布局变化不会让画面跳。
        travel.fit(200f)
        assertEquals(.1f, travel.progress, .001f)
        assertFalse(MscsDragSpec("lyrics", "up", dp = 200f).adaptive)
        assertFalse(MscsDragSpec("queue", "up").adaptive)
    }

    @Test fun catchingHalfwayBringsLyricsAndCoverTogether() {
        val travel = MscsTravel(MscsDragSpec("lyrics", "up", dp = 100f), true, 100f, 1f, .5f, .7f, true)
        travel.move(0f)
        assertEquals(.7f, travel.lyrics, .001f)
        travel.move(50f)
        assertEquals(1f, travel.progress, .001f)
        assertEquals(1f, travel.lyrics, .001f)
    }

    @Test fun pageGestureYieldsToWhatIsUnderTheFinger() {
        val router = MscsDragRouter()
        router.onProgress = true
        assertTrue(router.yields(vertical = true, opensLyrics = true))
        router.pressed()
        router.onPager = true
        assertTrue(router.yields(vertical = false, opensLyrics = false))
        assertFalse(router.yields(vertical = true, opensLyrics = true))
        router.pressed()
        router.onLyrics = true
        assertFalse(router.yields(vertical = true, opensLyrics = true))
        assertTrue(router.yields(vertical = true, opensLyrics = false))
        router.pressed()
        router.held = true
        assertTrue(router.yields(vertical = true, opensLyrics = true))
    }

    @Test fun dismissCanCatchThePageWhileItOpens() {
        assertTrue(sourcePlayerDismissStartable(MotionPhase.SHOWN, true))
        assertTrue(sourcePlayerDismissStartable(MotionPhase.MOVING, true))
        assertFalse(sourcePlayerDismissStartable(MotionPhase.MOVING, false))
        assertFalse(sourcePlayerDismissStartable(MotionPhase.DRAGGING, true))
    }

    @Test fun cutoutUsesTheRealOutlineAndIgnoresCurvedEdges() {
        val window = Size(1000f, 2000f)
        val area = Rect(470f, 0f, 530f, 100f)
        val hole = Rect(475f, 45f, 525f, 95f)
        assertEquals(hole, screenCutout(listOf(area), hole, window))
        assertEquals(area, screenCutout(listOf(area), null, window))
        assertNull(screenCutout(listOf(Rect(0f, 0f, 20f, 2000f)), null, window))
    }

    @Test fun cutoutFollowsTheTurnedPage() {
        val hole = Rect(475f, 40f, 525f, 90f)
        val page = Size(2000f, 1000f)
        // 竖屏窗口的顶边，正向横屏在左侧，反向横屏在右侧。
        assertEquals(Rect(40f, 475f, 90f, 525f), pageCutout(hole, 90, page))
        assertEquals(Rect(1910f, 475f, 1960f, 525f), pageCutout(hole, -90, page))
        assertEquals(hole, pageCutout(hole, 0, Size(1000f, 2000f)))
    }

    @Test fun landscapeKeepsBothSidesEqual() {
        assertEquals(MscsRect(80f, 0f, 1920f, 1000f), mscsContentArea(80f, 0f, 30f, 0f, 90, Size(2000f, 1000f)))
        assertEquals(MscsRect(0f, 80f, 1000f, 1970f), mscsContentArea(0f, 80f, 0f, 30f, 0, Size(1000f, 2000f)))
    }

    @Test fun screenReferencesOnlyWorkAtTheTopLevel() {
        assertNotNull(read("""$play,{"id":"a","type":"shape","shape":"rect","relativeTo":"@screen","width":1,"height":1,
            "style":{"corner":"@screen-12"}},{"id":"b","type":"shape","shape":"circle","relativeTo":"@cutout","x":0.5,"y":0.5,
            "widthDp":40,"heightDp":40,"visibleWhen":"@cutout"}"""))
        assertThrows(IllegalArgumentException::class.java) { read("""$play,{"id":"g","type":"group","width":1,"height":1,"elements":[
            {"id":"a","type":"shape","shape":"rect","relativeTo":"@screen","width":1,"height":1}]}""") }
        assertEquals(28f, mscsScreenCorner("@screen-12", mapOf(MSCS_SCREEN to 40f)))
        assertEquals(0f, mscsScreenCorner("@screen-50", mapOf(MSCS_SCREEN to 40f)))
        assertNull(mscsScreenCorner("12", emptyMap()))
    }

    @Test fun clockFormatsAndSignalsImport() {
        assertNotNull(read("""$play,{"id":"c","type":"clock","x":0.5,"y":0.2,"widthDp":200,"heightDp":60},
            {"id":"t","type":"text","text":"{clock:HH:mm:ss} {date:yyyy.MM.dd}","x":0.5,"y":0.3,"widthDp":200,"heightDp":20},
            {"id":"h","type":"shape","shape":"line","x":0.5,"y":0.5,"widthDp":4,"heightDp":60,
             "bind":{"rotate":{"from":"@time.minute","range":[0,360]}}}"""))
        assertThrows(IllegalArgumentException::class.java) {
            read("""$play,{"id":"t","type":"text","text":"{clock:bb}","x":0.5,"y":0.3,"widthDp":200,"heightDp":20}""") }
        assertTrue(mscsTicksSeconds("{clock:HH:mm:ss}"))
        assertFalse(mscsTicksSeconds("{clock:HH'时s'mm} {title}"))
        assertEquals("<HH:mm:ss> {title:x}", fillMscsText("{clock:HH:mm:ss} {title:x}", { "<$it>" }) { null })
    }

    @Test fun clockHandsWrapWithoutGoingNegative() {
        assertEquals(.25f, hostClockTurn(15_000L, 60_000L), .0001f)
        assertEquals(0f, hostClockTurn(60_000L, 60_000L), 0f)
        assertEquals(.75f, hostClockTurn(-15_000L, 60_000L), .0001f)
    }

    @Test fun almostFittingLineCountsAsFitting() {
        assertEquals(200, mscsLineWindow(199.2f, 200))
        assertEquals(150, mscsLineWindow(150f, 200))
    }

    @Test fun marqueeRestoresOffsetAndInterpolatesWindowAcrossTurn() {
        val snapshot = SoftMarqueeTurnSnapshot("长歌名测试标题", offset = 60f, content = 300, window = 180)
        val restored = SoftMarqueeState(keeps = true)
        restored.restore(snapshot)
        restored.resize(text = 240, visible = 220)
        // 字宽缩放 0.8 倍，偏移按同比例延续到 48px，不归零复位。
        assertEquals(48f, restored.offset, .01f)
        // 起始窗口按 180 * (240/300) = 144 折算，随转屏进度连续变到 220。
        assertEquals(144f, softMarqueeTurnWindow(snapshot, 240, 220, 0f), .01f)
        assertEquals(182f, softMarqueeTurnWindow(snapshot, 240, 220, .5f), .01f)
        assertEquals(220f, softMarqueeTurnWindow(snapshot, 240, 220, 1f), .01f)
    }

    @Test fun rapidTrackSwitchWaitsForVisualHandoffBeforeCommitting() = runBlocking {
        val tracks = listOf("a", "b").map { id ->
            MusicTrack(id, MusicSource.LOCAL, id, "歌手", "专辑", 180_000L, 0, 0, id, "")
        }
        val commits = mutableListOf<String>()
        val switch = RapidTrackSwitch(
            scope = this,
            cachedLyrics = { emptyList() },
            neighbor = { _, _, _ -> tracks[1] },
            commit = { target, _ -> commits += target.id },
            direct = { commits += "direct" },
            beginBrowsing = {},
        )
        val cover = Any()
        switch.attachVisual(cover)
        switch.requestTrack(tracks[1], TrackTransitionDirection.NEXT)
        val settling = withTimeout(2_000L) {
            requireNotNull(switch.presentation.first { it?.phase == RapidTrackSwitchPhase.SETTLING })
        }
        assertTrue(commits.isEmpty())
        switch.visualSettled(cover, settling.token)
        withTimeout(2_000L) { switch.presentation.first { it == null } }
        assertEquals(listOf("b"), commits)
        switch.detachVisual(cover)
        switch.cancel()
    }

    @Test
    fun zhClockFormatsAndMinuteCadenceWorkWithoutSecondsTick() {
        assertEquals("十六时四十分", mscsZhFullTime(16, 40))
        assertEquals("十六时整", mscsZhFullTime(16, 0))
        assertEquals("零时零五分", mscsZhFullTime(0, 5))
        assertEquals("二十三时五十九分", mscsZhFullTime(23, 59))
        assertEquals("十六时", mscsZhHourText(16))
        assertEquals("四十分", mscsZhMinuteText(40))
        assertEquals("整", mscsZhMinuteText(0))
        assertEquals("二十三", mscsZhClockHour(23, twelveHour = false))
        assertEquals("三", mscsZhClockHour(15, twelveHour = true))
        assertEquals("十二", mscsZhClockHour(0, twelveHour = true))
        assertEquals("廿三", mscsZhClockHourShort(23))
        assertEquals("正", mscsZhClockMinuteShort(0))
        assertEquals("廿八", mscsZhClockMinuteShort(28))
        assertEquals("卅五", mscsZhClockMinuteShort(35))
        assertEquals("申时", mscsZhShichen(15))
        assertEquals("申", mscsZhShichen(15, short = true))
        assertEquals("子时", mscsZhShichen(23))
        assertEquals("十二月十六日", mscsZhDate(12, 16))
        assertEquals("十二月十六", mscsZhDate(12, 16, withDaySuffix = false))
        assertEquals("星期三", mscsZhWeekday(4))
        assertEquals("周三", mscsZhWeekday(4, short = true))
        // 内置汉字与时辰格式不触发秒级刷屏，且能通过导入格式校验。
        val tmpl = "{clock:zhFull} {clock:zhHourv} {clock:zhMinv} {clock:shichenv} {date:zhDate} {weekday:zhWeekdayShort}"
        assertFalse(mscsTicksSeconds(tmpl))
        validateMscsTimeFormats(tmpl, "clock")
    }

    @Test
    fun marqueeTurnWindowDoesNotClipNonOverflowingText() {
        val fitting = SoftMarqueeTurnSnapshot("短歌名", offset = 0f, content = 120, window = 180)
        assertEquals(220f, softMarqueeTurnWindow(fitting, 130, 220, 0f), .01f)
        assertEquals(220f, softMarqueeTurnWindow(fitting, 130, 220, .5f), .01f)
    }

    @Test
    fun verticalProgressFractionAndLyricProgressWork() {
        assertEquals(0f, mscsVerticalProgressFraction(100f, 100f, inverted = false), .001f)
        assertEquals(1f, mscsVerticalProgressFraction(0f, 100f, inverted = false), .001f)
        assertEquals(.75f, mscsVerticalProgressFraction(25f, 100f, inverted = false), .001f)
        assertEquals(.25f, mscsVerticalProgressFraction(25f, 100f, inverted = true), .001f)
        assertEquals(.5f, mscsCurrentLyricProgress(listOf(1000L, 5000L, 9000L), 3000L, 12000L), .001f)
        assertEquals(0f, mscsCurrentLyricProgress(listOf(1000L, 5000L), 500L, 12000L), .001f)
    }

    @Test
    fun extendedLooseningWordBindAndVerticalProgressImport() {
        val loaded = read(
            """$play,
            {"id":"bar","type":"progress","x":0.04,"y":0.5,"widthDp":24,"height":0.6,"style":{"progress":"vertical","thickness":3,"inverted":false}},
            {"id":"lyr","type":"lyrics","x":0.5,"y":0.5,"width":0.8,"height":0.5,
             "style":{"fontSize":22,"activeFontWeight":700,"playedColor":"#888888","unplayedColor":"#444444","lineHeight":1.6},
             "wordBind":{"y":{"from":"@word.active","range":[0,-4]},"scale":{"from":"@word.active","range":[1,1.05]}}},
            {"id":"vtxt","type":"text","text":"{prevLyric} {clock:zhFull}","x":-0.1,"y":1.1,"widthDp":120,"heightDp":200,
             "blur":64,"style":{"fontSize":200,"lineHeight":2.8,"letterSpacing":6,"vertical":true,"maxLines":40},
             "animate":[{"when":"lyric","property":"opacity","from":0.4,"to":1,"duration":300}],
             "bind":{"scaleX":{"from":"@lyric.progress","range":[0.2,1]}}},
            {"id":"grp","type":"group","x":0.5,"y":0.2,"widthDp":120,"heightDp":60,"style":{"clip":false},
             "elements":[{"id":"dot","type":"shape","shape":"circle","x":0.5,"y":0.5,"widthDp":20,"heightDp":20}]}"""
        )
        assertNotNull(loaded)
        assertThrows(IllegalArgumentException::class.java) {
            read("""$play,{"id":"bad","type":"lyrics","x":0.5,"y":0.5,"width":0.8,"height":0.4,
                "wordBind":{"y":{"from":"@progress","range":[0,-4]}}}""")
        }
    }

    @Test
    fun stageDoesNotTriggerHandoffOrGenerationOnNormalGesturePreview() = runBlocking {
        val stage = MscsTurnStage(this, null)
        val el = MscsRenderElement(MscsElementSpec(
            id = "t", type = "title", anchor = MscsAnchor.CENTER, relativeTo = null,
            x = .5f, y = .5f, dxDp = 0f, dyDp = 0f,
            widthFraction = .8f, heightFraction = null, widthDp = null, heightDp = 32f,
            visibleWhen = null, extras = MscsElementExtras(),
        ), null)
        stage.sync(listOf(el), 0, MscsStageEpoch("phonePortrait", setOf("playing"), preview = false))
        val gen0 = stage.generation
        // 普通进入拖动预览：active 未变且无未完动画，不递增 generation 也不触发 handoff。
        stage.sync(listOf(el), 0, MscsStageEpoch("phonePortrait", setOf("playing"), preview = true))
        assertEquals(gen0, stage.generation)
        assertFalse(stage.handoffActive)
        // 退出预览松手落定：仍不递增 generation。
        stage.sync(listOf(el), 0, MscsStageEpoch("phonePortrait", setOf("playing", "lyrics"), preview = false))
        assertEquals(gen0, stage.generation)
        assertFalse(stage.handoffActive)
        // 若此前在 idle 状态，进入预览瞬间 idle 退出：不递增 generation，但开启 handoffActive 平滑衔接。
        stage.sync(listOf(el), 0, MscsStageEpoch("phonePortrait", setOf("playing", "idle"), preview = false))
        val gen1 = stage.generation
        stage.sync(listOf(el), 0, MscsStageEpoch("phonePortrait", setOf("playing"), preview = true))
        assertEquals(gen1, stage.generation)
        assertTrue(stage.handoffActive)
    }

    @Test
    fun stackedDragUsesClassicCalmCoverTravelWhileLyricsTrackFinger() {
        val spec = MscsDragSpec("lyrics", "up", fraction = .42f, hostDefault = true)
        val travel = MscsTravel(spec, original = false, distance = 300f, density = 1f, stacked = true)
        travel.fit(px = 300f, pageHeightPx = 800f)
        travel.move(150f)
        // 歌词按真实位移 1:1 走到 50%，封面按宿主页同款全屏级行程从容收缩约 19.7%，不再死板猛缩。
        assertEquals(.5f, travel.lyrics, .001f)
        assertEquals(150f / (800f * .95f), travel.progress, .001f)
        assertTrue(travel.progress < travel.lyrics)
    }

    @Test
    fun rapidTrackSwitchDoesNotDeadlockWhenLyricsSettlementMisses() = runBlocking {
        val tracks = listOf("a", "b").map { id ->
            MusicTrack(id, MusicSource.LOCAL, id, "歌手", "专辑", 180_000L, 0, 0, id, "")
        }
        val commits = mutableListOf<String>()
        val switch = RapidTrackSwitch(
            scope = this,
            cachedLyrics = { emptyList() },
            neighbor = { _, _, _ -> tracks[1] },
            commit = { target, _ -> commits += target.id },
            direct = { commits += "direct" },
            beginBrowsing = {},
            waitForSingleLyrics = { true },
        )
        val lyricsOwner = Any()
        switch.attachLyrics(lyricsOwner)
        switch.request(next = true)
        // 模拟严重掉帧未触发 lyricsSettled，仍应在超时兜底内提交目标曲目且退出 SETTLING，不永久锁死。
        withTimeout(2_500L) { switch.presentation.first { it == null } }
        assertEquals(listOf("b"), commits)
        switch.detachLyrics(lyricsOwner)
        switch.cancel()
    }
}
