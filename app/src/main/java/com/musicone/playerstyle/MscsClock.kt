package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.musicone.sourceintegration.LocalHostElementStyle

/** 宿主横屏页的时钟；大小跟随元素框。 */
@Composable
internal fun MscsClock(modifier: Modifier) {
    val env = LocalMscsEnvironment.current ?: return
    env.context.clockOrNull()?.Clock(modifier, LocalHostElementStyle.current.color)
}
