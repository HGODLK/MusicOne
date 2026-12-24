package com.musicone.playerstyle.market

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StayCurrentLandscape
import androidx.compose.material.icons.outlined.StayCurrentPortrait
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musicone.SettingsEntryRow
import com.musicone.SettingsRowInset
import com.musicone.musicMotion
import com.musicone.playerstyle.playerStyleFormsLabel
import com.musicone.rememberArtworkBitmap

/** 播放器管理页顶部的入口，样式同设置里的其他入口行。 */
@Composable
internal fun ThemeMarketEntryRow(onOpen: () -> Unit) {
    SettingsEntryRow("主题市场", "", trailing = {
        Text(" ›", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }, onClick = onOpen)
}

@Composable
internal fun ThemeMarketRow(theme: MarketTheme, state: MarketThemeState, busy: Boolean, onInstall: () -> Unit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClickLabel = "查看${theme.name}", onClick = onClick)
            .padding(horizontal = SettingsRowInset, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemeAuthorAvatar(theme, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(theme.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (theme.author.isNotBlank()) Text(theme.author, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        ThemeFormIcons(theme.forms, 16.dp)
        Spacer(Modifier.width(12.dp))
        when (state) {
            MarketThemeState.INSTALLED -> Text("已安装", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            MarketThemeState.NOT_INSTALLED -> ThemeInstallButton("获取", theme.name, !busy, onInstall)
            MarketThemeState.UPDATE -> ThemeInstallButton("更新", theme.name, !busy, onInstall)
        }
    }
}

/** 列表里的获取、更新按钮，点了直接下载；整行其余位置打开详情。 */
@Composable
private fun ThemeInstallButton(label: String, name: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick, Modifier.semantics { contentDescription = "$label$name" }, enabled = enabled, shape = CircleShape,
        color = colors.primary.copy(alpha = if (enabled) .14f else .06f),
        contentColor = colors.primary.copy(alpha = if (enabled) 1f else .38f)) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** GitHub 头像；没有账号或还没加载出来时显示作者名首字。头像就绪后淡入，不先闪空白。 */
@Composable
internal fun ThemeAuthorAvatar(theme: MarketTheme, size: Dp) {
    val bitmap by rememberArtworkBitmap(theme.avatarUrl, maxSide = 96)
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center) {
        Crossfade(bitmap, animationSpec = musicMotion(320), label = "主题作者头像") { image ->
            if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(theme.author.ifBlank { theme.name }.take(1), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private class FormSlot(val forms: Set<String>, val icon: ImageVector, val rotation: Float)

/** 固定四个位置：手机竖屏、手机横屏、平板竖屏、平板横屏（平板图标转 90°）。不支持的形态淡显，行与行之间对齐。 */
private val FORM_SLOTS = listOf(
    FormSlot(setOf("phonePortrait"), Icons.Outlined.StayCurrentPortrait, 0f),
    FormSlot(setOf("phoneLandscape", "phoneLandscapeReverse"), Icons.Outlined.StayCurrentLandscape, 0f),
    FormSlot(setOf("tabletPortrait"), Icons.Outlined.TabletAndroid, 0f),
    FormSlot(setOf("tabletLandscape"), Icons.Outlined.TabletAndroid, 90f),
)

@Composable
internal fun ThemeFormIcons(forms: Set<String>, size: Dp, modifier: Modifier = Modifier) {
    val label = "支持" + playerStyleFormsLabel(forms)
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(size / 4)) {
        val tint = MaterialTheme.colorScheme.onSurfaceVariant
        FORM_SLOTS.forEach { slot ->
            Icon(slot.icon, null, Modifier.size(size).rotate(slot.rotation),
                tint = tint.copy(alpha = if (slot.forms.any(forms::contains)) 1f else .22f))
        }
    }
}
