package com.musicone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/** GitHub 下载线路选择，字体与播放器导入共用，所选线路与前缀也共用同一份配置。 */
@Composable
internal fun GitHubDownloadChannelFields(
    channel: CustomFontDownloadChannel,
    ghProxyPrefix: String,
    enabled: Boolean,
    onChannelChange: (CustomFontDownloadChannel) -> Unit,
    onPrefixChange: (String) -> Unit,
) {
    val proxied = channel == CustomFontDownloadChannel.GHPROXY
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("下载线路", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val channels = listOf(CustomFontDownloadChannel.GHPROXY, CustomFontDownloadChannel.DIRECT)
        LibrarySectionTabs(channels.indexOf(channel), channels.map { it.label }) { index ->
            if (enabled) onChannelChange(channels[index])
        }
        Text(
            if (proxied) "ghproxy 公共代理可能随时失效，不可用时可修改前缀或改用直连。"
            else "直连 GitHub 可能需要自行配置网络环境。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (proxied) {
            LibraryFormField(
                label = "ghproxy 前缀（默认 $CUSTOM_FONT_DEFAULT_GHPROXY_PREFIX）",
                value = ghProxyPrefix,
                onChange = onPrefixChange,
                enabled = enabled,
            )
            if (ghProxyPrefix.trim() != CUSTOM_FONT_DEFAULT_GHPROXY_PREFIX) {
                LibraryActionRow("恢复默认前缀", CUSTOM_FONT_DEFAULT_GHPROXY_PREFIX, enabled = enabled) {
                    onPrefixChange(CUSTOM_FONT_DEFAULT_GHPROXY_PREFIX)
                }
            }
        }
    }
}
