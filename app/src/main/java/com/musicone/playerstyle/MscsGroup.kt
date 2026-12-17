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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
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
    val start = if (spec.fromCurrent) current else current + 1
    return queue.drop(start).take(spec.count).mapIndexed { index, track -> HostElementTrack(track, start + index + 1, thumbnail = true) }
}

/** 页内队列：每一行按作者的模板画，点一下播放这首。 */
@Composable
internal fun MscsQueueList(spec: MscsQueueSpec, template: List<MscsElementSpec>, ink: Color, env: MscsEnvironment,
    components: PlayerPageComponents, modifier: Modifier) {
    val selection by env.playback.collectPlaybackState { it.queue to it.currentTrack?.id }
    val rows by remember(selection, spec) { derivedStateOf { mscsQueueWindow(selection.first, selection.second, spec) } }
    val list = rememberLazyListState()
    // 切歌后窗口整体前移，回到开头；用户正在翻看时不打断。
    LaunchedEffect(rows.firstOrNull()?.track?.id) { if (!list.isScrollInProgress) list.animateScrollToItem(0) }
    val content: LazyListScope.() -> Unit = {
        itemsIndexed(rows, key = { _, row -> row.track.id }) { _, row ->
            val size = if (spec.horizontal) Modifier.width((spec.itemWidthDp ?: spec.itemHeightDp).dp).fillMaxHeight()
                else Modifier.fillMaxWidth().height(spec.itemHeightDp.dp)
            MscsQueueRow(row, template, ink, env, components, size.animateItem())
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
