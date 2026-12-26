package com.musicone.stats

import androidx.compose.animation.*
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.musicone.SettingsCard
import com.musicone.SettingsHeader
import com.musicone.SettingsSwitchRow
import com.musicone.UiScaledAlertDialog
import com.musicone.musicMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 听歌统计完整页：手机单列，宽屏把总览和趋势左右并排。 */
@Composable
internal fun ListeningStatsScreen(onBack: () -> Unit, bottomInset: Dp = 0.dp) = ListeningTheme {
    var range by rememberSaveable { mutableStateOf(ListeningRange.MONTH) }
    val summary by rememberListeningSummary(range)
    val recaps by rememberListeningRecaps()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 840.dp
            val gutter = if (maxWidth >= 600.dp) 32.dp else 20.dp
            val history = recaps
            // 统计和往期回顾都到齐才显示，避免底部的几组先占位、再被上面的内容顶走。
            val current = summary.takeIf { history != null }
            // 高度逐帧变化时不能给条目位移加动画，否则会一直追赶；只在有无记录互换的那一次打开。
            val placement = if (rememberEmptyFlip(current?.empty)) musicMotion<IntOffset>(STAT_MOTION_MS) else null
            LazyColumn(Modifier.widthIn(max = 1120.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = gutter, end = gutter, top = 20.dp, bottom = bottomInset + 24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                item("header") { SettingsHeader("听歌统计", onBack) }
                item("ranges") {
                    StatTabs(ListeningRange.entries, range, { it.label }, Modifier.fillMaxWidth(), fill = true) { range = it }
                }
                if (current == null) item("loading") { Box(Modifier.fillMaxWidth().height(160.dp)) }
                else if (current.empty) section("empty", placement) { EmptyStats() }
                else if (wide) {
                    section("overview", placement) { TwoColumns({ ListeningOverview(current) }, { TrendGroup(current) }) }
                    section("rank", placement) { TwoColumns({ RankGroup(current) }, { HoursGroup(current); HeatGroup(current) }) }
                    section("source", placement) { TwoColumns({ SourceGroup(current) }, { QualityGroup(current) }) }
                } else {
                    section("overview", placement) { ListeningOverview(current) }
                    section("trend", placement) { TrendGroup(current) }
                    section("rank", placement) { RankGroup(current) }
                    section("hours", placement) { HoursGroup(current) }
                    section("heat", placement) { HeatGroup(current) }
                    section("source", placement) { SourceGroup(current) }
                    section("quality", placement) { QualityGroup(current) }
                }
                if (current != null) {
                    if (!history.isNullOrEmpty()) section("recaps", placement) { RecapGroup(history) }
                    section("recording", placement) { RecordingGroup() }
                }
            }
        }
    }
}

private fun LazyListScope.section(key: String, placement: FiniteAnimationSpec<IntOffset>?, content: @Composable () -> Unit) = item(key) {
    Box(Modifier.animateItem(fadeInSpec = musicMotion(260), placementSpec = placement, fadeOutSpec = musicMotion(180))) { content() }
}

private class EmptyFlip(running: Boolean) { var running by mutableStateOf(running) }

/** 有记录与无记录互换期间为真；首次加载不算。 */
@Composable
private fun rememberEmptyFlip(empty: Boolean?): Boolean {
    val previous = remember { arrayOfNulls<Boolean>(1) }
    val flip = remember(empty) { EmptyFlip(previous[0] != null && empty != null) }
    SideEffect { previous[0] = empty }
    LaunchedEffect(flip) {
        if (flip.running) animate(0f, 1f, animationSpec = musicMotion(STAT_MOTION_MS)) { _, _ -> }
        flip.running = false
    }
    return flip.running
}

@Composable
private fun TwoColumns(left: @Composable ColumnScope.() -> Unit, right: @Composable ColumnScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp), content = left)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp), content = right)
    }
}

@Composable
private fun CardBody(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable
private fun EmptyStats() = SettingsCard {
    CardBody {
        Text("这段时间还没有听歌记录", style = MaterialTheme.typography.titleMedium)
        Text("单曲听满 65% 计一次。记录仅保存在本机。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TrendGroup(summary: ListeningSummary) = StatSection(if (summary.trend.size > 62 ||
    summary.trend.firstOrNull()?.label?.contains('-') == true) "每月收听" else "每日收听") {
    CardBody {
        val points = summary.trend
        val axis = if (points.isEmpty()) emptyMap() else listOf(0, points.lastIndex).distinct().associateWith { points[it].label }
        ListeningBarChart(points.map { it.playedMs }, points.map { it.label },
            describe = { "${points[it].label} · ${formatListeningDuration(points[it].playedMs)}" },
            height = if (summary.range == ListeningRange.WEEK) 100.dp else 120.dp, axisLabels = axis)
        summary.peakDay?.let { day ->
            val date = listeningDate(day)
            StatValue("收听最长　${date.monthValue} 月 ${date.dayOfMonth} 日，${formatListeningDuration(summary.peakDayMs)}") {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private enum class RankKind(val label: String) { TRACK("歌曲"), ARTIST("歌手"), ALBUM("专辑") }

/** 排行：歌曲、歌手、专辑切换，歌曲可按次数或时长排；点歌曲展开各音源的次数。 */
@Composable
private fun RankGroup(summary: ListeningSummary) = StatSection("排行") {
    var kind by rememberSaveable { mutableStateOf(RankKind.TRACK) }
    var byTime by rememberSaveable { mutableStateOf(false) }
    var expanded by remember(summary) { mutableStateOf<String?>(null) }
    val travel = with(LocalDensity.current) { 24.dp.roundToPx() }
    CardBody {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            StatTabs(RankKind.entries, kind, { it.label }) { kind = it }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(kind == RankKind.TRACK, enter = fadeIn(musicMotion(220)), exit = fadeOut(musicMotion(160))) {
                TextButton({ byTime = !byTime }) {
                    StatValue(byTime, alignment = Alignment.Center) { Text(if (it) "按时长" else "按次数") }
                }
            }
        }
        // 换类别时朝标签方向小幅横移；同一类别内换排序或范围由列表自己移动名次。
        AnimatedContent(kind, Modifier.fillMaxWidth().clipVertically(), transitionSpec = {
            val side = if (targetState > initialState) travel else -travel
            (fadeIn(musicMotion(240, 40)) + slideInHorizontally(musicMotion(STAT_MOTION_MS)) { side }) togetherWith
                (fadeOut(musicMotion(140)) + slideOutHorizontally(musicMotion(STAT_MOTION_MS)) { -side }) using
                SizeTransform(clip = false) { _, _ -> musicMotion(STAT_MOTION_MS) }
        }, label = "排行类别") { shown ->
            val items = when (shown) {
                RankKind.TRACK -> if (byTime) summary.topTracksByTime else summary.topTracks
                RankKind.ARTIST -> summary.topArtists
                RankKind.ALBUM -> summary.topAlbums
            }
            StatReorderColumn(items, { it.key }) { index, item ->
                RankRow(index, item, shown, shown == RankKind.TRACK && byTime, shown == RankKind.TRACK && expanded == item.key) {
                    expanded = if (expanded == item.key) null else item.key
                }
            }
        }
    }
}

@Composable
private fun RankRow(index: Int, item: ListeningRank, kind: RankKind, byTime: Boolean, open: Boolean, onToggle: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().clickable(enabled = kind == RankKind.TRACK, onClick = onToggle).padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text((index + 1).toString().padStart(2, '0'), Modifier.width(28.dp), style = MaterialTheme.typography.titleSmall, color = muted)
            RankArtwork(item, kind == RankKind.ARTIST)
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.bodySmall,
                    color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            StatValue(if (byTime) formatListeningDuration(item.playedMs) else "${item.plays} 次", alignment = Alignment.CenterEnd) {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = muted)
            }
        }
        AnimatedVisibility(open, enter = fadeIn(musicMotion(240)) + expandVertically(musicMotion(280)),
            exit = fadeOut(musicMotion(140)) + shrinkVertically(musicMotion(240))) {
            Text(
                item.sources.entries.sortedByDescending { it.value }.joinToString("  ·  ") { "${sourceLabel(it.key)} ${it.value} 次" }
                    .ifEmpty { "还没有听满一次" } + "  ·  共 ${formatListeningDuration(item.playedMs)}",
                Modifier.padding(start = 82.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

@Composable
private fun HoursGroup(summary: ListeningSummary) = StatSection("收听时段") {
    CardBody {
        ListeningBarChart(summary.hours, (0..23).map { "$it" },
            describe = { "$it:00–${it + 1}:00 · ${formatListeningDuration(summary.hours[it])}" },
            axisLabels = mapOf(0 to "0 时", 6 to "6", 12 to "12", 18 to "18", 23 to "23 时"))
    }
}

@Composable
private fun HeatGroup(summary: ListeningSummary) = StatSection("一周节奏") {
    CardBody { ListeningHeatmap(summary.heat) }
}

@Composable
private fun SourceGroup(summary: ListeningSummary) = StatSection("音源") {
    CardBody { ListeningShareRows(summary.sources.map { sourceLabel(it.key) to it.value }, summary.playedMs) }
}

/** MusicOne 特有的指标：无损、Hi-Res、USB 直通时长与自然过渡次数。 */
@Composable
private fun QualityGroup(summary: ListeningSummary) = StatSection("音质与输出") {
    CardBody {
        ListeningShareRows(listOf("无损及以上" to summary.losslessMs, "Hi-Res" to summary.hiResMs, "USB 直通" to summary.usbMs),
            summary.playedMs)
        StatValue("自然过渡接歌 ${summary.autoMixCount} 次") {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RecapGroup(recaps: List<ListeningRecapRecord>) = StatSection("往期回顾") {
    run {
        recaps.forEach { record ->
            Row(Modifier.fillMaxWidth().clickable { ListeningOverlays.showRecap(record) }
                .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ListeningRecaps.title(record), style = MaterialTheme.typography.titleMedium)
                    val data = remember(record) { ListeningRecapData.from(record) }
                    Text("${formatListeningDuration(data.playedMs)} · ${data.plays} 次播放",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("↗", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 记录开关与清空；清空只删明细和累计，已生成的回顾保留。 */
@Composable
private fun RecordingGroup() = StatSection("记录") {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var paused by remember { mutableStateOf(ListeningPreferences.paused(context)) }
    var confirming by remember { mutableStateOf(false) }
    run {
        SettingsSwitchRow("暂停记录", "暂停期间播放不计入统计，已有记录保留", paused) {
            paused = it; ListeningPreferences.setPaused(context, it)
        }
        Row(Modifier.fillMaxWidth().clickable { confirming = true }.padding(vertical = 14.dp)) {
            Column {
                Text("清空记录", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                Text("删除全部听歌明细与播放次数，已生成的回顾保留", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (confirming) UiScaledAlertDialog(onDismissRequest = { confirming = false }, title = { Text("清空听歌记录？") },
        text = { Text("全部明细和播放次数都会删除，无法恢复。") },
        confirmButton = { TextButton(onClick = {
            confirming = false
            scope.launch(Dispatchers.IO) { runCatching { ListeningStore.get(context).clear() } }
        }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } })
}
