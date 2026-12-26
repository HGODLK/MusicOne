package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * 回到前台时可以整页重建的设置页。
 * 其余页面有未保存的输入、多选，或正在等系统文件选择器的结果，重建会丢，不要直接加进来。
 */
internal val SettingsDestination.rebuildsAfterBackground: Boolean
    get() = when (this) {
        SettingsDestination.SETTINGS, SettingsDestination.LISTENING_STATS,
        SettingsDestination.SOURCES, SettingsDestination.MUSIC_LIBRARY -> true
        else -> false
    }

/**
 * 离开过前台后把内容整个拆掉再建一次：部分机型（如华为）锁屏后会回收画面，旧图层逐个重绘仍可能是空白。
 * 必须先拆一帧再建，[androidx.compose.runtime.saveable.SaveableStateHolder] 才来得及存下滚动位置等状态；
 * 中间这一帧由外层页面底色垫着。
 */
@Composable
internal fun RebuildAfterBackground(enabled: Boolean, content: @Composable () -> Unit) {
    var stopped by remember { mutableStateOf(false) }
    var attached by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopped = true }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stopped && enabled) attached = false
        stopped = false
    }
    if (attached) content() else LaunchedEffect(Unit) { attached = true }
}
