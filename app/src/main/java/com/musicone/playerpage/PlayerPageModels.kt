package com.musicone.playerpage

import androidx.compose.ui.unit.Dp

/**
 * 宿主播放页状态模型：供 MSCS 渲染与宿主动效共用，不再属于公开 SDK。
 * 字段语义与迁移前保持一致，仅改名为宿主内部类型。
 */
internal data class PlayerPageOpening(
    val durationMillis: Int,
    val barParticipates: Boolean,
    val sharedElements: Set<PlayerSharedElement>,
    val pageFade: Boolean = true,
    val sharedOnClose: Boolean = false,
    val sharedScale: Map<PlayerSharedElement, PlayerSharedScale> = emptyMap(),
    val artworkCornerDp: Float = 0f,
    val glass: Boolean = false,
    val barCrossfade: Boolean = false,
) {
    constructor(durationMillis: Int, barParticipates: Boolean, sharedElements: Set<PlayerSharedElement>) :
        this(durationMillis, barParticipates, sharedElements, pageFade = true)
}

internal enum class PlayerSharedElement { ARTWORK, TITLE, ARTIST, PLAY_PAUSE }

/** STRETCH 宽高分别按两端包围盒缩放；UNIFORM 按高度比等比缩放并横向裁到两端宽度之间，文字不变形。 */
internal enum class PlayerSharedScale { STRETCH, UNIFORM }

internal enum class PlayerPageForm { PHONE_PORTRAIT, PHONE_LANDSCAPE, TABLET }

/** 已转换到页面朝向的绝对安全边距；内容按四边避让，背景仍可铺满页面。 */
internal data class PlayerPageInsets(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp)

internal data class PlayerPageTimeline(
    val trackId: String,
    val positionMs: Long,
    val durationMs: Long,
    val generation: Long,
    val advancing: Boolean,
)

internal data class PlayerPageTransition(
    val progress: Float,
    val opening: Boolean,
    val interactive: Boolean,
    val reduceMotion: Boolean,
)
