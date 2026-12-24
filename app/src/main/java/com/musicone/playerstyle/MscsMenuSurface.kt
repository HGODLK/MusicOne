package com.musicone.playerstyle

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.musicone.*
import com.musicone.playerpage.lyricsDataOrNull
import com.musicone.sourceintegration.collectPlaybackState
import kotlin.math.*

@Composable
private fun Label(text: String, color: Color, size: Int = 14, modifier: Modifier = Modifier,
    center: Boolean = false, bold: Boolean = false, lines: Int = 1) {
    Text(text, modifier, color, fontSize = size.sp, lineHeight = (size + 3).sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = if (center) TextAlign.Center else TextAlign.Start)
}

@Composable
private fun MscsMenuHeader(title: String, spec: MscsViewportSpec, playing: Boolean) {
    Box(Modifier.fillMaxWidth().height(27.dp).background(Brush.verticalGradient(
        listOf(lerp(spec.paper, Color.White, .42f), lerp(spec.paper, spec.ink, .23f))))
        .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Label(title, spec.ink, 14, Modifier.fillMaxWidth(.76f), center = true, bold = true)
        if (playing) Label("▶", spec.accent, 11, Modifier.align(Alignment.CenterStart))
        Label("♪", spec.ink, 13, Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun MenuCover(row: MscsMenuRow, modifier: Modifier) {
    val track = row.track
    RemoteArtwork(row.cover, track?.artworkStart ?: 0xffb1c4db, track?.artworkEnd ?: 0xff536c8f,
        row.label.take(1), modifier, 22.sp, RoundedCornerShape(2.dp), Alignment.Center, maxSide = 384)
}

/** 按视口比例摆放一块区域；中心坐标与宽高都以父容器为 1。 */
internal fun Modifier.mscsPane(rect: MscsPaneRect): Modifier = layout { measurable, bounds ->
    val w = (bounds.maxWidth * rect.width).roundToInt().coerceAtLeast(1)
    val h = (bounds.maxHeight * rect.height).roundToInt().coerceAtLeast(1)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(bounds.maxWidth, bounds.maxHeight) {
        placeable.place((bounds.maxWidth * rect.x - w / 2f).roundToInt(), (bounds.maxHeight * rect.y - h / 2f).roundToInt())
    }
}

@Composable
internal fun MscsMenuSurface(spec: MscsViewportSpec, config: MscsMenuPage, frame: MscsMenuFrame,
    content: MscsMenuRows, env: MscsEnvironment, depth: Int, select: (Int) -> Unit) {
    val rows = content.rows
    val index = frame.cursor.coerceIn(0, rows.lastIndex.coerceAtLeast(0))
    val selected = rows.getOrNull(index)
    val list: @Composable (Modifier) -> Unit = { modifier ->
        when {
            selected == null -> Box(modifier.clickable { select(0) }, contentAlignment = Alignment.Center) {
                Label(content.message, spec.ink, 13)
            }
            config.flow && frame.key == null -> MscsCoverBrowser(rows, index, config.list, modifier, select)
            else -> MscsMenuRowsList(spec, frame, rows, index, env, modifier, select)
        }
    }
    val preview: @Composable (Modifier) -> Unit = { modifier ->
        if (selected != null) config.preview?.let { MscsMenuPreviewPane(spec, it, selected, rows.size, index, depth, env, modifier) }
    }
    val swallow = Modifier.pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
    }
    if (config.placed) {
        // 区域版式：列表与预览按作品给出的比例落位，没写的一块沿用默认位置。
        BoxWithConstraints(Modifier.fillMaxSize().background(spec.paper).then(swallow)) {
            val top = if (config.header) (27.dp / maxHeight).coerceIn(0f, 1f) else 0f
            val side = if (config.preview == null || config.flow) 0f else .43f
            val listRect = config.list.rect ?: MscsPaneRect((1f - side) / 2f, (1f + top) / 2f, 1f - side, 1f - top)
            list(Modifier.mscsPane(listRect))
            config.preview?.let { pane ->
                preview(Modifier.mscsPane(pane.rect ?: MscsPaneRect(1f - side / 2f, (1f + top) / 2f, side, 1f - top)))
            }
            if (config.header) Box(Modifier.align(Alignment.TopCenter)) { MscsMenuHeader(content.title, spec, "playing" in env.active) }
        }
        return
    }
    Column(Modifier.fillMaxSize().background(spec.paper).then(swallow)) {
        if (config.header) MscsMenuHeader(content.title, spec, "playing" in env.active)
        if (selected == null || config.flow && frame.key == null) list(Modifier.fillMaxSize())
        else Row(Modifier.fillMaxSize()) {
            list(Modifier.weight(1f).fillMaxHeight())
            preview(Modifier.fillMaxWidth(.43f).fillMaxHeight())
        }
    }
}

@Composable
private fun MscsMenuRowsList(spec: MscsViewportSpec, frame: MscsMenuFrame, rows: List<MscsMenuRow>, index: Int,
    env: MscsEnvironment, modifier: Modifier, select: (Int) -> Unit) {
    BoxWithConstraints(modifier) {
        val visible = max(1, (maxHeight / spec.rowHeight.dp).toInt())
        val first = frame.first.coerceIn(max(0, index - visible + 1), index).coerceAtMost(max(0, rows.size - visible))
        SideEffect { frame.first = first }
        val rowHeight = maxHeight / visible
        Column(Modifier.fillMaxSize()) {
            for (i in first until min(rows.size, first + visible)) {
                val row = rows[i]
                val active = i == index
                val color = if (active) spec.selectedInk else spec.ink
                val line = Modifier.fillMaxWidth().height(rowHeight)
                Row((if (active) line.background(Brush.verticalGradient(listOf(
                    lerp(spec.accent, Color.White, .24f), spec.accent, lerp(spec.accent, Color.Black, .15f))))
                    else line).clickable { select(i) }.padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(row.label, color, 14, Modifier.weight(1f), bold = active)
                    if (row.key != null || row.action.startsWith("push:")) Label("›", color, 20, bold = true)
                    if (row.track != null && row.track.id == env.trackKey) Label("♪", color, 12)
                }
            }
        }
        if (rows.size > visible) {
            val h = maxHeight * (visible.toFloat() / rows.size).coerceAtLeast(.06f)
            Box(Modifier.align(Alignment.TopEnd).offset(y = (maxHeight - h) * first / (rows.size - visible))
                .width(3.dp).height(h).background(spec.ink.copy(alpha = .35f)))
        }
    }
}

@Composable
private fun MscsMenuPreviewPane(spec: MscsViewportSpec, pane: MscsMenuPreview, selected: MscsMenuRow, count: Int,
    index: Int, depth: Int, env: MscsEnvironment, modifier: Modifier) {
    // 订阅播放状态，切歌后预览里的封面和歌名随之刷新。
    val current by env.playback.collectPlaybackState { it.currentTrack }
    val row = if (selected.cover == null && selected.track == null && selected.key == null)
        selected.copy(cover = current?.artworkUrl) else selected
    BoxWithConstraints(modifier.clipToBounds()
        .background(Brush.horizontalGradient(listOf(lerp(spec.paper, spec.ink, .16f), spec.paper)))) {
        // 图片单独占位，说明换行和字体回退都不能推动封面。
        val caption = with(androidx.compose.ui.platform.LocalDensity.current) { 43.sp.toDp() }
        val side = minOf(maxWidth * .77f, maxHeight * .57f,
            (maxHeight - caption - 16.dp).coerceAtLeast(maxHeight * .28f))
        val top = ((maxHeight - side - caption - 8.dp) / 2).coerceAtLeast(4.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = 4.dp).padding(top = if (pane.cover) top else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            // 不画封面时给共享封面留出上方空间。
            if (!pane.cover) Spacer(Modifier.fillMaxHeight(.59f))
            else MenuCover(row, Modifier.size(side).graphicsLayer {
                rotationY = pane.tilt
                cameraDistance = 14 * density
                shadowElevation = 4.dp.toPx()
            })
            Spacer(Modifier.height(8.dp))
            Label(row.label, spec.ink, 12, center = true, bold = true)
            Label(row.detail.replace("{title}", current?.title.orEmpty()).replace("{artist}", current?.artists.orEmpty())
                .ifBlank { "$depth  /  ${index + 1} · $count" }, spec.ink.copy(alpha = .7f), 11, center = true, lines = 2)
        }
    }
}

internal fun coverFlowWindow(center: Int, target: Int, count: Int): Set<Int> = buildSet {
    for (offset in listOf(0, -1, 1)) if (target + offset in 0 until count) add(target + offset)
    for (i in max(0, center - 3)..min(count - 1, center + 3)) add(i)
}

@Composable
private fun MscsCoverBrowser(rows: List<MscsMenuRow>, index: Int, style: MscsMenuList, modifier: Modifier, select: (Int) -> Unit) {
    val center by animateFloatAsState(index.toFloat(), musicMotion(230), label = "封面浏览")
    BoxWithConstraints(modifier.background(style.background ?: Color(0xff101114)).clipToBounds()) {
        val side = minOf(maxHeight * .68f, maxWidth * .46f)
        val position = center.coerceIn(0f, rows.lastIndex.toFloat())
        val at = position.roundToInt()
        val window = remember(at, index, rows.size) { coverFlowWindow(at, index, rows.size) }
        // 优先准备滚轮目标。专辑跨过可见边界时沿用同一张图，避免复用位置造成串图。
        for (i in window) {
            val row = rows[i]
            key(row.key ?: i, row.cover) {
                val bitmap by rememberArtworkBitmap(row.cover, maxSide = 384)
                if (abs(i - at) <= 3) {
                    val delta = i - position
                    val tilt = delta.coerceIn(-1f, 1f)
                    val card = Modifier.align(Alignment.Center).offset(y = (-12).dp).size(side)
                        .zIndex(-abs(delta)).graphicsLayer {
                            translationX = size.width * (.59f * tilt + style.spacing * delta)
                            rotationY = -tilt * style.tilt
                            cameraDistance = 12f * density
                            scaleX = 1f - abs(tilt) * style.shrink
                            scaleY = scaleX
                        }.clickable { select(i) }
                    // 冷缓存时用暗色唱片占位，原图就绪后直接绘制，不经过亮色占位或交叉淡化。
                    ArtworkBitmapOrPlaceholder(bitmap, 0xff292c31, 0xff1c1e23, "♪", card,
                        22.sp, RoundedCornerShape(2.dp), Alignment.Center)
                }
            }
        }
        Label(rows[at].label, Color.White, 13, Modifier.align(Alignment.BottomCenter)
            .padding(horizontal = 10.dp, vertical = 5.dp), center = true, bold = true)
    }
}

@Composable
internal fun MscsDisplayMode(spec: MscsViewportSpec, env: MscsEnvironment) {
    val nav = env.runtime.navigation
    if (nav.mode == "lyrics") {
        val lyrics = env.context.lyricsDataOrNull()
        val lines = lyrics?.lines.orEmpty()
        val times = remember(lines) { lines.map { it.timeMs } }
        val line by remember(times, env, lyrics?.lineLeadMs) { derivedStateOf {
            mscsLyricIndex(times, env.signals.timeline.value.positionMs + (lyrics?.lineLeadMs ?: 0L)).coerceAtLeast(0)
        } }
        Column(Modifier.fillMaxSize().background(spec.paper).clickable { nav.playing() }) {
            MscsMenuHeader("歌词", spec, "playing" in env.active)
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (lines.isEmpty()) Label("暂无歌词", spec.ink)
                else for (i in line-2..line+2) Label(lines.getOrNull(i)?.text.orEmpty(),
                    if (i == line) spec.accent else spec.ink.copy(alpha = .65f), if (i == line) 16 else 13,
                    Modifier.padding(vertical = 4.dp), center = true, bold = i == line, lines = if (i == line) 2 else 1)
            }
        }
    } else {
        val volume = nav.mode == "volume"
        val fraction = if (volume) {
            nav.touches
            env.playback.mediaVolume.level().fraction
        } else env.signals.timeline.value.let { (nav.seekTarget ?: it.positionMs).toFloat() / it.durationMs.coerceAtLeast(1L) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.30f).background(spec.paper).padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.Center) {
                Label(if (volume) "音量   ${(fraction * 100).roundToInt()}%" else "定位   " +
                    formatDuration(nav.seekTarget ?: env.signals.timeline.value.positionMs), spec.ink, 12, bold = true)
                Spacer(Modifier.height(5.dp))
                Box(Modifier.fillMaxWidth().height(9.dp).background(spec.ink.copy(alpha = .15f))) {
                    Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(spec.accent))
                }
            }
        }
    }
}
