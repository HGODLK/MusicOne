package com.musicone.source.netease

import android.content.Context
import com.musicone.source.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** 四档音质探测与播放地址解析。 */
internal class NeteasePlaybackResolver(private val session: NeteaseSession, context: Context) {
    private val qualityPreferences = context.getSharedPreferences("musicone_playback_quality", Context.MODE_PRIVATE)

    fun preferredQuality(qualityId: String?): NeteaseQuality {
        val name = qualityId?.uppercase() ?: qualityPreferences.getString("preferred_netease", "LOSSLESS")
        return NETEASE_AUDIO_QUALITIES.firstOrNull { it.name == name } ?: NeteaseQuality.LOSSLESS
    }

    /** 播放前补齐专辑、封面、歌手与权限字段，和 QQ 的 enrich 行为保持一致。 */
    suspend fun enrich(track: SourceTrackDetails): SourceTrackDetails = withContext(Dispatchers.IO) {
        val account = session.account
        val ready = runCatchingCancellable {
            session.api.songDetails(
                listOf(track.track.identity.remoteId),
                session.credential(),
                account?.hasVipAccess == true,
            ).firstOrNull()
        }.getOrNull() ?: return@withContext track
        ready.toDetails(account?.userId)
    }

    suspend fun qualities(track: SourceTrackDetails, onProgress: (List<SourceAudioQuality>) -> Unit): List<SourceAudioQuality> = coroutineScope {
        val cookie = session.credential()
        val ready = enrich(track)
        val id = ready.track.identity.remoteId
        val confirmed = ConcurrentHashMap<String, SourceAudioQuality>()
        val mutex = Mutex()
        val jobs = NETEASE_AUDIO_QUALITIES.map { quality ->
            launch(Dispatchers.IO) {
                val value = try {
                    val media = session.api.playbackSource(id, cookie, quality)
                    val verified = verifiedNeteaseQuality(quality, media)
                    SourceAudioQuality(quality.name, quality.label, available = verified,
                        reason = if (verified) null else "当前音源未返回完整对应规格")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    SourceAudioQuality(quality.name, quality.label, available = false, reason = error.message ?: "音质探测失败")
                }
                confirmed[quality.name] = value
                mutex.withLock { onProgress(NETEASE_AUDIO_QUALITIES.mapNotNull { confirmed[it.name] }) }
            }
        }
        jobs.forEach { it.join() }
        NETEASE_AUDIO_QUALITIES.mapNotNull { confirmed[it.name] }
    }

    suspend fun resolve(request: SourcePlaybackRequest): SourcePlaybackResource = withContext(Dispatchers.IO) {
        require(request.track.track.identity.sourceId == NETEASE_SOURCE_ID)
        val cookie = session.credential()
        val account = session.account
        val ready = enrich(request.track)
        val quality = preferredQuality(request.qualityId)
        val media = session.api.playbackSource(ready.track.identity.remoteId, cookie, quality)
        val mime = when (media.format.lowercase()) {
            "flac" -> "audio/flac"
            "aac", "m4a" -> "audio/mp4"
            else -> "audio/mpeg"
        }
        SourcePlaybackResource(
            PlaybackAddress(media.url, media.requestHeaders, mimeType = mime,
                expiresAtEpochMs = System.currentTimeMillis() + 18 * 60_000L,
                cacheIdentity = "NETEASE:${account?.userId ?: "guest"}|${ready.stableId}|${android.net.Uri.parse(media.url).path.orEmpty()}"),
            media.actualQuality.name, media.format,
            recovery = SourcePayload("netease.playback", 1, ready.track.identity.remoteId),
            accountId = account?.userId, bitRate = media.bitRate, actualFormat = media.actualFormat,
            trial = media.trial, verificationPending = media.verificationPending)
    }

    suspend fun resolveAddress(track: SourceTrack, quality: String?): PlaybackAddress =
        resolve(SourcePlaybackRequest(SourceTrackDetails(track, "netease-${track.identity.remoteId}"), quality)).address

    suspend fun availability(tracks: List<SourceTrackDetails>): List<TrackAccessInfo> = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        val account = session.account
        val vip = account?.hasVipAccess == true
        val values = session.api.songDetails(tracks.map { it.track.identity.remoteId }, cookie, vip).associateBy { it.id }
        tracks.map { values[it.stableId]?.toDetails(account?.userId)?.access ?: it.access }
    }
}