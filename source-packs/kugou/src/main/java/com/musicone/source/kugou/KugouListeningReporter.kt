package com.musicone.source.kugou

import android.util.Log
import com.musicone.source.sdk.SourcePlaybackSessionEndReason
import com.musicone.source.sdk.SourcePlaybackSessionEvent
import com.musicone.source.sdk.SourcePlaybackSessionEventType
import com.musicone.source.sdk.SourcePlaybackSessionObserver
import com.musicone.source.sdk.SourceTrackDetails
import com.musicone.source.sdk.TrackIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 负责上报酷狗听歌时长和 CSCC 播放事件（最近播放仍由 reportPlayed 单独处理）。 */
internal class KugouListeningReporter(
    private val capture: () -> KugouAccountRequest,
    private val check: (KugouAccountRequest) -> Unit,
    private val client: KugouListeningService,
    /** 歌曲没带编号时补查，返回空表示查不到。 */
    private val resolveSongId: suspend (SourceTrackDetails, String) -> Long? = { _, _ -> null },
    // 只记阶段、异常类型和接口错误码，不记 Cookie、Token 和响应原文
    private val failed: (String, Exception) -> Unit = { stage, error -> runCatching { Log.w("KugouListen",
        "酷狗听歌同步未完成：$stage error=${error.javaClass.simpleName} code=${(error as? PlatformApiException)?.apiCode ?: 0}") }; Unit },
) : SourcePlaybackSessionObserver {
    private data class Session(val id: String, val owner: KugouAccountRequest, val track: TrackIdentity,
        var sequence: Long, var playedMs: Long, var submittedMs: Long = 0, var songId: Long? = null)
    private val mutex = Mutex()
    private var active: Session? = null
    private var lastEnded: String? = null

    override suspend fun onPlaybackSession(event: SourcePlaybackSessionEvent) {
        mutex.withLock {
            if (event.playedMs < 0 || event.track.track.identity.sourceId != KUGOU_SOURCE_ID) return@withLock
            if (event.type == SourcePlaybackSessionEventType.START) {
                if (active?.id == event.sessionId || lastEnded == event.sessionId) return@withLock
                active = null
                val owner = attempt("读取登录会话") { capture() } ?: return@withLock
                val account = runCatching { owner.cookie.requiredKugouSession() }.getOrNull() ?: return@withLock
                if (event.track.track.identity.accountId?.let { it != account.userId } == true) return@withLock
                val session = Session(event.sessionId, owner, event.track.track.identity, event.sequence, event.playedMs)
                active = session
                attempt("开始事件") {
                    check(owner)
                    client.playback(owner.cookie, songId(session, event.track), true, 0, false, event.occurredAtMs) { check(owner) }
                }
                return@withLock
            }
            val session = active?.takeIf { it.id == event.sessionId } ?: return@withLock
            if (event.sequence <= session.sequence || event.playedMs < session.playedMs ||
                event.track.track.identity != session.track) return@withLock
            session.sequence = event.sequence
            session.playedMs = event.playedMs
            if (attempt("核对登录会话") { check(session.owner); true } != true) {
                active = null
                lastEnded = session.id
                return@withLock
            }
            if (event.type == SourcePlaybackSessionEventType.PAUSE || event.type == SourcePlaybackSessionEventType.END) {
                settle(session)
            }
            if (event.type == SourcePlaybackSessionEventType.END) {
                // 先把 active 置空，避免失败或重复回调导致同一段时长被报两次
                active = null
                lastEnded = session.id
                attempt("结束事件") {
                    check(session.owner)
                    // 播放时长在结束事件里，开始事件没发成功也照样上报
                    client.playback(session.owner.cookie, songId(session, event.track), false, event.playedMs,
                        event.endReason == SourcePlaybackSessionEndReason.COMPLETED, event.occurredAtMs) { check(session.owner) }
                }
            }
        }
    }

    private suspend fun songId(session: Session, track: SourceTrackDetails): Long {
        session.songId?.let { return it }
        val id = track.track.opaqueData["catalogId"]?.toLongOrNull()?.takeIf { it > 0 }
            ?: resolveSongId(track, session.owner.cookie)?.takeIf { it > 0 }
        check(session.owner)
        return requireNotNull(id) { "歌曲缺少MixSongID，不能上报播放事件" }.also { session.songId = it }
    }

    private suspend fun settle(session: Session) {
        val seconds = (session.playedMs - session.submittedMs) / 1_000
        if (seconds <= 0) return
        attempt("真实时长") {
            check(session.owner)
            // 每次结算前先查服务端当前的累计基线，再提交本次真实新增秒数
            val baseline = client.baseline(session.owner.cookie) { check(session.owner) }
            check(session.owner)
            // 发请求前先把这段时长记为已提交，就算超时也不重复补发
            session.submittedMs += seconds * 1_000
            client.sync(session.owner.cookie, baseline, seconds) { check(session.owner) }
        }
    }

    private suspend fun <T> attempt(stage: String, action: suspend () -> T): T? = try { action() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { failed(stage, error); null }
}
