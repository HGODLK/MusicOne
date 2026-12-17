package com.musicone.playerstyle

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.musicone.LibraryActionButton
import com.musicone.LocalPlaybackSettingsMenu
import com.musicone.PlaybackSettingsMenuOption

/** 导入按钮连同上下留白的高度，任务提示要让到它上方。 */
internal val PLAYER_IMPORT_BAR_HEIGHT = 76.dp

/** 固定在列表下方的导入入口，单手够得到，不随列表滚动；平板限制宽度。 */
@Composable
internal fun PlayerImportButton(modifier: Modifier) {
    val context = LocalContext.current
    val menu = LocalPlaybackSettingsMenu.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) PlayerTransferSession.importLocal(context, uri)
    }
    LibraryActionButton("导入播放器", {
        menu?.open("导入播放器", origin, listOf(
            PlaybackSettingsMenuOption("从本地导入", false) { picker.launch(arrayOf("*/*")) },
            PlaybackSettingsMenuOption("从 GitHub 导入", false) { PlayerTransferSession.openGitHubForm() },
            PlaybackSettingsMenuOption("测试", false) { PlayerTransferSession.openSamples() },
        ))
    }, modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(min = 56.dp).onGloballyPositioned {
        origin = it.boundsInRoot().topCenter
    }, icon = Icons.Default.Add, enabled = !PlayerTransferSession.busy)
}
