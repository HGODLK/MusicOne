package com.musicone.stats

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import com.musicone.HomeLaunchGate
import kotlin.math.*

internal class StoryMotion(first: Slide, initialLaunchMs: Float = 0f) {
    var left by mutableStateOf(Slide(Scene.MARK))
    var right by mutableStateOf(first)
    var ms by mutableFloatStateOf(initialLaunchMs)
    var t by mutableFloatStateOf(0f)
    private val duration get() = when {
        left.scene == Scene.MARK && right.scene == Scene.CALENDAR -> if (right.values.size > 31) 1000 else 716
        left.scene == Scene.MARK && right.scene == Scene.NEW_YEAR -> NEW_YEAR_MS
        left.scene == right.scene -> 280
        left.scene == Scene.NEW_YEAR || right.scene == Scene.NEXT_YEAR -> 950
        right.scene in introScenes -> 540
        right.scene == Scene.WISH -> 800
        left.scene == Scene.CLOCK && right.scene == Scene.SHARE -> 890
        else -> 620
    }
    private suspend fun travel(end: Float) {
        if (t == end) return
        animate(t,end,animationSpec=tween(max(100,(duration*abs(t-end)).roundToInt()),easing=LinearEasing)) { v,_ -> t=v }
        t=end
    }

    suspend fun go(target: Slide, reduce: Boolean) {
        if (reduce) {
            ms=995f
            left=target
            right=target
            t=1f
            return
        }
        if (ms < 995f) {
            var last = withFrameNanos { it }
            val begin = last
            while (ms < 995f) withFrameNanos { now ->
                if (!HomeLaunchGate.process.awaitingSplash || now-begin >= 400_000_000L)
                    ms = min(995f,ms+(now-last).coerceIn(0,34_000_000L)/1_000_000f)
                last = now
            }
        }
        // 反向时沿同一对端点返回。连续跨页时先接完当前笔画。
        if (left == right && target == right) return travel(1f)
        if (target == left) return travel(0f)
        if (target == right) return travel(1f)
        val endpoint = when {
            left.scene == Scene.MARK || t == 1f -> 1f
            t == 0f || target.scene <= left.scene -> 0f
            else -> 1f
        }
        if (t != endpoint) travel(endpoint)
        val current = if (endpoint == 0f) left else right
        if (target.scene < current.scene) {
            right=current
            left=target
            t=1f
            travel(0f)
        } else {
            left=current
            right=target
            t=0f
            travel(1f)
        }
    }
}
