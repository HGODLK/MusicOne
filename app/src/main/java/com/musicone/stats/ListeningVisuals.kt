package com.musicone.stats

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.musicone.musicMotion
import com.musicone.rememberArtworkBitmap

/** 统计与回顾共用黑白底，封面保留原色。只在统计页内覆盖主题。 */
@Composable
internal fun ListeningTheme(content: @Composable () -> Unit) {
    val source = MaterialTheme.colorScheme
    val dark = source.background.luminance() < .4f
    val paper = if (dark) Color(0xff141414) else Color.White
    val ink = if (dark) Color(0xfff5f5f5) else Color(0xff191919)
    val muted = lerp(ink,paper,.37f)
    val fill = lerp(ink,paper,.945f)
    MaterialTheme(colorScheme = source.copy(primary=ink,onPrimary=paper,background=paper,onBackground=ink,
        surface=paper,onSurface=ink,surfaceTint=paper,onSurfaceVariant=muted,surfaceVariant=fill,
        secondary=ink,onSecondary=paper,surfaceContainerHighest=lerp(ink,paper,.8f),
        surfaceContainerHigh=fill,outline=lerp(ink,paper,.68f),outlineVariant=lerp(ink,paper,.85f)),content=content)
}

@Composable
internal fun StatSection(title: String, content: @Composable ()->Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant,thickness=1.dp)
        StatValue(title,Modifier.padding(top=19.dp,bottom=4.dp)) { Text(it,fontSize=18.sp,fontWeight=FontWeight.SemiBold) }
        content()
    }
}

@Composable
internal fun ListeningOverview(summary: ListeningSummary) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(22.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                Text("收听时长",color=muted,fontSize=13.sp)
                StatValue(summary.playedMs,key=::formatListeningDuration) {
                    Text(formatListeningDuration(it),fontWeight=FontWeight.Bold,
                        fontSize=if (it >= 360000000) 27.sp else 32.sp,lineHeight=39.sp,letterSpacing=(-1).sp)
                }
                StatValue("听了 ${summary.listeningDays} 天　·　最长连续 ${summary.longestStreak} 天") { Text(it,color=muted,fontSize=13.sp) }
            }
            ListeningDots(summary.trend,Modifier.widthIn(max=124.dp).fillMaxWidth(.28f).height(85.dp))
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("播放次数" to summary.plays,"歌曲" to summary.tracks,"歌手" to summary.artists).forEach { (k,v) ->
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    StatValue(v) { Text(it.toString(),fontSize=22.sp,fontWeight=FontWeight.SemiBold) }
                    Text(k,color=muted,fontSize=13.sp)
                }
            }
        }
    }
}

private data class DotSet(val columns: Int,val rows: Int,val levels: List<Float>)

/** 点阵：格数不变时逐点变深浅，格数变了则旧点缩小退场、新点放大进来。 */
@Composable
internal fun ListeningDots(points: List<ListeningPoint>,modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    val dots = remember(points) {
        val cells = points.takeLast(42)
        val columns = if (points.firstOrNull()?.label?.contains('-') == true) 4 else 7
        val rows = maxOf(1,(cells.size+columns-1)/columns)
        val max = cells.maxOfOrNull { it.playedMs }?.coerceAtLeast(1) ?: 1L
        DotSet(columns,rows,List(rows*columns) { i ->
            val value = cells.getOrNull(i)?.playedMs ?: 0L
            if (value==0L) .1f else (.4f+.6f*value/max).unit()
        })
    }
    AnimatedContent(dots,modifier,contentKey={ it.columns to it.rows },transitionSpec={
        (if (initialState.columns==targetState.columns && initialState.rows==targetState.rows) EnterTransition.None togetherWith ExitTransition.None
        else fadeIn(musicMotion(200,60)) togetherWith fadeOut(musicMotion(160))) using null
    },label="点阵换组") { set ->
        val scale = transition.animateFloat({ musicMotion(STAT_MOTION_MS) },label="点阵缩放") { if (it==EnterExitState.Visible) 1f else .4f }
        val levels = rememberStatMorph(set.levels,set.levels)
        Canvas(Modifier.fillMaxSize()) {
            val step = minOf(size.width/set.columns,size.height/set.rows,24.dp.toPx())
            for (i in set.levels.indices) drawCircle(ink.copy(alpha=levels[i]),step*.32f*scale.value,
                Offset(size.width-(set.columns-i%set.columns-.5f)*step,size.height/2+(i/set.columns-(set.rows-1)*.5f)*step))
        }
    }
}

@Composable
internal fun RankArtwork(item: ListeningRank,artist: Boolean) {
    val bitmap by rememberArtworkBitmap(item.artworkUrl,maxSide=144)
    Box(Modifier.padding(end=12.dp).size(42.dp).clip(if (artist) CircleShape else RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center) {
        val cover = bitmap
        if (cover == null) Text(item.title.take(1),fontWeight=FontWeight.SemiBold)
        else Image(cover.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}
