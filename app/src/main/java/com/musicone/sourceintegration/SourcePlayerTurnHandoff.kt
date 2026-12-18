package com.musicone.sourceintegration

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.musicone.PhonePlayerFlightRotation
import com.musicone.PhonePlayerTurn

/**
 * 转屏途中收起时，把还没转完的姿态交给开合飞行，与内置页一致：
 * 先定住转向，再从眼前的位置直接飞回播放条，不让两段动画各走各的。
 */
@Stable
internal class SourcePlayerTurnHandoff {
    private var turn by mutableStateOf<PhonePlayerTurn?>(null)
    private var keys: (String) -> String? = { it }

    /** 转屏未结束；此时开始收起需要整页轮廓参与。 */
    val turning get() = turn?.isTurning == true

    /** keys 把封面、歌名、歌手、播放键换算成这次转向登记用的键，没有对应元素时返回 null。 */
    fun attach(turn: PhonePlayerTurn, keys: (String) -> String?) {
        this.keys = keys
        this.turn = turn
    }

    fun detach(turn: PhonePlayerTurn) { if (this.turn === turn) this.turn = null }

    /** 返回 true 表示已接管；没有在转，或本轮已经接管过时不做任何事。 */
    fun begin(flight: PhonePlayerFlightRotation?): Boolean {
        val active = turn ?: return false
        if (flight == null || flight.handoffActive || !active.isTurning) return false
        flight.beginTurnDrag(active, keys)
        // 还在等新布局的元素也一起定住，恢复后再从这里继续转。
        if (active.preparing) active.releasePreparation()
        return true
    }
}

internal val LocalSourcePlayerTurnHandoff = staticCompositionLocalOf<SourcePlayerTurnHandoff?> { null }

/** 联动元素正由开合飞行整体带着走，自身剩余的转屏位移不能再叠加一次。 */
internal val LocalHostElementCarried = staticCompositionLocalOf<(() -> Boolean)?> { null }

/** 元素自己裁外形，飞行层不再裁：阴影、描边和露出边缘的内容才不会在起飞那一刻被切掉。 */
internal val LocalHostElementSelfClip = staticCompositionLocalOf { false }

/** 开合途中此刻该有的圆角（像素）；停稳后返回 null，由元素用自己的外形。 */
internal val LocalHostElementCorner = staticCompositionLocalOf<(() -> Float?)?> { null }

/** 飞向播放条途中外框横竖各缩放了多少；封面不是正方形时，画面据此裁切而不是跟着压扁。 */
internal val LocalHostElementStretch = staticCompositionLocalOf<(() -> Offset?)?> { null }

/** [corner] 按较小的一边折算；换成两个方向各自的半径，缩放后看到的仍是正圆角。 */
internal fun hostFlightRadius(corner: Float, stretch: Offset?): CornerRadius {
    if (stretch == null || stretch.x <= 0f || stretch.y <= 0f) return CornerRadius(corner)
    val least = minOf(stretch.x, stretch.y)
    return CornerRadius(corner * least / stretch.x, corner * least / stretch.y)
}

/** 飞行途中外框经 [stretch] 缩放后在屏幕上的真实宽高比，供封面按屏幕比例实时 Crop，避免落地时缩放跳变。 */
internal fun hostFlightAspectRatio(containerSize: androidx.compose.ui.geometry.Size, stretch: Offset?): Float? {
    if (stretch == null || stretch.x <= 0f || stretch.y <= 0f ||
        containerSize.width <= 0f || containerSize.height <= 0f) return null
    return (containerSize.width * stretch.x) / (containerSize.height * stretch.y)
}

/** 画面反向补偿外框的拉伸，等比铺满，多出来的部分由外框裁掉。 */
internal fun hostFlightFill(stretch: Offset?): Offset {
    if (stretch == null || stretch.x <= 0f || stretch.y <= 0f) return Offset(1f, 1f)
    val most = maxOf(stretch.x, stretch.y)
    return Offset(most / stretch.x, most / stretch.y)
}
