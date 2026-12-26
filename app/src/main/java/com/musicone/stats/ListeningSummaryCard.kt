package com.musicone.stats

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musicone.SettingsCard
import com.musicone.SettingsRowInset

/** “关于”最上面的摘要卡：今年的收听概况和最近 7 天的小柱状图，点开进入完整统计页。 */
@Composable
internal fun ListeningSummaryCard(onOpen: () -> Unit) = ListeningTheme {
    val year by rememberListeningSummary(ListeningRange.YEAR, limit = 1)
    val recent by rememberListeningRecent()
    PreloadListeningStats()
    SettingsCard {
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = SettingsRowInset, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("听歌统计", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("↗", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val summary = year
            Text(
                when {
                    summary == null -> " "
                    summary.empty -> "今年还没有记录，开始听歌后会在这里汇总"
                    else -> "今年听了 ${formatListeningDuration(summary.playedMs)} · ${summary.plays} 次播放 · ${summary.artists} 位歌手"
                },
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val week = recent
            // 第一次读取时先占好柱状图的位置，数据到了卡片不会突然变高。
            if (week == null) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(" ", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(44.dp))
            } else if (!week.empty) {
                ListeningBarChart(week.trend.map { it.playedMs }, week.trend.map { it.label },
                    describe = { "${week.trend[it].label} · ${formatListeningDuration(week.trend[it].playedMs)}" },
                    height = 44.dp)
            }
        }
    }
}
