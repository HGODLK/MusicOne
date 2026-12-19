package com.musicone.stats

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*

@Composable
internal fun StoryCopy(mod: Modifier,s: Slide,ink: StoryInk,brandSize: Float,active: Boolean,reveal: () -> Float,pick: (Int)->Unit,action: ()->Unit) {
    val fg = Color(ink.fg)
    val subtle = fg.copy(alpha=.68f)
    val tone = if (s.scene in introScenes) Color(ink.blue) else Color(ink.tone(s))
    BoxWithConstraints(mod,contentAlignment=Alignment.Center) {
        val compact = maxHeight < 235.dp
        val gap = if (compact) 6.dp else 12.dp
        val brand = s.scene==Scene.BRAND
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState(),enabled=active),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(gap)) {
            if (s.label.isNotBlank()) Text(s.label,fontSize=12.sp,lineHeight=17.sp,fontWeight=FontWeight.SemiBold,
                color=tone,textAlign=TextAlign.Center,letterSpacing=.7.sp)
            val titleSize = if (brand) brandSize else if (compact || s.scene==Scene.SUMMARY) 24f else 29f
            Text(s.title,modifier=if (!brand) Modifier else Modifier.drawWithContent {
                clipRect(right=size.width*reveal()) { this@drawWithContent.drawContent() }
            },color=fg,fontWeight=FontWeight.Bold,fontSize=titleSize.sp,lineHeight=(titleSize*1.18f).sp,
                letterSpacing=(-titleSize*(if (brand) .065f else .025f)).sp,textAlign=TextAlign.Center,
                maxLines=if (compact) 1 else 2,overflow=TextOverflow.Ellipsis)
            if (s.body.isNotBlank()) Text(s.body,color=subtle,fontSize=14.sp,lineHeight=(if (compact) 20 else 24).sp,
                textAlign=TextAlign.Center,maxLines=3,overflow=TextOverflow.Ellipsis)
            if (s.figures.isNotEmpty()) Row(Modifier.widthIn(max=440.dp).fillMaxWidth(.9f),
                horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for ((label,value) in s.figures) Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(value,maxLines=1,overflow=TextOverflow.Ellipsis,color=fg,fontSize=16.sp,fontWeight=FontWeight.Bold)
                    Text(label,color=subtle,fontSize=12.sp)
                }
            }
            if (s.tabs.isNotEmpty()) {
                val scroll = rememberScrollState()
                LaunchedEffect(s.selected,s.category) {
                    val i = if (s.scene==Scene.RANK) s.category else s.selected
                    scroll.scrollTo(scroll.maxValue*i/(s.tabs.size-1).coerceAtLeast(1))
                }
                Row(Modifier.horizontalScroll(scroll,enabled=active)) {
                    s.tabs.forEachIndexed { i,label ->
                        val selected = i==if (s.scene==Scene.RANK) s.category else s.selected
                        TextButton(onClick={pick(i)},enabled=active,contentPadding=PaddingValues(horizontal=11.dp)) {
                            Text(label,color=if (selected) tone else subtle,fontSize=14.sp,fontWeight=if (selected) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
            if (s.action.isNotEmpty()) TextButton(onClick=action,enabled=active) {
                Text(s.action,color=tone,fontSize=14.sp,textAlign=TextAlign.Center)
            }
        }
    }
}
