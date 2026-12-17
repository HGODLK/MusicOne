package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.sourceintegration.HostDismissRelease
import com.musicone.gestureReleaseTimeNanos
import com.musicone.awaitOwnedVerticalGesture
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import com.musicone.GestureReleaseVelocity

/** 与经典播放页一致：底部一条和歌词、播控区域不从这里起手收起。 */
internal fun mscsCanDismissFrom(y: Float, height: Float, router: MscsDragRouter?): Boolean =
    y >= 0f && y < height * .82f && router?.onControls != true && router?.onLyrics != true

/**
 * 根页面下拉收起手势，与经典播放页同一套流程：明显向下才接管，接管后一直跟到抬手。
 * 一轮拖动持有同一个 PlayerDismissGestureActions，以 End 或 Cancel 正常收口；旧宿主未实现手势接口时不挂接。
 * [resets] 为真时没有整页路由，由这里负责清空触摸区。
 */
internal fun Modifier.mscsDismissDrag(context: PlayerPageContext, router: MscsDragRouter, resets: Boolean = false): Modifier =
    pointerInput(context, router, resets) {
        awaitEachGesture {
            if (resets) {
                router.pressed()
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            }
            // 主事件阶段才看，里面的元素已经登记好自己是不是播控或歌词。
            val down = if (resets) awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull() ?: return@awaitEachGesture
                else awaitFirstDown(requireUnconsumed = false)
            if (router.onList || !mscsCanDismissFrom(down.position.y, size.height.toFloat(), router)) return@awaitEachGesture
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            val release = GestureReleaseVelocity(down.uptimeMillis, density, stablePlayerSettlement = true)
            var gesture: PlayerDismissGestureActions? = null
            try {
                val end = awaitOwnedVerticalGesture(down, tracker, release, begin = { over ->
                    // 横向和上划都不归这里，立即放手。
                    if (over > 0f && !router.held && !router.blocked)
                        gesture = context.actions.dismissGestureOrNull()?.takeIf { it.dismissDragStart() }
                    gesture != null
                }, move = { gesture?.dismissDrag(it) })
                val ended = gesture
                if (end != null && end.completed && ended != null) {
                    gesture = null
                    val raw = tracker.calculateVelocity().y
                    val intent = release.released(end.timeMillis, raw, true)
                    if (ended is HostDismissRelease) ended.dismissDragReleased(intent,
                        release.settlingVelocity(end.timeMillis, raw, true), viewConfiguration.touchSlop,
                        gestureReleaseTimeNanos(end.timeMillis))
                    else ended.dismissDragEnd(intent)
                }
            } finally {
                // 页面在拖动中途被卸载、旋转或多指打断时补发取消，避免宿主持有的手势状态悬空。
                gesture?.dismissDragCancel()
            }
        }
    }
