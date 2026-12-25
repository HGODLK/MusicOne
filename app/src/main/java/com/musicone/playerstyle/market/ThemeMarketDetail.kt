package com.musicone.playerstyle.market

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musicone.LibraryActionButton
import com.musicone.LibraryActionRow
import com.musicone.playerstyle.PlayerChoices
import com.musicone.playerstyle.playerApplyTargets

/**
 * 详情弹层内容：名称、作者（有 GitHub 账号时点击打开主页）、简介、支持形态和操作。
 * “试用”和当前最该做的一步（获取、更新或启用）用并排大按钮，其余启用位置用列表行，删除和关闭放在最下面。
 */
@Composable
internal fun ThemeMarketDetailBody(theme: MarketTheme, state: MarketThemeState, phone: Boolean, busy: Boolean) {
    val context = LocalContext.current
    val session = ThemeMarketSession
    var confirmingDelete by remember(theme.id) { mutableStateOf(false) }
    val key = "custom:${theme.id}"
    val targets = playerApplyTargets(phone, theme.forms)
    val installed = state != MarketThemeState.NOT_INSTALLED
    fun inUse(slots: List<String>) = slots.all { PlayerChoices.selected(it) == key }

    Text(theme.name, style = MaterialTheme.typography.titleLarge)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .then(theme.profileUrl?.let { url -> Modifier.clickable(role = Role.Button, onClickLabel = "打开作者主页") { openProfile(context, url) } } ?: Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemeAuthorAvatar(theme, 32.dp)
        Spacer(Modifier.width(10.dp))
        Text(theme.author.ifBlank { theme.github.orEmpty() }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (theme.profileUrl != null) Text(" ›", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (theme.description.isNotBlank()) Text(theme.description, style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    val metadata = listOfNotNull(theme.updatedAt?.let { "更新于 $it" }, theme.downloads?.let { "下载 $it 次" })
    if (metadata.isNotEmpty()) Text(metadata.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    ThemeFormIcons(theme.forms, 20.dp)
    if (targets.isEmpty()) Text("当前设备形态用不上这个主题", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LibraryActionButton("试用", { session.startTrial(context, theme) }, Modifier.weight(1f), enabled = !busy, primary = false)
        if (state == MarketThemeState.INSTALLED) targets.firstOrNull()?.let { (label, slots) ->
            val using = inUse(slots)
            LibraryActionButton(if (using) "正在使用" else label, { session.apply(theme, slots) }, Modifier.weight(1f), enabled = !busy && !using)
        } else LibraryActionButton(if (installed) "更新" else "获取", { session.install(context, theme) }, Modifier.weight(1f), enabled = !busy)
    }
    // 已安装时第一个启用位置已经是大按钮，这里只列其余的；有更新时全部列在这里。
    if (installed) targets.drop(if (state == MarketThemeState.INSTALLED) 1 else 0).forEach { (label, slots) ->
        val using = inUse(slots)
        LibraryActionRow(label, if (using) "正在使用" else null, enabled = !busy && !using) { session.apply(theme, slots) }
    }

    if (confirmingDelete && installed) Text("删除后，使用它的播放页将恢复为经典，可在市场重新获取。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (installed) TextButton(enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            onClick = {
                if (confirmingDelete) session.delete(context, theme)
                confirmingDelete = !confirmingDelete
            }) { Text(if (confirmingDelete) "确认删除" else "删除") }
        Spacer(Modifier.weight(1f))
        when {
            busy -> TextButton(session::cancelActive, enabled = session.cancellable) { Text("取消当前任务") }
            confirmingDelete && installed -> TextButton({ confirmingDelete = false }) { Text("取消") }
            else -> TextButton(session::dismissDetail) { Text("关闭") }
        }
    }
}

private fun openProfile(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "未找到可打开链接的浏览器", Toast.LENGTH_SHORT).show()
    }
}
