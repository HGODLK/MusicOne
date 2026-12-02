package com.musicone

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

/** “播放行为”里的自然过渡开关，仅保存在本机，默认关闭。 */
@Composable
internal fun AutoMixSettings() {
    val context = LocalContext.current
    remember(context) { AutoMixPreferences.initialize(context); true }
    val enabled by AutoMixPreferences.enabled.collectAsState()
    // 与 USB 独占互斥：打开时自动关闭 USB 独占（见 PlaybackExclusiveSettings），开关不置灰
    SettingsSwitchRow("自然过渡",
        "根据节拍与人声衔接下一首，不同曲风表现有所差异；开启后杜比全景声与 USB 独占输出不可用",
        enabled, onChange = ::setAutoMixEnabledExclusive)
}
