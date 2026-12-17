package com.musicone.playerstyle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
internal fun PlayerSettingsDialog(style: PlayerStyle, onBack: () -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { PlayerStyleSettings(style, onBack = onBack) }
    }
}

@Composable
internal fun PlayerStyleSettings(style: PlayerStyle, bottomInset: Dp = 0.dp, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val manifest by produceState<JSONObject?>(null, style) {
        try { value = requireNotNull(style.load).invoke().manifest }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { onBack() }
    }
    manifest?.let { MscsPreferences(style.key, it, bottomInset, onBack) }
}
