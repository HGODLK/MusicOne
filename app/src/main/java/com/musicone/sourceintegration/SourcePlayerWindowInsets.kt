package com.musicone.sourceintegration
import com.musicone.playerpage.*

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.LayoutDirection
import com.musicone.phonePlayerLandscapePadding

/** 从宿主窗口读系统安全边距并按旋转方向映射好，直接交给自建播放页使用。 */
@Composable
internal fun sourcePlayerSafeDrawingInsets(rotation: Int): PlayerPageInsets {
    val padding = phonePlayerLandscapePadding(rotation)
    return PlayerPageInsets(
        padding.calculateLeftPadding(LayoutDirection.Ltr), padding.calculateTopPadding(),
        padding.calculateRightPadding(LayoutDirection.Ltr), padding.calculateBottomPadding(),
    )
}
