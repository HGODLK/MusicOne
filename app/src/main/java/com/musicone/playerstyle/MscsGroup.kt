package com.musicone.playerstyle
import com.musicone.playerpage.*

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.musicone.LocalPhonePlayerRotation
import com.musicone.LocalPhonePlayerTurn
import com.musicone.MusicTrack
import com.musicone.QueueSourceStatus
import com.musicone.queueSourceStatus
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.sourceintegration.HostElementTrack
import com.musicone.sourceintegration.LocalHostElementStyle
import com.musicone.sourceintegration.LocalHostElementTrack
import com.musicone.sourceintegration.collectPlaybackState

internal val LocalMscsItemSignals = compositionLocalOf<((String) -> Float?)?> { null }

/** 分组：子元素以分组的框为坐标，跟着分组一起移动、旋转和显隐；封面等联动元素放进来后不参与飞行。 */
@Composable
internal fun MscsGroup(children: List<MscsElementSpec>, ink: Color, env: MscsEnvironment,
    components: PlayerPageComponents, epoch: MscsStageEpoch?, modifier: Modifier, clipContent: Boolean = true) {
    val scope = rememberCoroutineScope()
    val stage = remember { MscsTurnStage(scope, null) }
    val rotation = LocalPhonePlayerRotation.current
    val elements = remember(children) { children.map { MscsRenderElement(it, null) } }
    stage.sync(elements, rotation, epoch)
    val style = LocalHostElementStyle.current
    val shape = mscsOutline("group", MscsElementExtras.None, style)
    val plate = style.background?.let { Modifier.background(it, shape) } ?: Modifier
    val clipped = if (!clipContent || shape == RectangleShape) Modifier else Modifier.clip(shape)
    val outerHand = LocalMscsHandBox.current
    Box(modifier.fillMaxSize().then(plate).then(clipped)) {
        val input = remember(env.context, components, ink, env) { MscsCanvasInput(env.context, components, ink, env) }
        MscsElementCanvas(stage, rotation, input, nested = true, outerHand = outerHand)
    }
}

/** 页内队列要显示的歌：从当前这首或下一首开始。 */
internal fun mscsQueueWindow(queue: List<MusicTrack>, currentId: String?, spec: MscsQueueSpec): List<HostElementTrack> {
    val current = queue.indexOfFirst { it.id == currentId }
    if (current < 0) return emptyList()
    if (spec.previous) {
        val first = max(0, current - spec.count)
        return queue.subList(first, current).mapIndexed { index, track -> HostElementTrack(track, first + index + 1, thumbnail = true) }
    }
    val start = if (spec.all) 0 else if (spec.fromCurrent) current else current + 1
    // 全队列只按可见行创建展示数据，不复制整份播放队列。
    return object : AbstractList<HostElementTrack>() {
        override val size = if (spec.all) queue.size else min(queue.size - start, spec.count)
        override fun get(index: Int) = HostElementTrack(queue[start + index], start + index + 1, thumbnail = true)
    }
}

/** 页内队列：每一行按作者的模板画，点一下播放这首。 */
@Composable
internal fun MscsQueueList(spec: MscsQueueSpec, template: List<MscsElementSpec>, ink: Color, env: MscsEnvironment,
    components: PlayerPageComponents, modifier: Modifier) {
    val selection by env.playback.collectPlaybackState { it.queue to it.currentTrack?.id }
    val rows by remember(selection, spec) { derivedStateOf { mscsQueueWindow(selection.first, selection.second, spec) } }
    val list = rememberLazyListState()
    val controls = env.runtime.controls
    val start = remember(selection, spec) {
        val current = selection.first.indexOfFirst { it.id == selection.second }
        when {
            spec.all -> 0
            spec.previous -> max(0, current - spec.count)
            spec.fromCurrent -> max(0, current)
            else -> current + 1
        }
    }
    val cursor = if (spec.selectable) (controls.selected - start).coerceIn(0, rows.lastIndex.coerceAtLeast(0)) else -1
    LaunchedEffect(selection, spec.selectable) {
        if (spec.selectable) {
            controls.selectionRange = start until start + rows.size
            controls.selected = if (rows.isEmpty()) -1 else selection.first.indexOfFirst { it.id == selection.second }
                .coerceIn(controls.selectionRange)
        }
    }
    val accent = spec.highlight ?: ink.copy(alpha = .18f)
    if (spec.arrangement == "grid") {
        val grid = rememberLazyGridState()
        val gap = Arrangement.spacedBy(spec.gapDp.dp)
        LaunchedEffect(cursor, rows.size) {
            if (cursor in rows.indices && grid.layoutInfo.visibleItemsInfo.none { it.index == cursor }) grid.scrollToItem(cursor)
        }
        CompositionLocalProvider(LocalPhonePlayerTurn provides null, LocalHostElementStyle provides HostElementStyle.None) {
            LazyVerticalGrid(GridCells.Fixed(spec.columns), modifier, grid, horizontalArrangement = gap, verticalArrangement = gap) {
                items(rows.size, key = { index -> "$index:" + rows[index].track.id }) { index ->
                    val item = Modifier.fillMaxWidth().height(spec.itemHeightDp.dp)
                    MscsQueueRow(rows[index], template, ink, env, components, if (index == cursor) item.background(accent) else item)
                }
            }
        }
        return
    }
    if (spec.arrangement in setOf("ring", "stack")) {
        if (rows.isEmpty()) return
        val selected = cursor.coerceAtLeast(0)
        val ring = spec.arrangement == "ring"
        Box(modifier.clipToBounds().pointerInput(rows, spec) {
            var drag = 0f
            detectVerticalDragGestures(onDragStart = { drag = 0f }) { change, dy ->
                change.consume()
                drag -= dy
                val step = 40.dp.toPx()
                if (abs(drag) >= step) {
                    controls.selected = (controls.selected + (drag / step).toInt()).coerceIn(start, start + rows.lastIndex)
                    drag %= step
                }
            }
        }, contentAlignment = Alignment.Center) {
            val range = min(4, spec.count / 2)
            CompositionLocalProvider(LocalPhonePlayerTurn provides null, LocalHostElementStyle provides HostElementStyle.None) {
            for (offset in (-range..range).sortedByDescending { abs(it) }) {
                val row = rows.getOrNull(selected + offset) ?: continue
                val item = Modifier.width((spec.itemWidthDp ?: 120f).dp).height(spec.itemHeightDp.dp).graphicsLayer {
                    val angle = offset * .54f
                    translationX = if (ring) sin(angle) * size.width * 1.12f else offset * 10.dp.toPx()
                    translationY = if (ring) (1 - cos(angle)) * size.height - size.height * .4f else offset * size.height * .55f
                    rotationZ = if (ring) angle * 36 else 0f
                    scaleX = 1f - abs(offset) * .11f
                    scaleY = scaleX
                    alpha = scaleX
                }
                MscsQueueRow(row, template, ink, env, components, if (offset == 0) item.background(accent) else item)
            }
            }
        }
        return
    }
    LaunchedEffect(cursor, rows.size) {
        if (cursor in rows.indices) {
            val visible = list.layoutInfo.visibleItemsInfo
            if (visible.none { it.index == cursor && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset })
                list.scrollToItem((cursor - visible.size / 2).coerceAtLeast(0))
        }
    }
    // 切歌后窗口整体前移，回到开头；用户正在翻看时不打断。
    LaunchedEffect(rows.firstOrNull()?.track?.id) { if (!spec.selectable && !list.isScrollInProgress) list.animateScrollToItem(0) }
    val content: LazyListScope.() -> Unit = {
        itemsIndexed(rows, key = { i, row -> if (spec.all) "$i:${row.track.id}" else row.track.id }) { index, row ->
            val size = if (spec.horizontal) Modifier.width((spec.itemWidthDp ?: spec.itemHeightDp).dp).fillMaxHeight()
                else Modifier.fillMaxWidth().height(spec.itemHeightDp.dp)
            val itemSignals = remember(list, index, cursor, rows.size) {
                { key: String ->
                    when (key) {
                        "@item.index" -> index.toFloat()
                        "@item.count" -> rows.size.toFloat()
                        "@item.selected" -> if (index == cursor) 1f else 0f
                        "@scroll.dragging" -> if (list.isScrollInProgress) 1f else 0f
                        "@scroll.offset" -> list.firstVisibleItemScrollOffset.toFloat()
                        "@item.offset", "@item.distance", "@item.visibility" -> {
                            val info = list.layoutInfo
                            val visible = info.visibleItemsInfo.firstOrNull { it.index == index }
                            if (visible == null) 0f else {
                                val length = visible.size.coerceAtLeast(1)
                                val delta = (visible.offset + length * .5f - (info.viewportStartOffset + info.viewportEndOffset) * .5f) / length
                                when (key) {
                                    "@item.offset" -> delta
                                    "@item.distance" -> abs(delta)
                                    else -> (min(visible.offset + length, info.viewportEndOffset) - max(visible.offset, info.viewportStartOffset)).toFloat().div(length).coerceIn(0f, 1f)
                                }
                            }
                        }
                        else -> null
                    }
                }
            }
            CompositionLocalProvider(LocalMscsItemSignals provides itemSignals) {
                MscsQueueRow(row, template, ink, env, components, size.animateItem().then(if (index == cursor) Modifier.background(accent) else Modifier))
            }
        }
    }
    CompositionLocalProvider(LocalPhonePlayerTurn provides null, LocalHostElementStyle provides HostElementStyle.None) {
        val gap = Arrangement.spacedBy(spec.gapDp.dp)
        if (spec.horizontal) LazyRow(modifier, list, horizontalArrangement = gap, content = content)
        else LazyColumn(modifier, list, verticalArrangement = gap, content = content)
    }
}

@Composable
private fun MscsQueueRow(row: HostElementTrack, template: List<MscsElementSpec>, ink: Color, env: MscsEnvironment,
    components: PlayerPageComponents, modifier: Modifier) {
    val android = LocalContext.current
    val source = remember { MutableInteractionSource() }
    Box(modifier.clickable(source, indication = null) {
        if (!env.context.transition.interactive) return@clickable
        val current = env.playback.state.value.currentTrack?.id == row.track.id
        val status = queueSourceStatus(row.track.source)
        if (current) env.context.actions.togglePlay()
        else if (status == QueueSourceStatus.AVAILABLE || status == QueueSourceStatus.INITIALIZING) env.playback.playTrack(row.track)
        else Toast.makeText(android, status.message(row.track.source), Toast.LENGTH_SHORT).show()
    }) {
        CompositionLocalProvider(LocalHostElementTrack provides row) {
            MscsGroup(template, ink, env, components, null, Modifier.fillMaxSize())
        }
    }
}
