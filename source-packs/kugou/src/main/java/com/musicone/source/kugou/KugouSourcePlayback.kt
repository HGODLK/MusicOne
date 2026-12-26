package com.musicone.source.kugou

import com.musicone.source.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.net.URI

internal class KugouSourcePlayback(private val state: () -> KugouPackageState) : SourceMediaPlayback, SourceLyricProvider, SourcePlaybackBehavior, SourceLyricBehavior, SourcePlaybackSessionProvider {
    private val trackAccess = KugouTrackAccessResolver()
    override val playbackSessions: SourcePlaybackSessionObserver by lazy {
        val owner = state()
        KugouListeningReporter({ owner.capture().also { requireKugouAuthenticatedRequest(it.cookie, owner.account()?.userId) } }, owner::check,
            KugouListeningClient(KugouListeningCscc({ KugouListeningDevice.read(owner.environment.context) })),
            resolveSongId = { track, cookie ->
                runInterruptible(Dispatchers.IO) { owner.api.resolveMixSongId(KugouSourceMapping.track(track), cookie) }
            })
    }
    override val skipOnPlayerError = false
    override val pauseOnFailure = true
    override val waitForSingleSwitchSettlement = true
    override val preserveVerbatimFallback = true

    override val parserVersion get() = CURRENT_KUGOU_LYRIC_PARSER_VERSION
    override fun fallbackQualityIds(preferredId: String): List<String> =
        super<SourceMediaPlayback>.fallbackQualityIds(if (preferredId == "DOLBY") "HI_RES" else preferredId)
    override fun normalizePreferredQuality(savedQualityId: String?, mainQualityId: String?): String = when (savedQualityId) {
        "HIGHER" -> "EXHIGH"; "DOLBY" -> "LOSSLESS"; else -> savedQualityId ?: defaultQualityId
    }
    override suspend fun qualities(track: SourceTrackDetails): List<SourceAudioQuality> = qualities(track) {}
    // 逐档探测较慢，每确认一档就回报，菜单不必等四档全部结束。
    override suspend fun qualities(track: SourceTrackDetails, onProgress: (List<SourceAudioQuality>) -> Unit): List<SourceAudioQuality> = state().request { session ->
        val value = KugouSourceMapping.track(track)
        buildList {
            for (quality in listOf(AudioQuality.STANDARD, AudioQuality.EXHIGH, AudioQuality.LOSSLESS, AudioQuality.HI_RES)) {
                currentCoroutineContext().ensureActive()
                try {
                    // 列档位只看换票回执；有损档的媒体探测要读不少数据，留到真正播放那一档再做。
                    // 无损档只读 42 字节 FLAC 头，还要靠位深区分 Hi-Res，照常探测。
                    val inspect = quality == AudioQuality.LOSSLESS || quality == AudioQuality.HI_RES
                    val result = state().api.playbackSource(value, session.cookie, quality, inspectMedia = inspect)
                    if (result.actualQuality == quality && !result.trial) {
                        add(SourceAudioQuality(quality.name, quality.label))
                        onProgress(toList())
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { if (failure.stopsPlaybackFallback()) throw failure }
            }
        }
    }
    override suspend fun resolve(request: SourcePlaybackRequest): SourcePlaybackResource = resolve(request, reuse = true)

    private suspend fun resolve(request: SourcePlaybackRequest, reuse: Boolean): SourcePlaybackResource = state().request { session ->
        val track = KugouSourceMapping.track(request.track)
        val requested = runCatching { AudioQuality.valueOf(request.qualityId.orEmpty().uppercase()) }.getOrDefault(AudioQuality.HI_RES)
            .let { if (it == AudioQuality.HIGHER) AudioQuality.EXHIGH else it }
        require(requested != AudioQuality.DOLBY) { "酷狗音乐不支持 Dolby 音质" }
        // 后台预加载（PREFETCH）由宿主按音质阶梯分别调用，包内只探测当前请求的单一档位，避免两路并发时重复扫低档位拖慢预加载。
        val candidates = kugouResolveQualityCandidates(requested, request.automatic, request.purpose)
        var trial: PlaybackSource? = null
        var failure: Exception? = null
        var resolved: PlaybackSource? = null
        for (quality in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                val value = state().api.playbackSource(track, session.cookie, quality, inspectMedia = true, reuse = reuse)
                if (value.trial && request.automatic) { if (trial == null) trial = value } else { resolved = value; break }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (error.stopsPlaybackFallback()) throw error; failure = error }
        }
        val result = resolved ?: trial ?: throw (failure ?: PlatformApiException("歌曲暂无可用音源"))
        val account = state().account()?.userId
        val cache = if (result.trial) "uncached-trial:KUGOU|${track.id}" else "KUGOU:${account ?: "guest"}|${track.id}|${URI.create(result.url).path.orEmpty()}"
        SourcePlaybackResource(PlaybackAddress(result.url, result.requestHeaders, mimeType = result.mimeType, cacheIdentity = cache,
            expiresAtEpochMs = result.fetchedAtMs + 18 * 60_000L),
            result.actualQuality.name, result.format, accountId = account, bitRate = result.bitRate,
            actualFormat = result.actualFormat, trial = result.trial, verificationPending = result.verificationPending)
    }
    // 播放出错恢复时旧地址可能已失效，必须重新换票，不走复用
    override suspend fun recover(request: SourcePlaybackRequest, previous: SourcePlaybackResource): SourcePlaybackResource = resolve(request, reuse = false)
    override suspend fun availability(tracks: List<SourceTrackDetails>): List<TrackAccessInfo> = state().request { session ->
        val vip = state().verifiedVipAccess(session)
        tracks.map { track ->
            val access = trackAccess.access(track, session.cookie, vip)
            currentCoroutineContext().ensureActive(); state().check(session)
            try {
                // 只判断能不能播，不需要探测文件；一批歌逐首下载探测代价太大
                state().api.playbackSource(KugouSourceMapping.track(track), session.cookie, AudioQuality.STANDARD, inspectMedia = false)
                access.copy(playable = true, reason = null)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: TrackUnavailableException) { access.copy(playable = false, reason = failure.message) }
            catch (failure: Exception) {
                if (failure.stopsPlaybackFallback()) throw failure
                // 音频探测临时失败时，保留原权限和收费标记不改动
                access
            }
        }
    }
    override suspend fun lyrics(track: SourceTrackDetails): SourceLyrics? = state().request { session ->
        state().api.lyrics(KugouSourceMapping.track(track), session.cookie).takeIf { it.isNotEmpty() }?.let(KugouSourceMapping::lyrics)
    }
    override fun timing(track: SourceTrackDetails) = SourceLyricTiming(265, 115)
}

/** 决定单次取源要尝试的音质列表：预加载只探当前档，点播自动模式保留从高到低降级。 */
internal fun kugouResolveQualityCandidates(
    requested: AudioQuality,
    automatic: Boolean,
    purpose: SourcePlaybackPurpose,
): List<AudioQuality> = if (automatic && purpose != SourcePlaybackPurpose.PREFETCH) {
    listOf(AudioQuality.HI_RES, AudioQuality.LOSSLESS, AudioQuality.EXHIGH, AudioQuality.STANDARD)
        .filter { it.ordinal <= requested.ordinal }
} else {
    listOf(requested)
}
