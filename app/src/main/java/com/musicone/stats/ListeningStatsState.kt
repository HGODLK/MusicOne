package com.musicone.stats

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 上次算好的统计，只留在内存；页面重新打开时先显示它，后台算完再更新，不从空白开始。只在主线程读写。 */
private object ListeningSnapshots {
    val summaries = HashMap<Pair<String, Int>, ListeningSummary>()
    var recaps: List<ListeningRecapRecord>? = null
}

private const val STATS_LIMIT = 10
private const val RECENT = "recent"

private suspend fun loadSummary(store: ListeningStore, range: ListeningRange, limit: Int): ListeningSummary {
    val today = LocalDate.now()
    val days = range.days(today)
    return load(range.name, limit, days) { ListeningStats.summarize(store.rows(days), days, limit, today).copy(range = range) }
}

/** 读取失败时保留上次的结果；从没成功过就按没有记录显示，页面不会一直空着。 */
private suspend fun load(name: String, limit: Int, days: IntRange, read: () -> ListeningSummary): ListeningSummary {
    val fresh = withContext(Dispatchers.IO) { runCatching(read).getOrNull() }
    if (fresh != null) ListeningSnapshots.summaries[name to limit] = fresh
    return fresh ?: ListeningSnapshots.summaries[name to limit] ?: ListeningSummary(days)
}

private suspend fun loadRecaps(store: ListeningStore): List<ListeningRecapRecord> {
    val fresh = withContext(Dispatchers.IO) { runCatching { store.recaps() }.getOrNull() }
    if (fresh != null) ListeningSnapshots.recaps = fresh
    return fresh ?: ListeningSnapshots.recaps.orEmpty()
}

@Composable
private fun rememberListeningStore(): ListeningStore {
    val context: Context = LocalContext.current.applicationContext
    return remember(context) { ListeningStore.get(context) }
}

/** 某个时间范围的统计；记录变动时在后台重算，从没读过时为空。 */
@Composable
internal fun rememberListeningSummary(range: ListeningRange, limit: Int = STATS_LIMIT): State<ListeningSummary?> {
    val store = rememberListeningStore()
    val revision by store.revision.collectAsState()
    return produceState(ListeningSnapshots.summaries[range.name to limit], range, revision, limit) {
        value = loadSummary(store, range, limit)
    }
}

/** 最近 7 天（含今天）的统计，用于摘要卡。 */
@Composable
internal fun rememberListeningRecent(): State<ListeningSummary?> {
    val store = rememberListeningStore()
    val revision by store.revision.collectAsState()
    val today = LocalDate.now()
    val days = listeningDay(today.minusDays(6))..listeningDay(today)
    return produceState(ListeningSnapshots.summaries[RECENT to 1], days, revision) {
        value = load(RECENT, 1, days) { ListeningStats.summarize(store.rows(days), days, 1) }
    }
}

/** 往期回顾列表，新的在前；从没读过时为空。 */
@Composable
internal fun rememberListeningRecaps(): State<List<ListeningRecapRecord>?> {
    val store = rememberListeningStore()
    val revision by store.revision.collectAsState()
    return produceState(ListeningSnapshots.recaps, revision) { value = loadRecaps(store) }
}

/** 摘要卡出现时提前读好统计页的默认内容，点进去就是完整页面。 */
@Composable
internal fun PreloadListeningStats() {
    val store = rememberListeningStore()
    val revision by store.revision.collectAsState()
    LaunchedEffect(store, revision) {
        loadSummary(store, ListeningRange.MONTH, STATS_LIMIT)
        loadRecaps(store)
    }
}
