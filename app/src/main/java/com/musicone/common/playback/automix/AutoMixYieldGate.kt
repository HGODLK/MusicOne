package com.musicone

import android.os.SystemClock
import com.musicone.nativeaudio.automix.AutoMixYieldHook
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * 自然过渡分析的避让闸门：歌词切句、切歌换色这类界面动画进行中（以及即将开始前）分析暂停，
 * 扫光等画面静止期照常进行。界面侧只写入（歌词起点、动画忙碌），控制器写入播放位置锚点，分析侧只读取。
 * 所有方法可跨线程调用；分析侧的非挂起检查（输出端抓取）只读字段、不阻塞。
 */
internal object AutoMixYieldGate {
    /** 忙碌信号结束后再留的余量（弹簧收尾）。 */
    private const val SETTLE_MS = 120L
    /** 单次忙碌信号最多认这么久：挂起在页面隐藏等处迟迟不结束的动画不能一直卡住分析。 */
    private const val BUSY_MAX_MS = 3_000L
    /** 忙碌时的复查间隔。 */
    private const val POLL_MS = 50L
    /** 单次分析累计暂停上限：超过后不再避让，保证赶在切入点之前分析完。 */
    private const val MAX_TOTAL_PAUSE_MS = 30_000L
    /** 单次严格等待（启动、建解码器、模型首次加载）的上限：超时后退回宽松规则，不计入累计暂停。 */
    private const val STRICT_MAX_WAIT_MS = 8_000L
    /** A 剩余不足这么久时不避让（切入点通常在曲末几十秒内）。 */
    private const val DEADLINE_MARGIN_MS = 60_000L
    /** 原生混音检查点之间最长一两百毫秒：每次放行要求接下来至少这么久不碰切句。 */
    private const val MIX_SLICE_MS = 150L
    /** 原生混音阶段单独的避让上限（与解码阶段的预算分开）。 */
    private const val MAX_MIX_PAUSE_MS = 20_000L

    /** 当前显示歌词的切句时刻（媒体毫秒，已扣整行提前量，升序）。owner 区分同时存在的多个歌词窗口。 */
    private class LyricTimeline(val owner: Any, val trackId: String, val switchesMs: LongArray, val ready: Boolean)
    /** 播放位置锚点：atMs 时刻（elapsedRealtime）的媒体位置。 */
    private class Anchor(val trackId: String, val positionMs: Long, val atMs: Long, val playing: Boolean)
    /** 一次分析的避让预算。 */
    class Session internal constructor(val deadlineAtMs: Long) { @Volatile var pausedMs = 0L }

    @Volatile private var lyrics: LyricTimeline? = null
    @Volatile private var anchor: Anchor? = null
    @Volatile private var session: Session? = null
    private val busy = AtomicInteger(0)
    @Volatile private var busyEndedAt = 0L
    @Volatile private var busyStartedAt = 0L

    // —— 界面侧 ——

    fun registerLyrics(owner: Any, trackId: String, switchesMs: LongArray, ready: Boolean = true) {
        lyrics = LyricTimeline(owner, trackId, switchesMs, ready)
    }

    fun clearLyrics(owner: Any) {
        if (lyrics?.owner === owner) lyrics = null
    }

    /**
     * 当前歌的歌词窗口是否已就绪：
     * 无登记（不在歌词页或页面隐藏）→ true；已登记但停在上一首或未就绪（加载中/入场中）→ false。
     */
    fun lyricsSettled(trackId: String): Boolean {
        val timeline = lyrics ?: return true
        if (timeline.trackId != trackId) return false
        return timeline.ready
    }

    /** 包住一段界面动画（歌词滚动一步、背景换色），期间分析暂停；可嵌套，取消时同样结束。 */
    suspend fun <T> busyDuring(block: suspend () -> T): T {
        busyStartedAt = SystemClock.elapsedRealtime()
        busy.incrementAndGet()
        try { return block() } finally {
            busyEndedAt = SystemClock.elapsedRealtime()
            busy.decrementAndGet()
        }
    }

    // —— 控制器（主线程） ——

    fun updateAnchor(trackId: String, positionMs: Long, playing: Boolean) {
        anchor = Anchor(trackId, positionMs, SystemClock.elapsedRealtime(), playing)
    }

    /**
     * 开始一次分析：remainingMs 为 A 剩余时长，不足 DEADLINE_MARGIN_MS 时本次不避让。
     * 返回的凭据交给 endAnalysis：被取消的上一次分析可能晚于新一次才收尾，不能清掉新会话。
     */
    fun beginAnalysis(remainingMs: Long): Any {
        val now = SystemClock.elapsedRealtime()
        MusicOneDiagnostics.flag(DiagFlag.AUTOMIX_ANALYSIS, true)
        return Session(now + (remainingMs - DEADLINE_MARGIN_MS).coerceAtLeast(0L)).also { session = it }
    }

    fun endAnalysis(token: Any) {
        if (session === token) { session = null; MusicOneDiagnostics.flag(DiagFlag.AUTOMIX_ANALYSIS, false) }
    }

    /** 返回本次分析会话累计避让时长（毫秒），供诊断落盘。 */
    fun sessionPausedMs(token: Any): Long = (token as? Session)?.pausedMs ?: 0L

    // —— 分析侧 ——

    /**
     * 挂起直到适合继续；requiredQuietMs 为接下来一段不可中断工作需要的静止时长。
     * strict=true 用于启动、建解码器、模型首次加载：歌词未对齐时等待、句子密时不缩短空档；
     * 单次严格等待最多 STRICT_MAX_WAIT_MS，超时退回宽松规则，且不计入整次分析的累计暂停预算。
     */
    suspend fun awaitQuiet(requiredQuietMs: Long = 0L, strict: Boolean = false) {
        var strictWaitedMs = 0L
        while (true) {
            val s = session ?: return
            val useStrict = strict && strictWaitedMs < STRICT_MAX_WAIT_MS
            val wait = waitMs(SystemClock.elapsedRealtime(), requiredQuietMs, s, useStrict)
            if (wait <= 0L) return
            val step = minOf(wait, POLL_MS * 4)
            delay(step)
            if (useStrict) strictWaitedMs += step else s.pausedMs += step
        }
    }

    /** 非挂起检查（输出端抓取线程用）：现在是否该停一停；holding 期间的累计时长由调用方上报。 */
    fun holding(): Boolean {
        val s = session ?: return false
        return waitMs(SystemClock.elapsedRealtime(), 0L, s, strict = false) > 0L
    }

    fun reportHeld(ms: Long) { session?.let { it.pausedMs += ms } }

    /** 原生混音的检查点钩子，绑定当前分析会话；没有会话时返回 null（不避让、不进后台模式）。 */
    fun mixHook(): MixHook? = session?.let(::MixHook)

    /**
     * 原生混音检查点：在混音线程上被定期回调，切句前后与界面动画期间阻塞等待。
     * 绑定开始时的会话：被取消的旧混音不再避让、也不占新会话的预算，只以最低优先级跑完。
     * 混音阶段有单独的避让上限；临近切入点时返回 false，混音线程恢复全速。
     */
    class MixHook internal constructor(private val s: Session) : AutoMixYieldHook {
        /** 开始时离切入点还远：混音线程进后台模式（最低优先级、限定小核）。 */
        val background: Boolean = SystemClock.elapsedRealtime() < s.deadlineAtMs
        @Volatile var pausedMs = 0L
            private set

        override fun checkpoint(): Boolean {
            var held = false
            try {
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= s.deadlineAtMs) return false
                    if (session !== s || pausedMs >= MAX_MIX_PAUSE_MS) return true
                    val wait = waitMs(now, MIX_SLICE_MS, s, strict = false, budgetLeft = true)
                    if (wait <= 0L) return true
                    // 暂停期间不算“混音中”，诊断帧记录据此区分
                    if (!held) { held = true; MusicOneDiagnostics.exit(DiagFlag.AUTOMIX_MIX) }
                    val step = minOf(wait, POLL_MS)
                    try { Thread.sleep(step) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return true
                    }
                    pausedMs += step
                }
            } finally {
                if (held) MusicOneDiagnostics.enter(DiagFlag.AUTOMIX_MIX)
            }
        }
    }

    private fun waitMs(now: Long, requiredQuietMs: Long, s: Session, strict: Boolean,
                       budgetLeft: Boolean = s.pausedMs < MAX_TOTAL_PAUSE_MS): Long {
        // 临近切入点或已经让得够多：全速跑完
        if (now >= s.deadlineAtMs || !budgetLeft) return 0L
        if (busy.get() > 0 && now - busyStartedAt < BUSY_MAX_MS) return POLL_MS
        // 从未有过忙碌信号时不需要收尾余量
        val settle = if (busyEndedAt == 0L) 0L else busyEndedAt + SETTLE_MS - now
        if (settle > 0L) return settle
        return lyricWaitMs(now, requiredQuietMs, strict)
    }

    internal fun lyricWaitMs(now: Long, requiredQuietMs: Long, strict: Boolean = false): Long {
        val timeline = lyrics ?: return 0L
        val at = anchor ?: return 0L
        if (!at.playing) return 0L
        if (at.trackId != timeline.trackId || !timeline.ready) return if (strict) POLL_MS else 0L
        return autoMixLyricWaitMs(at.positionMs + (now - at.atMs), timeline.switchesMs, requiredQuietMs, strict)
    }

    /** 仅单测清理全局状态用。 */
    internal fun resetForTest() {
        lyrics = null
        anchor = null
        session = null
        busy.set(0)
        busyEndedAt = 0L
        busyStartedAt = 0L
    }
}

/**
 * 分析启动与每次新建解码器前要求的静止时长：取下一首、建解码器（跨进程唤起编解码服务）、首批读盘解析
 * 集中在一瞬间，撞上切句会掉一帧，所以要等到下一句之前放得下这段开销再开始。
 */
internal const val AUTOMIX_KICKOFF_QUIET_MS = 500L

/** 下一句起点前这么久开始避让：切句动画的首帧最容易被抢。 */
internal const val AUTOMIX_YIELD_LEAD_MS = 200L
/** 句子起点后这么久内视为切句动画仍在进行（未收到忙碌信号时的兜底）。 */
internal const val AUTOMIX_YIELD_AFTER_MS = 600L

/**
 * 按歌词时间轴提前避让，返回还需等待的毫秒数（0 表示可以继续）：句子起点前 LEAD 到起点后 AFTER 之间暂停；
 * 接下来要做 requiredQuietMs 不可中断的工作时，下一句之前的空档也要放得下它。switchesMs 为升序的切句时刻。
 * strict=true 时不因句子密集而缩短 requiredQuietMs，一直等到某两句之间放得下完整空档。
 */
internal fun autoMixLyricWaitMs(
    positionMs: Long,
    switchesMs: LongArray,
    requiredQuietMs: Long = 0L,
    strict: Boolean = false,
): Long {
    if (switchesMs.isEmpty()) return 0L
    val nextIndex = upperBound(switchesMs, positionMs)
    val previous = if (nextIndex > 0) switchesMs[nextIndex - 1] else null
    val next = if (nextIndex < switchesMs.size) switchesMs[nextIndex] else null
    if (previous != null && positionMs - previous < AUTOMIX_YIELD_AFTER_MS) return AUTOMIX_YIELD_AFTER_MS - (positionMs - previous)
    if (next == null) return 0L
    val required = if (strict) requiredQuietMs else {
        // 句子很密时整段空档都不够，就在上一句动画刚结束时开始，尽量用满空档
        val gap = if (previous == null) Long.MAX_VALUE else next - previous - AUTOMIX_YIELD_AFTER_MS - AUTOMIX_YIELD_LEAD_MS
        minOf(requiredQuietMs, gap.coerceAtLeast(0L))
    }
    val untilNext = next - positionMs
    return if (untilNext < AUTOMIX_YIELD_LEAD_MS + required) untilNext + AUTOMIX_YIELD_AFTER_MS else 0L
}

/** 第一个大于 value 的下标。 */
private fun upperBound(values: LongArray, value: Long): Int {
    var lo = 0
    var hi = values.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (values[mid] <= value) lo = mid + 1 else hi = mid
    }
    return lo
}
