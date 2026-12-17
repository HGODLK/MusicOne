package com.musicone.sourceintegration
import com.musicone.playerpage.*

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.musicone.ExperiencePreferences
import com.musicone.MusicTrack
import com.musicone.PhoneLandscapeClock
import com.musicone.rememberPlayerArtwork
import java.util.TimeZone
import kotlinx.coroutines.delay

private const val SECOND_MS = 1_000L
private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 3_600_000L

/** 指针一圈记作 0～1；[epochMs] 已按时区换成本地时间。 */
internal fun hostClockTurn(epochMs: Long, periodMs: Long): Float = Math.floorMod(epochMs, periodMs).toFloat() / periodMs

@Stable
internal class HostPlayerTime : PlayerClock {
    private var now by mutableLongStateOf(System.currentTimeMillis())
    private val local get() = now + TimeZone.getDefault().getOffset(now)
    override val epochMillis get() = now
    override val hourTurn get() = hostClockTurn(local, HOUR_MS * 12)
    override val minuteTurn get() = hostClockTurn(local, HOUR_MS)
    override val secondTurn get() = hostClockTurn(local, MINUTE_MS)
    fun tick() { now = System.currentTimeMillis() }
}

/** 不可见时停走。[smooth] 为真时逐帧更新，秒针连续扫过；减少动态效果时改为整秒跳。 */
@Composable
internal fun rememberHostPlayerTime(visible: Boolean, smooth: Boolean): HostPlayerTime {
    val time = remember { HostPlayerTime() }
    val frames = smooth && !ExperiencePreferences.options.reduceMotion
    LaunchedEffect(time, visible, frames) {
        while (visible) {
            time.tick()
            if (frames) withFrameNanos { } else delay(SECOND_MS - System.currentTimeMillis() % SECOND_MS + 5L)
        }
    }
    return time
}

/** 复用经典横屏页的时钟；那边按画布宽度定字号，这里由元素框反推。 */
@Composable
internal fun HostPlayerClockFace(visible: Boolean, track: MusicTrack, color: Color?, modifier: Modifier) {
    val artwork = rememberPlayerArtwork(track).value
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val canvas = minOf(maxWidth.value * 2f, maxHeight.value / 1.25f * 736f / 170f)
        if (canvas > 16f) PhoneLandscapeClock(visible, canvas, artwork, Modifier, color)
    }
}
