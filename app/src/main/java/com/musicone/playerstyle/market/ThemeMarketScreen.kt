package com.musicone.playerstyle.market

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.AiAssistantController
import com.musicone.FloatingTaskStatus
import com.musicone.LibraryActionRow
import com.musicone.SettingsCard
import com.musicone.SettingsGroup
import com.musicone.SettingsHeader
import com.musicone.isPhonePlayerConfiguration
import com.musicone.musicMotion
import com.musicone.playerQualityBackdropSnapshot
import com.musicone.playerstyle.PlayerGlassOverlay
import com.musicone.playerstyle.PlayerStyle
import com.musicone.playerstyle.playerSlot
import com.musicone.playerstyle.playerSupports
import com.musicone.playerstyle.preview.PlayerTrialOverlay

/**
 * 主题市场：从主题仓库索引列出播放器主题，可试用、获取、更新、切换和删除。0.4.3 只能下载，不能投稿。
 * 搜索和筛选只在本地过滤已有列表。
 * 布局沿用播放器管理页：同款页头、设置卡片和玻璃弹层；当前形态能用的排在前面，其余收进“其他形态”。
 */
@Composable
internal fun ThemeMarketScreen(styles: List<PlayerStyle>, onBack: () -> Unit, bottomInset: Dp) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val phone = isPhonePlayerConfiguration(config)
    val slot = playerSlot(phone, config.orientation == Configuration.ORIENTATION_LANDSCAPE)
    val session = ThemeMarketSession
    LaunchedEffect(Unit) { session.refresh(context) }
    val installedIds = remember(styles) { styles.filter { it.kind == "custom" }.mapTo(HashSet()) { it.key.removePrefix("custom:") } }
    fun stateOf(theme: MarketTheme) = marketThemeState(theme, installedIds, session.records[theme.id])
    val backdrop = rememberGraphicsLayer()
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    val detail = session.detail
    // 退场动画期间保留最后一份详情，避免弹层先变空再消失。
    var retainedDetail by remember { mutableStateOf<MarketTheme?>(null) }
    SideEffect { if (detail != null) retainedDetail = detail }
    var searching by rememberSaveable { mutableStateOf(false) }
    var focusSearch by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filterForm by rememberSaveable { mutableStateOf<String?>(null) }
    var filterState by rememberSaveable { mutableStateOf<MarketThemeState?>(null) }
    val filter = MarketFilter(filterForm, filterState)
    fun updateFilter(next: MarketFilter) { filterForm = next.form; filterState = next.state }
    val store = remember(context) { ThemeMarketStore(context) }
    var order by remember(store) { mutableStateOf(store.order) }
    fun setOrder(next: MarketOrder) { order = next; store.order = next }
    var sortAnchor by remember { mutableStateOf(Rect.Zero) }
    var sortOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var channelOpen by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    fun closeSearch() { focusManager.clearFocus(); searching = false; query = "" }
    val overlayVisible = detail != null || sortOpen || filterOpen || channelOpen || session.activeTask != null || session.notice != null

    if (searching) BackHandler { closeSearch() }
    Box(Modifier.fillMaxSize().onGloballyPositioned { hostBounds = it.boundsInRoot() }) {
        Surface(Modifier.fillMaxSize().playerQualityBackdropSnapshot(backdrop, overlayVisible),
            color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SettingsHeader("主题市场", onBack) }
                    ThemeMarketHeaderActions(searching, filter.active,
                        onSearch = { if (searching) closeSearch() else { searching = true; focusSearch = true } },
                        onSort = { focusManager.clearFocus(); sortOpen = true },
                        onSortBounds = { sortAnchor = it },
                        onFilter = { focusManager.clearFocus(); filterOpen = true },
                    )
                }
                AnimatedVisibility(searching, enter = fadeIn(musicMotion(220)) + expandVertically(musicMotion(260)),
                    exit = fadeOut(musicMotion(180)) + shrinkVertically(musicMotion(220))) {
                    Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
                        ThemeMarketSearchField(query, { query = it }, focusSearch, { focusSearch = false }, ::closeSearch)
                    }
                }
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = bottomInset + 12.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    val themes = session.themes
                    val error = session.loadError
                    when {
                        themes == null && error != null -> SettingsCard {
                            Text(error, Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            LibraryActionRow("重试", "也可以在下方切换下载线路", enabled = !session.loading) { session.refresh(context) }
                        }
                        themes == null -> Text("正在获取主题…", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        themes.isEmpty() -> Text("市场里还没有主题", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> {
                            val ordered = remember(themes, order) { order.sorted(themes) }
                            val shown = filterMarketThemes(ordered, query, filter, ::stateOf)
                            val (usable, others) = shown.partition { playerSupports(it.forms, slot) }
                            val rows: (List<MarketTheme>) -> @Composable () -> Unit = { list -> {
                                list.forEach { theme -> key(theme.id) {
                                    ThemeMarketRow(theme, stateOf(theme), session.busy, onInstall = { session.install(context, theme) }) {
                                        focusManager.clearFocus()
                                        session.openDetail(theme)
                                    }
                                } }
                            } }
                            if (shown.isEmpty()) SettingsCard {
                                Text("没有符合条件的主题", Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (query.isNotBlank()) LibraryActionRow("清除搜索") { closeSearch() }
                                if (filter.active) LibraryActionRow("清除筛选") { updateFilter(MarketFilter()) }
                            }
                            if (usable.isNotEmpty()) SettingsCard(rows(usable))
                            if (others.isNotEmpty()) SettingsGroup("其他形态", rows(others))
                        }
                    }
                    SettingsCard { ThemeMarketChannelRow { focusManager.clearFocus(); channelOpen = true } }
                }
            }
        }
        PlayerGlassOverlay(detail != null, backdrop, hostBounds, onDismiss = session::dismissDetail,
            onBack = { if (session.busy) session.cancelActive() else session.dismissDetail() }) {
            (detail ?: retainedDetail)?.let { theme -> ThemeMarketDetailBody(theme, stateOf(theme), phone, session.busy) }
        }
        PlayerGlassOverlay(filterOpen, backdrop, hostBounds, onDismiss = { filterOpen = false }) {
            ThemeMarketFilterBody(filter, ::updateFilter) { filterOpen = false }
        }
        ThemeMarketSortPopup(sortOpen, sortAnchor, backdrop, hostBounds, bottomInset, order,
            onSelect = ::setOrder, onDismiss = { sortOpen = false })
        PlayerGlassOverlay(channelOpen, backdrop, hostBounds, onDismiss = { channelOpen = false }) {
            ThemeMarketChannelBody(onChanged = { session.refresh(context, restart = true) }) { channelOpen = false }
        }
        FloatingTaskStatus(backdrop, hostBounds, bottomInset, session.activeTask, session.notice,
            onCancel = if (session.cancellable) session::cancelActive else null,
            onNoticeEnd = session::clearNotice, modifier = Modifier.align(Alignment.BottomCenter), errorMillis = 6_000L)
        session.trial?.let { trial ->
            val playback = AiAssistantController.get(context).playbackState?.collectAsStateWithLifecycle()?.value
            PlayerTrialOverlay(trial.theme.id + trial.theme.sha256, playback, session::closeTrial) { trial.theme.name to trial.pack }
        }
    }
}
