package com.musicone.stats

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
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
internal fun StatTab(label: String,active: Boolean,modifier: Modifier = Modifier,select: ()->Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (active) scheme.onSurface else scheme.surface,musicMotion(210))
    val fg by animateColorAsState(if (active) scheme.surface else scheme.onSurfaceVariant,musicMotion(210))
    Box(modifier.heightIn(min=44.dp).clip(CircleShape).selectable(active,role=Role.Tab,onClick=select)
        .padding(vertical=4.dp).background(bg,CircleShape).padding(horizontal=10.dp,vertical=7.dp),contentAlignment=Alignment.Center) {
        Text(label,color=fg,fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium,maxLines=1)
    }
}

@Composable
internal fun StatSection(title: String, content: @Composable ()->Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant,thickness=1.dp)
        Text(title,fontSize=18.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(top=19.dp,bottom=4.dp))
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
                Text(formatListeningDuration(summary.playedMs),fontWeight=FontWeight.Bold,
                    fontSize=if (summary.playedMs >= 360000000) 27.sp else 32.sp,lineHeight=39.sp,letterSpacing=(-1).sp)
                Text("听了 ${summary.listeningDays} 天　·　最长连续 ${summary.longestStreak} 天",color=muted,fontSize=13.sp)
            }
            ListeningDots(summary.trend,Modifier.widthIn(max=124.dp).fillMaxWidth(.28f).height(85.dp))
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("播放次数" to summary.plays,"歌曲" to summary.tracks,"歌手" to summary.artists).forEach { (k,v) ->
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(v.toString(),fontSize=22.sp,fontWeight=FontWeight.SemiBold)
                    Text(k,color=muted,fontSize=13.sp)
                }
            }
        }
    }
}

@Composable
internal fun ListeningDots(points: List<ListeningPoint>,modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    val cells = points.takeLast(42)
    val columns = if (points.firstOrNull()?.label?.contains('-') == true) 4 else 7
    val rows = maxOf(1,(cells.size+columns-1)/columns)
    val max = cells.maxOfOrNull { it.playedMs }?.coerceAtLeast(1) ?: 1L
    Canvas(modifier) {
        val step = minOf(size.width/columns,size.height/rows,24.dp.toPx())
        for (i in 0 until rows*columns) {
            val value = cells.getOrNull(i)?.playedMs ?: 0L
            val alpha = if (value==0L) .1f else (.4f+.6f*value/max).unit()
            drawCircle(ink.copy(alpha=alpha),step*.32f,Offset(size.width-(columns-i%columns-.5f)*step,
                size.height/2+(i/columns-(rows-1)*.5f)*step))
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
