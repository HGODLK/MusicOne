package com.musicone.playerstyle.market

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musicone.CustomFontDownloadChannel
import com.musicone.CustomFontStore
import com.musicone.GitHubDownloadChannelFields
import com.musicone.LibraryActionButton
import com.musicone.LibraryActionRow
import com.musicone.MainSourceSegmentButton
import com.musicone.SettingsEntryRow
import com.musicone.normalizeGhProxyPrefix
import com.musicone.validateGhProxyPrefix

/** 页头右侧的搜索、排序与筛选按钮；有条件生效时用主色提示。 */
@Composable
internal fun ThemeMarketHeaderActions(searching: Boolean, filtering: Boolean, onSearch: () -> Unit, onFilter: () -> Unit,
    onSort: () -> Unit, onSortBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier) {
        IconButton(onClick = onSearch) {
            Icon(Icons.Rounded.Search, if (searching) "关闭搜索" else "搜索主题", Modifier.size(24.dp),
                tint = if (searching) colors.primary else colors.onSurface)
        }
        IconButton(onClick = onSort, modifier = Modifier.onGloballyPositioned { onSortBounds(it.boundsInRoot()) }) {
            Icon(Icons.Rounded.SwapVert, "主题排序", Modifier.size(24.dp), tint = colors.onSurface)
        }
        IconButton(onClick = onFilter) {
            Icon(Icons.Rounded.FilterList, if (filtering) "筛选主题，已启用" else "筛选主题", Modifier.size(24.dp),
                tint = if (filtering) colors.primary else colors.onSurface)
        }
    }
}

/** 页头下方的搜索框。[requestFocus] 只在用户点开时为 true，旋转屏幕或返回本页时不再弹输入法。 */
@Composable
internal fun ThemeMarketSearchField(query: String, onChange: (String) -> Unit, requestFocus: Boolean, onFocusRequested: () -> Unit,
    onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            focus.requestFocus()
            onFocusRequested()
        }
    }
    Surface(Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp), color = colors.surfaceContainer) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, Modifier.size(21.dp), tint = colors.onSurfaceVariant)
            BasicTextField(query, onChange,
                Modifier.weight(1f).padding(horizontal = 10.dp).focusRequester(focus).semantics { contentDescription = "搜索主题" },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface), singleLine = true,
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                decorationBox = { field ->
                    Box {
                        if (query.isEmpty()) Text("搜索名称、作者或简介", style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "关闭搜索", Modifier.size(19.dp)) }
        }
    }
}

/** 筛选弹层：形态、状态各选一项，再点一次取消，改动立即生效。 */
@Composable
internal fun ThemeMarketFilterBody(filter: MarketFilter, onChange: (MarketFilter) -> Unit, onDone: () -> Unit) {
    Text("筛选主题", style = MaterialTheme.typography.titleLarge)
    FilterOptions("适用形态", MarketFilterForms, filter.form, columns = 2) { onChange(filter.copy(form = it)) }
    FilterOptions("状态", MarketThemeState.entries.map { it to it.filterLabel }, filter.state, columns = 3) { onChange(filter.copy(state = it)) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LibraryActionButton("清除筛选", { onChange(MarketFilter()) }, Modifier.weight(1f), enabled = filter.active, primary = false)
        LibraryActionButton("完成", onDone, Modifier.weight(1f))
    }
}

@Composable
private fun <T : Any> FilterOptions(title: String, options: List<Pair<T, String>>, selected: T?, columns: Int, onSelect: (T?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        options.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (value, label) ->
                    MainSourceSegmentButton(label, value == selected, { onSelect(value.takeIf { it != selected }) }, Modifier.weight(1f))
                }
            }
        }
    }
}

/** 下载线路入口，与字体、播放器导入共用同一份配置。 */
@Composable
internal fun ThemeMarketChannelRow(onOpen: () -> Unit) {
    SettingsEntryRow("下载线路", "", trailing = {
        Text(CustomFontStore.config.downloadChannel.label, color = MaterialTheme.colorScheme.primary)
        Text(" ›", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }, onClick = onOpen)
}

/** 下载线路弹层：选项和前缀输入沿用“从 GitHub 导入”，保存后才写入配置；线路有变化时回调 [onChanged]。 */
@Composable
internal fun ThemeMarketChannelBody(onChanged: () -> Unit, onClose: () -> Unit) {
    val saved = remember { CustomFontStore.config }
    var channel by remember { mutableStateOf(saved.downloadChannel) }
    var prefix by remember { mutableStateOf(saved.ghProxyPrefix) }
    var error by remember { mutableStateOf<String?>(null) }
    Text("下载线路设置", style = MaterialTheme.typography.titleLarge)
    GitHubDownloadChannelFields(channel, prefix, enabled = true,
        onChannelChange = { channel = it; error = null },
        onPrefixChange = { prefix = it; error = null })
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    LibraryActionRow("保存", "字体和播放器导入也会使用这条线路") {
        val proxied = channel == CustomFontDownloadChannel.GHPROXY
        val problem = if (proxied) validateGhProxyPrefix(prefix) else null
        if (problem != null) error = problem
        else {
            // 直连时前缀输入框不显示，未校验的内容不保存。
            val nextPrefix = if (proxied) normalizeGhProxyPrefix(prefix) else saved.ghProxyPrefix
            CustomFontStore.updateDownloadOptions(channel, nextPrefix)
            onClose()
            if (channel != saved.downloadChannel || (proxied && nextPrefix != saved.ghProxyPrefix)) onChanged()
        }
    }
    LibraryActionRow("取消", onClick = onClose)
}
