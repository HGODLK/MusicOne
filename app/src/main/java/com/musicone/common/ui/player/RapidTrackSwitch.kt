package com.musicone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val RAPID_TRACK_SETTLE_DELAY_MS = 400L
/** 视觉切歌动画收束兜底上限，防止异常取消导致切歌无法提交。 */
private const val RAPID_VISUAL_SETTLE_TIMEOUT_MS = 1_200L

internal enum class RapidTrackSwitchPhase { SINGLE, BROWSING, SETTLING }

internal data class RapidTrackSwitchPresentation(
    val track: MusicTrack,
    val direction: TrackTransitionDirection,
    val phase: RapidTrackSwitchPhase,
    val lyricsAvailable: Boolean,
    val token: Long,
    val lyricsResolved: Boolean = lyricsAvailable,
)

/** QQ 可见歌词的单次切歌也先交接；连续切歌只提交完成收束的最终歌曲。 */
internal class RapidTrackSwitch(
    private val scope: CoroutineScope,
    private val cachedLyrics: suspend (MusicTrack) -> List<TimedLyric>,
    private val neighbor: (MusicTrack?, Boolean, Boolean) -> MusicTrack?,
    private val commit: (MusicTrack, TrackTransitionDirection) -> Unit,
    private val direct: (Boolean) -> Unit,
    private val beginBrowsing: () -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val waitForSingleLyrics: () -> Boolean = { false },
) {
    private val mutablePresentation = MutableStateFlow<RapidTrackSwitchPresentation?>(null)
    val presentation = mutablePresentation.asStateFlow()
    private var settleJob: Job? = null
    private var cacheJob: Job? = null
    private var token = 0L
    private var lastDirectInputMs: Long? = null
    private val lyricSettlements = MutableStateFlow<Map<Any, Long?>>(emptyMap())
    private val visualSettlements = MutableStateFlow<Map<Any, Long?>>(emptyMap())
    private val presentationActive = MutableStateFlow(true)

    fun setPresentationActive(active: Boolean) {
        presentationActive.value = active
        if (!active) {
            lyricSettlements.value = emptyMap()
            visualSettlements.value = emptyMap()
        }
    }

    fun attachLyrics(owner: Any) {
        if (presentationActive.value) lyricSettlements.update { it + (owner to null) }
    }

    fun detachLyrics(owner: Any) {
        lyricSettlements.update { it - owner }
    }

    fun lyricsSettled(owner: Any, requestToken: Long) {
        if (mutablePresentation.value?.token != requestToken) return
        lyricSettlements.update { if (owner in it) it + (owner to requestToken) else it }
    }

    /** 登记参与切歌动画的视觉组件（如自定义播放器滑页封面），收束后才真正切音轨。 */
    fun attachVisual(owner: Any) {
        if (presentationActive.value) visualSettlements.update { it + (owner to null) }
    }

    fun detachVisual(owner: Any) {
        visualSettlements.update { it - owner }
    }

    fun visualSettled(owner: Any, requestToken: Long) {
        if (mutablePresentation.value?.token != requestToken) return
        visualSettlements.update { if (owner in it) it + (owner to requestToken) else it }
    }

    fun request(next: Boolean) {
        val previous = mutablePresentation.value
        val inputMs = nowMs()
        RapidSwitchDiagnostics.note {
            "点击${if (next) "下一首" else "上一首"}：阶段 ${previous?.phase ?: "无"}，距上次直切 ${lastDirectInputMs?.let { "${inputMs - it}ms" } ?: "无记录"}，" +
                "歌词等待方 ${lyricSettlements.value.size}，视觉等待方 ${visualSettlements.value.size}，前台 ${presentationActive.value}"
        }
        val waitSingle = waitForSingleLyrics() && lyricSettlements.value.isNotEmpty() || visualSettlements.value.isNotEmpty()
        if (previous == null && waitSingle) {
            RapidSwitchDiagnostics.note { "首击走单次交接（等动画收束）" }
            val target = neighbor(null, next, true) ?: return
            preview(target, if (next) TrackTransitionDirection.NEXT else TrackTransitionDirection.PREVIOUS, false)
            return
        }
        if (previous == null && lastDirectInputMs?.let {
                inputMs - it in 0..RAPID_TRACK_SETTLE_DELAY_MS
            } != true) {
            // 直切内部会清理旧请求，识别窗口必须在直切返回后记录。
            direct(next)
            lastDirectInputMs = inputMs
            RapidSwitchDiagnostics.note { "首击直切完成，开始 ${RAPID_TRACK_SETTLE_DELAY_MS}ms 连切识别" }
            return
        }
        val target = neighbor(previous?.track, next, previous == null) ?: run {
            RapidSwitchDiagnostics.note { "连切取不到相邻歌曲，忽略" }
            return
        }
        RapidSwitchDiagnostics.note { "进入/继续浏览 → ${target.id}（有歌词 ${target.lyrics.isNotEmpty()}）" }
        val direction = if (next) TrackTransitionDirection.NEXT else TrackTransitionDirection.PREVIOUS
        preview(target, direction, true)
    }

    /** 滑动封面松手后按指定曲目发起视觉交接，等封面与可见歌词动画全部停稳后再真正切歌。 */
    fun requestTrack(target: MusicTrack, direction: TrackTransitionDirection) {
        val previous = mutablePresentation.value
        val hasWaiters = lyricSettlements.value.isNotEmpty() || visualSettlements.value.isNotEmpty()
        if (!presentationActive.value || !hasWaiters) {
            cancel()
            commit(target, direction)
            return
        }
        preview(target, direction, continuous = previous != null)
    }

    /** 自然切歌沿用已选出的目标，不能重新抽取随机队列或消费播放历史。 */
    fun handoff(track: MusicTrack, direction: TrackTransitionDirection): Boolean {
        if (!waitForSingleLyrics() || lyricSettlements.value.isEmpty()) return false
        preview(track, direction, false)
        return true
    }

    private fun preview(target: MusicTrack, direction: TrackTransitionDirection, continuous: Boolean) {
        val previous = mutablePresentation.value
        val requestToken = ++token
        settleJob?.cancel()
        cacheJob?.cancel()
        if (previous == null) beginBrowsing()
        mutablePresentation.value = RapidTrackSwitchPresentation(
            track = target,
            direction = direction,
            phase = if (continuous) RapidTrackSwitchPhase.BROWSING else RapidTrackSwitchPhase.SINGLE,
            lyricsAvailable = target.lyrics.isNotEmpty(),
            token = requestToken,
        )
        if (target.lyrics.isEmpty()) {
            cacheJob = scope.launch {
                val lyrics = try { cachedLyrics(target) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { emptyList() }
                if ((lyrics.isNotEmpty() || (target.source.supportsManualLyrics && !target.source.supportsOnlineLyrics)) && mutablePresentation.value?.token == requestToken) {
                    mutablePresentation.update { current ->
                        current?.copy(track = target.copy(lyrics = lyrics), lyricsAvailable = lyrics.isNotEmpty(), lyricsResolved = true)
                    }
                }
            }
        }
        settleJob = scope.launch {
            if (continuous && presentationActive.value) {
                withTimeoutOrNull(RAPID_TRACK_SETTLE_DELAY_MS) { presentationActive.first { !it } }
            }
            // 缓存只服务可见歌词；退到后台后不等待磁盘或帧时钟，直接提交最终目标。
            val lookup = cacheJob
            if (lookup != null && lyricSettlements.value.isNotEmpty()) coroutineScope {
                val hidden = async { lyricSettlements.first { it.isEmpty() } }
                try {
                    select<Unit> {
                        lookup.onJoin { }
                        hidden.onAwait { }
                    }
                } finally { hidden.cancel() }
            }
            if (lyricSettlements.value.isEmpty()) lookup?.cancel()
            val final = mutablePresentation.value?.takeIf { it.token == requestToken } ?: return@launch
            val settled = final.copy(phase = RapidTrackSwitchPhase.SETTLING)
            mutablePresentation.value = settled
            RapidSwitchDiagnostics.note {
                "开始收束 ${settled.track.id}，等待歌词方 ${lyricSettlements.value.size}，视觉方 ${visualSettlements.value.size}"
            }
            // 没有可见歌词页和视觉等待方时无需等待；掉帧漏回调时按上限超时放行，防止永久卡死在 SETTLING。
            if (lyricSettlements.value.isNotEmpty()) {
                withTimeoutOrNull(RAPID_VISUAL_SETTLE_TIMEOUT_MS) {
                    lyricSettlements.first { owners -> owners.values.all { it == requestToken } }
                }
            }
            if (visualSettlements.value.isNotEmpty()) {
                withTimeoutOrNull(RAPID_VISUAL_SETTLE_TIMEOUT_MS) {
                    visualSettlements.first { owners -> owners.values.all { it == requestToken } }
                }
            }
            if (mutablePresentation.value?.token != requestToken) return@launch
            RapidSwitchDiagnostics.note { "收束完成，提交 ${settled.track.id}" }
            commit(settled.track, settled.direction)
            if (mutablePresentation.value?.token == requestToken) {
                mutablePresentation.value = null
                lastDirectInputMs = null
            }
        }
    }

    fun cancel() {
        if (mutablePresentation.value != null || lastDirectInputMs != null) RapidSwitchDiagnostics.note {
            "取消连切（阶段 ${mutablePresentation.value?.phase ?: "识别窗口内"}）← ${RapidSwitchDiagnostics.caller()}"
        }
        token++
        settleJob?.cancel()
        cacheJob?.cancel()
        settleJob = null
        cacheJob = null
        lastDirectInputMs = null
        mutablePresentation.value = null
    }
}

internal fun rapidQueueNeighbor(
    state: MusicOneUiState,
    anchor: MusicTrack?,
    next: Boolean,
): MusicTrack? {
    val current = anchor ?: state.currentTrack ?: return null
    val queue = state.queue
    if (queue.size == 1) return queue.first()
    if (queue.isEmpty()) return null
    if (state.radioActive) {
        return if (next) nextSourceRadioTrack(queue, current.id) else previousSourceRadioTrack(queue, current.id)
    }
    val index = queue.indexOfFirst { it.id == current.id }
    if (index < 0) return null
    return queue[if (next) (index + 1) % queue.size else (index - 1 + queue.size) % queue.size]
}
