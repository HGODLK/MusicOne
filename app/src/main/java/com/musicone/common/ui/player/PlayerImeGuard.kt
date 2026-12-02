package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/**
 * 播放页打开时清掉下层页面（如搜索框）残留的输入焦点并收起输入法：播放页本身没有输入框，
 * 焦点留在被盖住的输入框上时，窗口重新获得焦点（回到前台、WSA 窗口激活等）系统会把输入法弹到播放页上。
 * 只在打开的那一刻清理，之后播放页内菜单自己的输入框（如歌词偏移）正常获得焦点、弹出输入法。
 */
@Composable
internal fun PlayerImeGuard(shown: Boolean) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(shown) {
        if (!shown) return@LaunchedEffect
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
}
