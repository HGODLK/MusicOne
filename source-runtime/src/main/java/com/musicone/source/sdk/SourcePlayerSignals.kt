// 旧版自建播放页二进制空壳：仅供已编译旧音源包加载、校验和构造时链接，宿主不再查询或调用。
// 新音源不得使用；正式契约见音源清单 players 字段。
package com.musicone.source.sdk

import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable

/**
 * 播放页可选读取的实时数据：音乐律动与手机倾斜。宿主只给数据，不提供现成效果。
 * 数值为 Compose 状态，建议在 graphicsLayer 或绘制阶段读取，避免逐帧重组。
 * 页面没有组合进去、暂停播放或用户开启“减少动态效果”时，宿主停止计算并回到 0。
 */
interface SourcePlayerSignalsAccess {
    @Composable fun rememberAudioLevels(): SourcePlayerAudioLevels
    @Composable fun rememberTilt(): SourcePlayerTilt
}

/**
 * 当前听到的声音强弱，均为 0～1，已平滑并按实际播放位置对齐，以近几秒的峰值为满格。
 * 杜比等编码直通时没有可用数据，保持 0。
 */
interface SourcePlayerAudioLevels {
    val level: Float
    val bass: Float
    val mid: Float
    val treble: Float
    /** 频段由低到高，按对数等分 40 Hz～16 kHz。 */
    val bandCount: Int
    fun band(index: Int): Float
}

/**
 * 手机倾斜量，-1～1，已按当前画面方向换算并平滑；约 25° 为满格，保持同一姿势几秒后回到 0。
 * x 右侧压低为正，y 顶部向后倒为正。没有传感器时保持 0。
 */
interface SourcePlayerTilt {
    val x: Float
    val y: Float
}

/** 播放页可选读取的屏幕外形；均为 Compose 状态，分屏、转屏后随窗口更新。 */
interface SourcePlayerScreenAccess {
    /** 屏幕四角的圆角；直角屏、分屏或取不到时为 0。 */
    val screenCorner: Dp
    /** 挖孔在播放页坐标中的位置，手机横屏已换算好方向；没有挖孔时为 null。 */
    val screenCutout: DpRect?
}

/** 播放页可选读取的当前时间，以及宿主横屏页的现成时钟。页面没有显示时停走。 */
interface SourcePlayerClockAccess {
    /** smooth 为 true 时逐帧更新，适合连续扫过的秒针；否则每秒更新一次。 */
    @Composable fun rememberClock(smooth: Boolean): SourcePlayerClock
    /** 宿主的数字时钟，字号随 modifier 给的大小变化，必须有确定的宽高；color 为 null 时按封面自动配色。 */
    @Composable fun Clock(modifier: Modifier, color: Color?)
}

/** 当前时间。三个 Turn 是表盘上转过的圈数，0～1，走满一圈回到 0；建议在图层或绘制阶段读取。 */
interface SourcePlayerClock {
    val epochMillis: Long
    /** 十二小时一圈。 */
    val hourTurn: Float
    val minuteTurn: Float
    val secondTurn: Float
}

/** 播放队列里的指定歌曲；由宿主的 actions 对象按需实现，歌曲取自 [SourcePlayerQueueSnapshot.upcoming]。 */
interface SourcePlayerQueuePlayActions {
    /** 歌曲已不在队列中或页面不可操作时返回 false。 */
    fun playQueueTrack(track: SourceTrackDetails): Boolean
}

@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiContext.signalsOrNull(): SourcePlayerSignalsAccess? =
    try { this as? SourcePlayerSignalsAccess } catch (_: LinkageError) { null }

@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiActions.queuePlayOrNull(): SourcePlayerQueuePlayActions? =
    try { this as? SourcePlayerQueuePlayActions } catch (_: LinkageError) { null }

@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiContext.clockOrNull(): SourcePlayerClockAccess? =
    try { this as? SourcePlayerClockAccess } catch (_: LinkageError) { null }

@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiContext.screenOrNull(): SourcePlayerScreenAccess? =
    try { this as? SourcePlayerScreenAccess } catch (_: LinkageError) { null }
