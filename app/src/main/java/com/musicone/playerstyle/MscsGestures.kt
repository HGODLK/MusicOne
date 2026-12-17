package com.musicone.playerstyle

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics

/** 自带点击或滑动的元素：声明的操作要先于它们自己的点击判定。 */
private val MSCS_SELF_HANDLING = setOf("progress", "volume", "lyrics", "favorite", "queue", "menu", "settings", "quality",
    "previous", "next", "playMode", "queueList")

/** 只有声明过的手势才会挂上监听；没有声明的元素与原来完全一样。 */
@Composable
internal fun mscsGestureModifier(type: String, extras: MscsElementExtras, env: MscsEnvironment, onTap: () -> Unit): Modifier {
    val latest by rememberUpdatedState(extras.gestures)
    val latestTap by rememberUpdatedState(onTap)
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    // 点击动画不需要声明操作也能触发。
    val tapMotion = extras.motions.any { it.trigger == "tap" }
    if (extras.gestures.isEmpty() && !tapMotion && extras.drag == null) return Modifier
    val declared = extras.gestures.keys
    val takesOver = type in MSCS_SELF_HANDLING
    fun fire(gesture: MscsGesture) {
        if (!env.context.transition.interactive) return
        if (gesture == MscsGesture.LONG_PRESS) env.router.held = true
        if (gesture == MscsGesture.TAP) latestTap()
        latest[gesture]?.let { env.perform(it, coordinates[0]) }
    }
    val base = Modifier.onGloballyPositioned { coordinates[0] = it }
    val spoken = if (MscsGesture.TAP !in declared || takesOver) base
        else base.semantics { onClick { fire(MscsGesture.TAP); true } }
    val routed = if (extras.drag == null && declared.none { it.name.startsWith("SWIPE_") }) spoken
        else spoken.pointerInput(env, extras.drag) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                env.router.hits += MscsHit(extras.drag, size, latest, coordinates[0])
            }
        }
    if (!tapMotion && declared.none { it == MscsGesture.TAP || it == MscsGesture.DOUBLE_TAP || it == MscsGesture.LONG_PRESS }) return routed
    return routed.pointerInput(declared, tapMotion, takesOver) {
        mscsGestures(declared, observesTap = tapMotion, takesOver, ::fire)
    }
}

/** 播控和进度条：宿主默认的整页手势不从这里起手。 */
internal val MSCS_CONTROL_TYPES = setOf("controls", "playPause", "previous", "next", "playMode", "progress", "volume")

/** 按下时告诉页面手指落在哪类元素上。 */
internal fun Modifier.mscsTouchZone(type: String, router: MscsDragRouter?): Modifier {
    if (router == null || type !in MSCS_CONTROL_TYPES && type != "lyrics" && type != "queueList") return this
    return pointerInput(router, type) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            when (type) {
                "lyrics" -> router.onLyrics = true
                "queueList" -> router.onList = true
                else -> {
                    router.onControls = true
                    if (type == "progress") router.onProgress = true
                    if (type == "volume") router.onVolume = true
                }
            }
        }
    }
}

/** 闲置时看得见的按钮第一下就生效；封面、歌词和闲置时淡掉的按钮，第一下只负责唤醒。 */
internal fun mscsWakesOnly(type: String, opacity: Float, activeStates: List<String>): Boolean =
    type == "artwork" || type == "lyrics" || type == "queueList" ||
        opacity < .1f && activeStates.any { "idle" in mscsConditionTerms(it) }

internal fun Modifier.mscsIdleGate(env: MscsEnvironment, wakesOnly: Boolean): Modifier =
    if (!wakesOnly) this else pointerInput(env) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!env.router.waking) return@awaitEachGesture
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                // 变成拖动时照常交给切歌、下拉收起等手势。
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                if (!change.pressed) { change.consume(); break }
            }
        }
    }

private enum class MscsPress { UP, CANCELLED }

/**
 * takesOver：在事件到达元素自身之前判定，只在真正成立时吃掉抬手，元素自己的按压反馈和滑动不受影响。
 * 其余元素在子元素之后判定，分组里的按钮优先于分组自己的声明。
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.mscsGestures(declared: Set<MscsGesture>,
    observesTap: Boolean, takesOver: Boolean, fire: (MscsGesture) -> Unit) {
    val pass = if (takesOver) PointerEventPass.Initial else PointerEventPass.Main
    val ownsTap = MscsGesture.TAP in declared
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = !takesOver, pass = pass)
        if (!takesOver && ownsTap) down.consume()
        val press = if (MscsGesture.LONG_PRESS in declared)
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitPress(down.id, down.position, pass, ownsTap) }
        else awaitPress(down.id, down.position, pass, ownsTap)
        when (press) {
            null -> {
                fire(MscsGesture.LONG_PRESS)
                // 长按已经生效，抬手前的事件都不再交给别人。
                do { val event = awaitPointerEvent(PointerEventPass.Initial); event.changes.forEach { it.consume() } }
                while (event.changes.any { it.pressed })
            }
            MscsPress.CANCELLED -> Unit
            MscsPress.UP -> {
                if (MscsGesture.DOUBLE_TAP !in declared) {
                    if (ownsTap || observesTap) fire(MscsGesture.TAP)
                    return@awaitEachGesture
                }
                val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
                    awaitFirstDown(requireUnconsumed = false, pass = pass)
                }
                if (second == null) { if (ownsTap || observesTap) fire(MscsGesture.TAP); return@awaitEachGesture }
                second.consume()
                if (awaitPress(second.id, second.position, pass, consumeUp = true) == MscsPress.UP) fire(MscsGesture.DOUBLE_TAP)
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitPress(id: PointerId, origin: Offset, pass: PointerEventPass,
    consumeUp: Boolean): MscsPress {
    while (true) {
        val event = awaitPointerEvent(pass)
        val change = event.changes.firstOrNull { it.id == id } ?: return MscsPress.CANCELLED
        if (pass == PointerEventPass.Main && change.isConsumed || event.changes.count { it.pressed } > 1) return MscsPress.CANCELLED
        if (!change.pressed) {
            if (consumeUp) change.consume()
            return MscsPress.UP
        }
        val moved = change.position - origin
        if (moved.getDistance() <= viewConfiguration.touchSlop) continue
        return MscsPress.CANCELLED
    }
}
