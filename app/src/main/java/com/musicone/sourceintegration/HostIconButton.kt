package com.musicone.sourceintegration

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.musicone.musicMotion

/** 播放器关掉水波纹时，按下改用缩放反馈；其余页面保持系统按钮原样。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HostIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit) {
    if (LocalRippleConfiguration.current != null) {
        IconButton(onClick, modifier, enabled, content = content)
        return
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 1f else 0f, musicMotion(if (pressed) 90 else 260), label = "按下缩放")
    IconButton(onClick, modifier.graphicsLayer {
        val scale = 1f - press.value * .16f
        scaleX = scale
        scaleY = scale
    }, enabled, interactionSource = source, content = content)
}
