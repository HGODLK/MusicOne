package com.musicone.stats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 某个时间范围的统计；记录变动时在后台重算，首次加载前为空。 */
@Composable
internal fun rememberListeningSummary(range: ListeningRange, limit: Int = 10): State<ListeningSummary?> {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { ListeningStore.get(context) }
    val revision by store.revision.collectAsState()
    return produceState<ListeningSummary?>(null, range, revision, limit) {
        value = withContext(Dispatchers.IO) {
            val today = LocalDate.now()
            val days = range.days(today)
            runCatching { ListeningStats.summarize(store.rows(days), days, limit, today).copy(range = range) }.getOrNull()
        }
    }
}

/** 指定日期段的统计，用于摘要卡的滚动 7 天。 */
@Composable
internal fun rememberListeningDays(days: IntRange, limit: Int = 1): State<ListeningSummary?> {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { ListeningStore.get(context) }
    val revision by store.revision.collectAsState()
    return produceState<ListeningSummary?>(null, days, revision, limit) {
        value = withContext(Dispatchers.IO) {
            runCatching { ListeningStats.summarize(store.rows(days), days, limit) }.getOrNull()
        }
    }
}

/** 往期回顾列表，新的在前。 */
@Composable
internal fun rememberListeningRecaps(): State<List<ListeningRecapRecord>> {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { ListeningStore.get(context) }
    val revision by store.revision.collectAsState()
    return produceState(emptyList(), revision) {
        value = withContext(Dispatchers.IO) { runCatching { store.recaps() }.getOrDefault(emptyList()) }
    }
}
