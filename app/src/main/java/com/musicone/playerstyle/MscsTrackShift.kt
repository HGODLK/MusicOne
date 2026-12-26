package com.musicone.playerstyle

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.musicone.ExperiencePreferences
import com.musicone.PlayerHighFrameRateWhile
import com.musicone.TrackTransitionDirection
import com.musicone.musicSpring
import kotlinx.coroutines.flow.collectLatest

/** 切歌过渡进度，任何元素都能用 bind 读取。 */
internal const val MSCS_TRACK_SHIFT = "@track.shift"

/** 连着切时最多攒两首的距离，与滑动封面一致。 */
private const val MAX_SHIFT = 2f

/** 换到下一首从 1 走到 0，上一首从 -1 走到 0；还没走完又换歌时从当前位置续上。 */
internal fun mscsTrackShiftStart(current: Float, direction: TrackTransitionDirection): Float =
    (current + if (direction == TrackTransitionDirection.PREVIOUS) -1f else 1f).coerceIn(-MAX_SHIFT, MAX_SHIFT)

/**
 * 当前这首歌离“就位”还差多少，单位是一首歌的距离，停稳为 0。
 * 页面里有自己走切歌动画的封面时直接读它的位置，手指拖动、自然过渡与封面永远是同一个数；
 * 没有这样的封面时由宿主按默认节奏走，两条路同一时刻只有一条生效。
 */
@Stable
internal class MscsTrackShift {
    private val sources = mutableStateListOf<() -> Float>()
    private var own by mutableFloatStateOf(0f)
    var moving by mutableStateOf(false)
        private set

    val driven: Boolean get() = sources.isNotEmpty()
    val value: Float get() = sources.firstOrNull()?.invoke() ?: own

    fun attach(source: () -> Float) { sources += source }

    fun detach(source: () -> Float) { sources -= source }

    fun rest() {
        own = 0f
        moving = false
    }

    suspend fun run(direction: TrackTransitionDirection) {
        moving = true
        try {
            Animatable(mscsTrackShiftStart(own, direction), visibilityThreshold = .001f)
                .also { own = it.value }
                .animateTo(0f, musicSpring(220f, .001f)) { own = value }
        } finally {
            moving = false
        }
    }
}

/** 没有封面带动时的默认节奏；只有布局用到这项数据才启动。 */
@Composable
internal fun MscsTrackShiftDriver(env: MscsEnvironment) {
    val shift = env.trackShift
    LaunchedEffect(env) {
        var previous = env.trackKey
        snapshotFlow { env.trackKey }.collectLatest { key ->
            if (key == previous) return@collectLatest
            val first = previous == null
            previous = key
            // 收起时换的歌直接就位，下次展开不补播。
            if (first || shift.driven || !env.visible || ExperiencePreferences.options.reduceMotion) shift.rest()
            else shift.run(env.playback.rapidTrackSwitch.presentation.value?.direction
                ?: env.playback.state.value.trackTransitionDirection)
        }
    }
    PlayerHighFrameRateWhile { shift.moving }
}
