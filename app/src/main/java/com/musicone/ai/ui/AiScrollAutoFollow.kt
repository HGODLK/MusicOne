package com.musicone

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 思考区和执行步骤内部滚动区的自动追底：流式输出期间只要用户没有手动上滑，就连续平滑滚到最底部；
 * 一旦用户手指往上滑立刻停止不抢手势，手动滑回底部后再恢复追底。
 */
@Composable
internal fun rememberAiScrollAutoFollow(scroll: ScrollState, active: Boolean): Modifier {
    val intent = remember(scroll) { AiChatFollowIntent() }
    var followJob by remember(scroll) { mutableStateOf<Job?>(null) }
    val threshold = with(LocalDensity.current) { 32.dp.toPx() }
    fun nearBottom(): Boolean = scroll.maxValue - scroll.value <= threshold
    val connection = remember(scroll, threshold) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    intent.userScroll(available.y)
                    if (!intent.following) followJob?.cancel()
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y < 0f) intent.reachedTail(nearBottom())
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                intent.reachedTail(nearBottom())
                return Velocity.Zero
            }
        }
    }
    LaunchedEffect(scroll, active) {
        if (!active) {
            followJob?.cancel()
            return@LaunchedEffect
        }
        snapshotFlow { Triple(scroll.maxValue, scroll.isScrollInProgress, intent.following) }
            .collect { (max, scrolling, following) ->
                if (!following) followJob?.cancel()
                if (!following || !intent.following || scrolling || scroll.isScrollInProgress) return@collect
                if (followJob?.isActive == true || max <= scroll.value) return@collect
                followJob = launch {
                    scroll.scroll {
                        val motion = AiChatFollowMotion()
                        var previousFrame = withFrameNanos { it }
                        while (intent.following && scroll.value < scroll.maxValue) {
                            val moved = withFrameNanos { now ->
                                val remaining = (scroll.maxValue - scroll.value).coerceAtLeast(0).toFloat()
                                val delta = motion.advance(remaining, now - previousFrame, musicSpring(visibilityThreshold = .5f))
                                previousFrame = now
                                scrollBy(delta)
                            }
                            if (moved == 0f) break
                        }
                    }
                }
            }
    }
    return Modifier.nestedScroll(connection)
}
