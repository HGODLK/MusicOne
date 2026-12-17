package com.musicone.playerstyle

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import com.musicone.playerpage.PlayerAudioLevels
import com.musicone.playerpage.PlayerTilt

/**
 * 页面从设备读取的值。真页面不提供，直接跟随设备；不在屏幕上的渲染全部给定，
 * 这样既不受当前窗口影响，也不会启动频谱分析和传感器。
 */
internal class MscsFixedHost(val screenCornerDp: Float,
    /** 挖孔在竖屏窗口里的位置（像素），没有挖孔为空。 */
    val cutout: Rect?, val audio: PlayerAudioLevels, val tilt: PlayerTilt,
    /** 离屏预览截图时给定的自然过渡进度（0～1）；常态为 0。 */
    val autoMixProgress: Float = 0f)

internal val LocalMscsFixedHost = staticCompositionLocalOf<MscsFixedHost?> { null }

/** 元素画布给每个元素加的标记，检查布局时据此在语义树里认出是哪个元素。 */
internal const val MSCS_ELEMENT_TAG = "mscs:"
