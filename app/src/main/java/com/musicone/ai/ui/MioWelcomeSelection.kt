package com.musicone

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.musicone.stats.ListeningStore
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 只记本次进程最近三屏的文案，不记录用户输入和听歌内容。 */
private val recentPrompts = ArrayDeque<String>()

internal val LocalMioWelcomeStats = compositionLocalOf<Boolean?> { false }
private var statsCache: Pair<Long, Boolean>? = null

/** 只在统计版本变化时重新查询。首次打开与会话恢复、解析器初始化并行。 */
@Composable
internal fun rememberMioStatsAvailable(): Boolean? {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { ListeningStore.get(app) }
    val revision = store.revision.collectAsState().value
    val cached = statsCache?.takeIf { it.first == revision }?.second
    val available by produceState(cached, store, revision) {
        if (cached != null) {
            value = cached
        } else {
            val result = withContext(Dispatchers.IO) { runCatching { store.firstDay() != null }.getOrNull() }
            if (result != null) statsCache = revision to result
            value = result ?: false
        }
    }
    return available
}

@Composable
internal fun rememberMioSuggestions(webEnabled: Boolean, flying: Boolean): List<AiWelcomeSuggestion> {
    val phone = isPhonePlayerConfiguration(LocalConfiguration.current)
    val track = LocalAiCardPlayback.current.trackId != null
    val stats = LocalMioWelcomeStats.current
    var picks by remember { mutableStateOf(emptyList<AiWelcomeSuggestion>()) }
    LaunchedEffect(webEnabled, track, phone, stats, flying) {
        if (flying) return@LaunchedEffect
        val context = MioWelcomeContext(track, stats ?: return@LaunchedEffect, phone)
        val now = Calendar.getInstance()
        val recent = recentPrompts.toSet()
        val next = when {
            picks.isEmpty() -> aiWelcomeSuggestions(now, webEnabled, context = context, recent = recent)
            else -> mioRefreshSuggestions(picks, now, webEnabled, context, recent)
        }
        next.filterNot { it in picks }.forEach {
            recentPrompts.addLast(it.text)
            while (recentPrompts.size > AI_WELCOME_BUBBLE_COUNT * 3) recentPrompts.removeFirst()
        }
        picks = next
    }
    return picks
}
