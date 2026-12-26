package com.musicone.stats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.musicone.ExperiencePreferences
import kotlin.math.*

@Composable
internal fun StoryScreen(
    recap: PreparedRecap? = null,
    birthday: BirthdayStory? = null,
    newYear: Int? = null,
    launchStartMs: Float = 0f,
    onPlayTrack: ((com.musicone.MusicTrack) -> Unit)? = null,
    onClose: () -> Unit,
) {
    val year = recap?.data?.kind == ListeningRecapKind.YEAR
    val note = rememberSaveable { if (recap==null) "" else chooseNote(year) }
    val wish = rememberSaveable { if (newYear==null) "" else newYearWishes.random() }
    val greeting = remember(newYear) { newYear?.let { NewYearStory(it,wish) } }
    val book = remember(recap,greeting) { recap?.let { RecapBook(it,note,greeting) } }
    val scenes = book?.scenes ?: if (birthday!=null) listOf(Scene.CAKE,Scene.WISH)
        else if (greeting!=null) listOf(Scene.NEW_YEAR) else introScenes
    var index by rememberSaveable { mutableIntStateOf(0) }
    var category by rememberSaveable { mutableIntStateOf(0) }
    var birthdayTrackPlaying by remember(birthday) { mutableStateOf(false) }
    val choices = rememberSaveable { mutableStateOf(IntArray(Scene.entries.size) { book?.initial(Scene.entries[it]) ?: 0 }) }
    fun choose(i: Int) { choices.value = choices.value.copyOf().also { it[scenes[index].ordinal]=i } }
    fun playBirthdayTrack() {
        val track = birthday?.track ?: return
        val play = onPlayTrack ?: return
        play(track)
        birthdayTrackPlaying = true
    }
    fun page(scene: Scene): Slide {
        val i = choices.value[scene.ordinal]
        val base = book?.slide(scene,i,category) ?: birthday?.slide(scene) ?: greeting?.slide(scene,annual=false) ?: intro(scene,i)
        if (scene == Scene.WISH && birthday?.track != null) {
            val actionLabel = when {
                onPlayTrack == null -> ""
                birthdayTrackPlaying -> "♪ 正在播放"
                else -> base.action
            }
            return base.copy(action = actionLabel)
        }
        return base
    }
    val target = remember(index,category,choices.value,book,birthday,greeting,birthdayTrackPlaying,onPlayTrack) { page(scenes[index]) }
    val motion = remember { StoryMotion(target, launchStartMs).apply {
        if (index>0) { left=target; right=target; t=1f; ms=995f }
    } }
    val reduce = ExperiencePreferences.options.reduceMotion
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val ink = remember(dark,recap,birthday) { StoryInk(dark,recap,birthday?.bitmap) }
    val renderer = remember(ink) {
        StoryRenderer(ink,Scene.CALENDAR.takeIf { it in scenes }?.let(::page),Scene.SHARE.takeIf { it in scenes }?.let(::page),
            Scene.NEW_YEAR.takeIf { it in scenes }?.let(::page))
    }
    LaunchedEffect(target,reduce) {
        ink.beginTransition()
        motion.go(target,reduce)
    }
    val fg = Color(ink.fg)
    fun previous() { if (index > 0) index-- }
    fun next() { if (index < scenes.lastIndex) index++ else onClose() }
    BackHandler { if (index > 0) previous() else onClose() }
    val ready by remember { derivedStateOf { motion.ms >= 995f } }
    val drag by rememberUpdatedState<(Float)->Unit> { if (ready) { if (it < 0) next() else previous() } }
    Box(Modifier.fillMaxSize().background(Color(ink.bg)).pointerInput(Unit) {
        var dx=0f
        detectHorizontalDragGestures(onDragStart={ dx=0f },onDragEnd={ if (abs(dx)>48.dp.toPx()) drag(dx) }) { _,x -> dx+=x }
    }.windowInsetsPadding(WindowInsets.safeDrawing)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth > maxHeight*1.1f
            val size = if (wide) minOf(maxWidth*.35f,maxHeight*.59f,560.dp) else minOf(maxWidth*.76f,maxHeight*.35f,560.dp)
            val cx = maxWidth*(if (wide) .29f else .5f)
            val cy = maxHeight*(if (wide) .46f else .306f)
            val copyWidth = maxWidth*(if (wide) .49f else .94f)
            val copyHeight = if (wide) maxHeight-112.dp else maxHeight*.52f-78.dp
            val copyY = if (wide) maxHeight*.46f else maxHeight*.48f+copyHeight/2
            val brandSize = minOf(maxWidth,maxHeight).value.times(.1f).coerceIn(36f,90f)
            // 启动 M 对齐全屏几何中心，避免状态栏与导航栏高度不等导致与启动动画交接时轻微跳动。
            val safeInsets = WindowInsets.safeDrawing.asPaddingValues()
            val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
            val screenCenterX = (maxWidth + safeInsets.calculateRightPadding(layoutDirection) - safeInsets.calculateLeftPadding(layoutDirection)) / 2
            val screenCenterY = (maxHeight + safeInsets.calculateBottomPadding() - safeInsets.calculateTopPadding()) / 2
            ink.dp = 300f/size.value
            ink.sx = (screenCenterX-cx).value*ink.dp
            ink.sy = (screenCenterY-cy).value*ink.dp
            ink.brandX = ink.sx-brandSize*2.13f*ink.dp
            ink.brandY = ink.sy
            Canvas(Modifier.fillMaxSize()) {
                val canvas = drawContext.canvas.nativeCanvas
                canvas.save()
                canvas.translate(cx.toPx(),cy.toPx())
                val scale = 1.dp.toPx()/ink.dp
                canvas.scale(scale,scale)
                ink.c=canvas
                if (motion.ms < 995f) ink.launch(motion.ms)
                else renderer.render(motion.left,motion.right,motion.t)
                canvas.restore()
            }
            val l = motion.left
            val r = motion.right
            val same = l.scene == r.scene
            val entering = l.scene == Scene.MARK
            fun progress() = if (!ready) 0f else motion.t
            @Composable fun copy(s: Slide, incoming: Boolean) {
                if (s.scene == Scene.MARK) return
                val brand = s.scene == Scene.BRAND
                val w = if (brand) maxWidth else copyWidth
                val h = if (brand) 158.dp else copyHeight.coerceAtLeast(64.dp)
                val centerX = if (brand) maxWidth/2 else maxWidth*(if (wide) .71f else .5f)
                val centerY = if (brand) maxHeight/2+22.dp else copyY
                val active = s==target && ready
                val mod = Modifier.offset(centerX-w/2,centerY-h/2).size(w,h).graphicsLayer {
                    val p = progress()
                    val delay = if (entering && s.scene==Scene.NEW_YEAR) .62f else if (entering && s.scene==Scene.CALENDAR) .32f else if (entering) .15f else .16f
                    val f = if (incoming) glide((p-delay)/(if (delay>.5f) .34f else .6f)) else 1-smooth(p/.35f)
                    alpha = f
                    translationY = (if (incoming) 1 else -1)*16.dp.toPx()*(1-f)
                }.then(if (active) Modifier else Modifier.clearAndSetSemantics {})
                StoryCopy(mod,s,ink,brandSize,active, { if (incoming) glide((progress()-.15f)/.68f) else 1f },{ value ->
                    if (s.scene==Scene.RANK) { category=value; choose(0) } else choose(value)
                }) {
                    when (s.scene) {
                        Scene.MIO -> choose((choices.value[s.scene.ordinal]+1)%prompts.size)
                        Scene.RANK -> choose(if (s.offset==0) 5 else 0)
                        Scene.WISH -> playBirthdayTrack()
                        else -> choose(1-s.selected)
                    }
                }
            }
            val atStart by remember { derivedStateOf { motion.t == 0f } }
            val atEnd by remember { derivedStateOf { motion.t == 1f } }
            if ((!same || l!=r) && !atEnd) copy(l,false)
            if (!atStart) copy(r,true)
            if (ready) {
                Box(Modifier.offset(cx-size/2,cy-size/2).size(size)) {
                    StoryTargets(target, ::choose, onPlayTrack?.takeIf { target.scene == Scene.WISH && birthday?.track != null }?.let { { playBirthdayTrack() } })
                }
                TextButton(onClick=onClose,modifier=Modifier.align(Alignment.TopEnd).padding(end=10.dp)) {
                    Text(if (book==null && birthday==null && greeting==null) "跳过" else "关闭",color=fg.copy(alpha=.65f))
                }
                Row(Modifier.align(Alignment.BottomCenter).widthIn(max=860.dp).fillMaxWidth().padding(horizontal=18.dp,vertical=12.dp)
                    .graphicsLayer { alpha = if (entering) glide(if (r.scene==Scene.NEW_YEAR) (progress()-.62f)/.34f else progress()/.55f) else 1f }, verticalAlignment=Alignment.CenterVertically) {
                    // 单独的新年祝福只有一页，不画页码。
                    if (scenes.size==1) Spacer(Modifier.weight(1f)) else {
                    Text((index+1).toString().padStart(2,'0'),color=fg,fontSize=12.sp)
                    Box(Modifier.padding(horizontal=8.dp).weight(1f).height(2.dp).background(Color(ink.pale))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth((index+1f)/scenes.size).background(fg))
                    }
                    Text(scenes.size.toString().padStart(2,'0'),color=fg,fontSize=12.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    if (index>0) TextButton(onClick=::previous,contentPadding=PaddingValues(0.dp),modifier=Modifier.width(44.dp).semantics { contentDescription="上一页" }) {
                        Text("←",fontSize=20.sp,color=fg)
                    }
                    Button(onClick=::next,colors=ButtonDefaults.buttonColors(containerColor=fg,contentColor=Color(ink.bg)),
                        contentPadding=PaddingValues(horizontal=17.dp,vertical=12.dp)) {
                        val label = when (target.scene) {
                            Scene.CALENDAR -> "翻开回顾"
                            Scene.WALL -> "查看总结"
                            else -> target.next
                        }
                        Text("$label　→",fontSize=14.sp,maxLines=1)
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryTargets(s: Slide, choose: (Int) -> Unit, onPlayBirthday: (() -> Unit)? = null) {
    when (s.scene) {
        Scene.WISH -> if (onPlayBirthday != null) {
            Box(Modifier.fillMaxSize().semantics { contentDescription = "播放推荐歌曲" }.clickable(onClick = onPlayBirthday))
        }
        Scene.TREND -> Row(Modifier.fillMaxSize()) {
            s.values.forEachIndexed { i,v ->
                Box(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription="${i+1}${if (s.values.size==12) "月" else "日"}，${v/60000} 分钟" }
                    .clickable { choose(i) })
            }
        }
        Scene.ALBUMS, Scene.ENDS, Scene.WALL, Scene.RANK -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val u = maxWidth/300
            s.frames().forEachIndexed { i,v ->
                val rank = s.scene==Scene.RANK
                val w = if (rank) maxWidth else u*v.size
                val h = u*(if (rank) 53f else v.size)
                Box(Modifier.offset(if (rank) 0.dp else u*(150+v.x)-w/2,u*(150+v.y)-h/2).size(w,h)
                    .semantics { contentDescription=v.tile.title.ifBlank { "封面 ${i+1}" } }
                    .clickable { choose(s.offset+i) })
            }
        }
        else -> Unit
    }
}
