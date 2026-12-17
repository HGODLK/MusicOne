package com.musicone.playerstyle

import android.content.res.Configuration
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musicone.SettingsEntryRow
import com.musicone.isPhonePlayerConfiguration

@Composable
internal fun PlayerManagerEntry(mainId: String, styles: List<PlayerStyle>, onOpen: () -> Unit) {
    val config = LocalConfiguration.current
    val slot = playerSlot(isPhonePlayerConfiguration(config), config.orientation == Configuration.ORIENTATION_LANDSCAPE)
    val selected = playerManagerChoice(styles, mainId, slot)
    SettingsEntryRow("播放器管理", "", trailing = {
        Text(selected.name, Modifier.widthIn(max = (config.screenWidthDp * .4f).dp), maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
        Text(" ›", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }, onClick = onOpen)
}
