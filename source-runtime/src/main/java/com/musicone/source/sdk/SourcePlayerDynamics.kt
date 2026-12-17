// 旧版自建播放页二进制空壳：仅供已编译旧音源包加载、校验和构造时链接，宿主不再查询或调用。
// 新音源不得使用；正式契约见音源清单 players 字段。
package com.musicone.source.sdk

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 宿主经典播放页动效能力入口。由宿主的播放页上下文按需实现；
 * 旧宿主没有实现时 [dynamicsOrNull] 返回 null，音源包应自行降级。
 */
interface SourcePlayerDynamicsAccess {
    val dynamics: SourcePlayerDynamics
}

/**
 * 宿主经典播放页动效。所有状态都直接读取原生播放页正在使用的同一份运行对象，
 * 计算函数直接复用经典实现，不维护第二套近似参数。状态可在组合、布局、绘制阶段读取。
 */
interface SourcePlayerDynamics {
    /** 歌词开合窗口位置、页眉进度、入场进度与模糊保护。 */
    val lyrics: SourcePlayerLyricsDynamics

    /** 在当前组合中取得文字接力工具，录制标题/歌手真实绘制帧，供飞行或落点回放同一帧。 */
    @Composable
    fun rememberTextRelay(): SourcePlayerTextRelay

    /** 创建与经典进度条相同的入场状态：从打开请求计时 278ms 后以 musicMotion(360) 追到 1。 */
    @Composable
    fun progressEntrance(switching: Boolean = false, lyricSeekRevision: Long? = null): SourcePlayerProgressEntrance

    /** 经典队列“下一首播放”插队飞行与队列行几何。 */
    val queue: SourcePlayerQueueDynamics

    /** 经典封面流动色场：十六色团路径、共享相位与换色扫动。 */
    val atmosphere: SourcePlayerAtmosphereDynamics

    /** 经典进度条入场从打开请求起的剩余延时（毫秒），与宿主 playerProgressEntranceDelayMs 同源。 */
    fun progressEntranceDelayMs(requestedAtNanos: Long, nowNanos: Long): Long
}

/** 与经典 LyricBlurProtection 同源：focusBottom 是焦点段落底部（根坐标 px），allowWidening 控制上扩模糊是否受保护。 */
data class SourcePlayerLyricBlurProtection(
    val focusBottom: Float?,
    val allowWidening: Boolean,
) {
    companion object {
        /** 交接或布局未稳定时沿用原过渡带，不允许上扩。 */
        val HANDOFF = SourcePlayerLyricBlurProtection(null, false)
    }
}

/** 上拉歌词时先滚列表还是直接收起的拆分结果，与经典 LyricsTopPullSplit 同源。 */
data class SourcePlayerLyricsTopPullSplit(val progress: Float, val list: Float)

/** 歌词动效当前值的完整快照，字段含义与 [SourcePlayerLyricsDynamics] 同名属性一致。 */
data class SourcePlayerLyricsDynamicsSnapshot(
    val style: SourcePlayerLyricsStyle,
    val opened: Boolean,
    val panelAttached: Boolean,
    val lyricsProgress: Float,
    val headerProgress: Float,
    val entranceProgress: Float,
    val entranceAlpha: Float,
    val windowOffsetPx: Float,
    val windowVelocityPxPerSecond: Float,
    val lyricsVelocity: Float,
    val headerVelocity: Float,
    val dragTravelPx: Float,
    val controlsSpacePx: Float,
    val compactHeightPx: Float,
    val softnessPx: Float,
    val dragging: Boolean,
    val draggingTowardClose: Boolean,
    val moving: Boolean,
    val blurProtection: SourcePlayerLyricBlurProtection,
)

/**
 * 自建播放页所用歌词开合状态，直接读取宿主 SourcePlayerLyricsController / PhoneLyricsMotion。
 * 竖屏与横屏/双栏的窗口位移、入场进度差异已由宿主按当前形态折算到属性里。
 */
interface SourcePlayerLyricsDynamics {
    val style: SourcePlayerLyricsStyle
    val opened: Boolean
    val panelAttached: Boolean
    /** 歌词窗口实际进度（0 关闭，1 打开）。 */
    val lyricsProgress: Float
    /** 顶部页眉实际进度；竖屏时先软停再由歌词带动。 */
    val headerProgress: Float
    /** 当前形态实际使用的入场空间进度；竖屏按窗口剩余位移折算，横屏/双栏直接取歌词进度。 */
    val entranceProgress: Float
    /** 歌词窗口入场透明度，准备超时淡入期间小于 1。 */
    val entranceAlpha: Float
    /** 包页面歌词窗口当前真实位移（px），与宿主 Panel 的图层平移同源。 */
    val windowOffsetPx: Float
    /** 与 windowOffsetPx 配套的窗口速度（px/s）。 */
    val windowVelocityPxPerSecond: Float
    val lyricsVelocity: Float
    val headerVelocity: Float
    val dragTravelPx: Float
    val controlsSpacePx: Float
    /** 开合路径捕获的紧凑段落高度（px）。 */
    val compactHeightPx: Float
    /** 开合路径捕获的软停长度（px）。 */
    val softnessPx: Float
    val dragging: Boolean
    val draggingTowardClose: Boolean
    /** 是否正在拖动或任一条弹簧尚未到位。 */
    val moving: Boolean
    /** 当前焦点段落底部保护；读取前应确保宿主歌词面板已挂载并上报布局。 */
    val blurProtection: SourcePlayerLyricBlurProtection

    /** 一次性读取全部字段，便于在同一绘制帧内保持数值一致。 */
    fun snapshot(): SourcePlayerLyricsDynamicsSnapshot

    /** 拖动中歌词进度映射到页眉进度，复用经典 lyricsDragHeaderProgress。 */
    fun headerProgressDuringDrag(progress: Float, start: Float, header: Float): Float

    /** 拖动松手时页眉速度映射，复用经典 lyricsDragHeaderVelocity。 */
    fun headerVelocityDuringDrag(progress: Float, start: Float, header: Float, velocity: Float): Float

    /** 关闭端点完全越过舞台底边的窗口行程，复用经典 phoneLyricsWindowTravel。 */
    fun windowTravel(height: Int, header: Int, topExtension: Int, topBuffer: Int = 0): Float

    /** 歌词窗口顶部坐标，复用经典 phoneLyricsWindowTop。 */
    fun windowTop(height: Int, header: Int, topExtension: Int, progress: Float, prewarming: Boolean,
        topBuffer: Int = 0, windowOffsetPx: Float? = null): Int

    /** 页眉让位时的窗口空间偏移补偿，复用经典 phoneLyricsSpatialWindowOffset。 */
    fun windowOffset(travel: Float, lyrics: Float, header: Float, compactHeight: Float, softness: Float): Float

    /** 按窗口实际位移计算的入场空间进度，复用经典 phoneLyricsEntranceProgress。 */
    fun entranceProgressAt(offsetPx: Float, travelPx: Float): Float

    /** 前两段是否都足够短以整体保留，复用经典 phoneLyricsCompactHeight。 */
    fun compactHeight(first: Float, second: Float?, spacing: Float, firstShortHeight: Float,
        secondShortHeight: Float?, tolerance: Float): Float

    /** 模糊下沿保护后的起点，复用经典 playerControlsBlurStart；protection 为 null 时保持原宽度。 */
    fun blurStart(boundary: Float, originalHeight: Float, widenedHeight: Float,
        protection: SourcePlayerLyricBlurProtection?, focusGap: Float): Float

    /** 模糊采样窗口容量，复用经典 lyricBlurSampleCapacity。 */
    fun blurSampleCapacity(maxBandHeight: Float, height: Float, radius: Float): Float

    /** 固定容量采样窗口起点，复用经典 lyricBlurSampleOrigin。 */
    fun blurSampleOrigin(top: Float, capacity: Float, height: Float): Float

    /** 上拉歌词先滚列表再收起的距离拆分，复用经典 lyricsTopPullSplit。 */
    fun topPullSplit(delta: Float, progress: Float, travel: Float, atTop: Boolean): SourcePlayerLyricsTopPullSplit

    /** 横屏歌词到顶后的净下拉距离，复用经典 landscapeLyricsTopPullDistance。 */
    fun landscapeTopPullDistance(pulled: Float, delta: Float, atTop: Boolean): Float
}

/** 文字接力的两个经典槽位，对应宿主 PageMotion 的 title / subtitle 锚点。 */
enum class SourcePlayerTextRelaySlot { TITLE, SUBTITLE }

/** 已录制的文字真实绘制帧；尚未录制时为 null。尺寸使用像素。 */
data class SourcePlayerTextRelayFrame(
    val stableId: String,
    val title: String,
    val artists: String,
    val width: Int,
    val height: Int,
)

/**
 * 经典播放页文字接力：标题/歌手在滚动或跑马灯时持续录制真实绘制图层，
 * 飞行或落点阶段由 [Snapshot] 按同一帧等比绘制，避免动画期间重新排版跳动。
 */
interface SourcePlayerTextRelay {
    /** 读取已录制帧；未录制时为 null。 */
    fun frame(slot: SourcePlayerTextRelaySlot): SourcePlayerTextRelayFrame?

    /**
     * 持续录制 [content] 的真实绘制内容，并更新 [frame]。
     * [flying] 为 true 时只录制不直接绘制，由 [Snapshot] 接管画面；与经典 playerTextHandoffCapture 一致。
     */
    @Composable
    fun Capture(slot: SourcePlayerTextRelaySlot, modifier: Modifier = Modifier, flying: Boolean = false,
        content: @Composable () -> Unit)

    /** 按目标高度等比回放已录制帧，复用经典 PlayerTextHandoffSnapshot。 */
    @Composable
    fun Snapshot(slot: SourcePlayerTextRelaySlot, modifier: Modifier = Modifier)

    /** 转场收尾宽度尚未收敛时临时裁剪真实文字；传 null 恢复完整宽度。 */
    fun setClipWidth(slot: SourcePlayerTextRelaySlot, width: Float?)

    /** 当前临时裁剪宽度；没有时为 null。 */
    fun clipWidth(slot: SourcePlayerTextRelaySlot): Float?
}

/** 进度条入场绘制系数，与经典 PlayerProgressEntranceState 同源。 */
interface SourcePlayerProgressEntrance {
    /** 入场绘制系数（0～1），乘到实时播放进度上；时间文字与跳转不受影响。 */
    val value: Float
    /** 本轮是否仍在等待或动画中。 */
    val running: Boolean
    /** 用户操作、换曲或歌词 seek 时立即结束本轮入场。 */
    fun cancel()
}

/** 经典队列插队行的临界阻尼飞行状态（PlayerQueueFlight 的包装）。 */
interface SourcePlayerQueueFlight {
    /** 当前纵坐标（px），由宿主每帧推进；读取于绘制阶段会自动订阅更新。 */
    val position: Float
    /** 推进一帧并保留速度；immediate 为 true 时直接落到 target（减弱动效）。 */
    fun advance(target: Float, seconds: Float, immediate: Boolean = false)
}

/** 经典队列动效与几何计算。 */
interface SourcePlayerQueueDynamics {
    /** 创建与经典队列“下一首播放”相同的飞行状态（刚度 240 临界阻尼）。 */
    fun flight(initial: Float): SourcePlayerQueueFlight

    /** 飞行副本是否已完全离开视口，复用经典 queueRowOutsideViewport。 */
    fun rowOutsideViewport(top: Float, height: Int, viewportHeight: Int): Boolean

    /** 队列重排后的目标纵坐标，复用经典 queueReorderDestination。 */
    fun reorderDestination(naturalTop: Float?, upward: Boolean, viewportHeight: Int,
        rowHeight: Int, scrollShift: Float): Float

    /** 经典队列开合进场时长（PlayerQueueEnterAnimation），单位毫秒。 */
    val enterDurationMs: Int
    /** 经典队列开合退场时长（PlayerQueueExitAnimation），单位毫秒。 */
    val exitDurationMs: Int
    /** 经典队列拖动松手弹簧刚度；减弱动效时退化为 snap 时为 null。 */
    val gestureStiffness: Float?
    /** 经典队列拖动松手弹簧可见阈值；减弱动效时退化为 snap 时为 null。 */
    val gestureVisibilityThreshold: Float?
}

/** 色场视觉方向，对应经典 TrackTransitionDirection。 */
enum class SourcePlayerSweepDirection { NEXT, PREVIOUS }

/** 平面坐标点（px），与 Compose Offset 解耦，便于跨模块传递。 */
data class SourcePlayerAtmospherePoint(val x: Float, val y: Float)

/** 底色渐变在画布中的上下端点。 */
data class SourcePlayerAtmosphereAxis(
    val start: SourcePlayerAtmospherePoint,
    val end: SourcePlayerAtmospherePoint,
)

/** 十六色团之一的确定性运动参数，与经典 AtmosphereBlobMotion 同源。 */
data class SourcePlayerAtmosphereBlob(
    val baseX: Float,
    val baseY: Float,
    val travelX: Float,
    val travelY: Float,
    val diameter: Float,
    val frequencyX: Double,
    val frequencyY: Double,
    val phaseX: Double,
    val phaseY: Double,
)

/** 与宿主共享的经典流动相位状态（PlayerAtmosphereMotionState）。 */
interface SourcePlayerAtmosphereMotion {
    /** 当前相位（弧度，不取模）。 */
    val phase: Double
    /** 推进相位；仅在 canAdvance 为 true 且未开启减弱动效时生效，与经典门控一致。 */
    fun advance(elapsedNanos: Long)
    /** 宿主播放页处于 SHOWN 时才推进。 */
    val canAdvance: Boolean
    /** 完整流动周期（秒）。 */
    val cycleSeconds: Double
}

/** 经典封面流动色场。 */
interface SourcePlayerAtmosphereDynamics {
    /** 经典确定性十六色团路径（atmosphereBlobMotions），整段会话位置不变。 */
    val blobs: List<SourcePlayerAtmosphereBlob>

    /** 在当前组合中取得宿主共享的流动相位状态；宿主 Backdrop 挂载时已由它推进，包不要重复推进。 */
    @Composable
    fun rememberMotion(): SourcePlayerAtmosphereMotion

    /** 使用经典 ArtworkAtmosphereBlobs 绘制十六色团与底色渐变；颜色变化时使用经典静止扫动。 */
    @Composable
    fun AtmosphereBlobs(colors: IntArray, modifier: Modifier = Modifier)

    /** 色团中心坐标，复用经典 atmosphereBlobCenter。 */
    fun blobCenter(blob: SourcePlayerAtmosphereBlob, phase: Double, width: Float, height: Float): SourcePlayerAtmospherePoint

    /** 画布坐标换算为屏幕视觉纵向深度，复用经典 atmosphereVisualDepth。 */
    fun visualDepth(x: Float, y: Float, width: Float, height: Float, rotationDegrees: Int): Float

    /** 视觉上下端点在画布中的位置，复用经典 atmosphereVisualAxis。 */
    fun visualAxis(width: Float, height: Float, rotationDegrees: Int): SourcePlayerAtmosphereAxis

    /** 按时间与深度计算换色缓动进度，复用经典 atmosphereSweepProgress。 */
    fun sweepProgress(elapsedMs: Float, depth: Float, direction: SourcePlayerSweepDirection): Float

    /** 收敛色场亮度，复用经典 softenAtmosphereField。 */
    fun softenField(colors: IntArray, spread: Float): IntArray

    /** 十六色平均值（ARGB），复用经典 averageArtworkColor。 */
    fun averageColor(colors: IntArray): Int

    /** 单次换色时长（毫秒），与经典 ATMOSPHERE_COLOR_DURATION_MS 同源。 */
    val colorDurationMs: Int
    /** 扫动错峰时长（毫秒）。 */
    val sweepStaggerMs: Int
    /** 换色总时长（毫秒）。 */
    val sweepTotalMs: Int
    /** 流动周期（秒）。 */
    val cycleSeconds: Double
    /** 色场亮度收敛幅度（OkLab L）。 */
    val lightnessSpread: Float
}

@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiContext.dynamicsOrNull(): SourcePlayerDynamics? =
    try { (this as? SourcePlayerDynamicsAccess)?.dynamics } catch (_: LinkageError) { null }
