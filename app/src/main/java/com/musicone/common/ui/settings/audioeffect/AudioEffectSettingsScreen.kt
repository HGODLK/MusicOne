package com.musicone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 均衡器与声道二级设置页，复用本地音乐库同款骨架：宽度 ≥840dp 双栏（左曲线与均衡，右设备、开关、预设、声道与附加项），
 * 其余单栏（设备与开关预设 → 曲线与均衡 → 声道 → 导入导出与设备管理）。
 */
@Composable
internal fun AudioEffectSettingsScreen(onBack: () -> Unit, bottomInset: Dp = 0.dp) {
    val context = LocalContext.current
    remember(context) { AudioEffectStore.initialize(context); true }
    val editor = remember { AudioEffectEditorState() }
    val config = AudioEffectStore.config
    val backdrop = rememberGraphicsLayer()
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    PlaybackSettingsMenuHost(bottomInset = bottomInset) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { hostBounds = it.boundsInRoot() }) {
            Surface(Modifier.fillMaxSize().playerQualityBackdropSnapshot(backdrop, editor.dialog != null),
                color = MaterialTheme.colorScheme.background) {
                BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
                    val wide = maxWidth >= 840.dp
                    val gutter = if (maxWidth >= 600.dp) 32.dp else 20.dp
                    LazyColumn(Modifier.widthIn(max = 1120.dp).fillMaxSize(),
                        contentPadding = PaddingValues(start = gutter, end = gutter, top = 20.dp, bottom = bottomInset + 24.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        item { SettingsHeader("均衡器与声道", onBack) }
                        if (wide) item {
                            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
                                Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                    AudioEffectEqualizerPanel(config, editor)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                    AudioEffectSwitchGroup(config, editor)
                                    AudioEffectBalanceSection(config)
                                    AudioEffectImportExport(config, editor)
                                    AudioEffectDeviceManagement(editor)
                                }
                            }
                        } else {
                            item { AudioEffectSwitchGroup(config, editor) }
                            item { AudioEffectEqualizerPanel(config, editor) }
                            item { AudioEffectBalanceSection(config) }
                            item { AudioEffectImportExport(config, editor) }
                            item { AudioEffectDeviceManagement(editor) }
                        }
                    }
                }
            }
            AudioEffectDialogOverlay(editor, backdrop, hostBounds)
        }
    }
}
