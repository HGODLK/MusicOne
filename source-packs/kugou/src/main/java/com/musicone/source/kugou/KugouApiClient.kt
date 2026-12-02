package com.musicone.source.kugou

import org.json.JSONArray
import org.json.JSONObject

internal class KugouApiClient(
    private val membership: KugouMembershipClient = KugouMembershipClient.forConceptEdition(),
    private val authPlayback: KugouAuthPlaybackClient = KugouAuthPlaybackClient(),
    private val playbackResources: KugouPlaybackResourceClient = KugouPlaybackResourceClient(),
) {
    private val session = KugouSessionClient(membership)
    private val lyricsClient = KugouLyricsClient()
    private val privilegeCache = object : LinkedHashMap<String, Pair<Long, JSONObject>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, JSONObject>>?): Boolean = size > 64
    }
    private val playbackReuse = KugouPlaybackReuse()

    fun clearAccountCaches() {
        authPlayback.clear()
        playbackResources.clear()
        synchronized(privilegeCache) { privilegeCache.clear() }
        playbackReuse.clear()
    }

    fun createQrCode(deviceCookie: String = KugouProtocol.createDeviceCookie()): KugouQrCode =
        session.createQrCode(deviceCookie)
    fun checkQrCode(key: String, deviceCookie: String): KugouQrCheckResult = session.checkQrCode(key, deviceCookie)
    fun account(cookie: String): MusicAccount = session.account(cookie)
    fun likedTrackIds(cookie: String): Set<String> = session.likedTrackIds(cookie)
    fun setTrackLiked(cookie: String, track: MusicTrack, liked: Boolean) = session.setTrackLiked(cookie, track, liked)
    fun library(cookie: String): KugouLibrary = session.library(cookie)

    fun resolveMixSongId(track: MusicTrack, cookie: String): Long? {
        val existing = track.catalogId.toLongOrNull()?.takeIf { it > 0L }
        if (existing != null) return existing
        val enriched = runCatchingCancellable { playbackResources.enrichAll(track, cookie).track }.getOrNull()
        return enriched?.catalogId?.toLongOrNull()?.takeIf { it > 0L }
    }

    fun search(query: String, cookie: String): List<MusicTrack> {
        if (query.isBlank()) return emptyList()
        val userId = cookie.cookieValues()["userid"].orEmpty().ifBlank { "-1" }
        val url = "$SEARCH_API?keyword=${query.trim().urlEncoded()}&platform=WebFilter&format=json&page=1&pagesize=20&userid=$userId&clientver=&tag=em&filter=2&iscorrection=1&privilege_filter=0&_=${System.currentTimeMillis()}"
        val response = PlatformHttp.get(url, cookie, kugouMobileHeaders())
        return JSONObject(response.text).parseKugouSearchTracks(hasVipAccess(cookie))
    }

    fun searchCollections(query: String, cookie: String): List<MusicPlaylist> {
        if (query.isBlank()) return emptyList()
        val value = query.trim().urlEncoded()
        val headers = kugouMobileHeaders() + ("x-router" to "mobilecdn.kugou.com")
        // 专辑和歌单搜索失败时不影响单曲结果，能拉回哪个就展示哪个
        val albums = runCatchingCancellable { JSONObject(PlatformHttp.get(
            "$ALBUM_SEARCH_API?keyword=$value&format=json&page=1&pagesize=10", cookie, headers,
        ).text).parseKugouSearchAlbums() }.getOrDefault(emptyList())
        val playlists = runCatchingCancellable { JSONObject(PlatformHttp.get(
            "$PLAYLIST_SEARCH_API?keyword=$value&platform=WebFilter&format=json&page=1&pagesize=10&filter=0",
            cookie, headers,
        ).text).parseKugouSearchPlaylists() }.getOrDefault(emptyList())
        return albums + playlists
    }

    fun recommendedPlaylistPool(cookie: String): List<MusicPlaylist> {
        val response = PlatformHttp.get(RECOMMENDED_PLAYLIST_API, cookie, kugouMobileHeaders())
        val playlists = JSONObject(response.text).parseKugouRecommendedPlaylists(hasVipAccess(cookie))
        if (playlists.isEmpty()) throw PlatformApiException("酷狗音乐没有返回推荐歌单")
        return playlists
    }

    fun recommendedPlaylists(cookie: String, page: Int = 0): List<MusicPlaylist> =
        recommendationWindow(recommendedPlaylistPool(cookie), 8, page)

    fun recommendedTracks(cookie: String, page: Int, pool: List<MusicPlaylist> = recommendedPlaylistPool(cookie)): List<MusicTrack> {
        val playlists = recommendationWindow(pool, 8, 0)
        val playlist = playlists[Math.floorMod(page, playlists.size)]
        return collectKugouRecommendationWindow(12, page) { playlistPage(playlist, cookie, it) }
    }

    fun playlistDetail(playlist: MusicPlaylist, cookie: String): MusicPlaylist =
        collectPlaylistTrackPages { playlistPage(playlist, cookie, it) }

    fun playlistPage(playlist: MusicPlaylist, cookie: String, cursor: PlaylistTrackCursor?): PlaylistTrackPage {
        if (playlist.remoteId().startsWith("cloudlist:")) {
            return PlaylistTrackPage(session.cloudPlaylistDetail(playlist, cookie, hasVipAccess(cookie),
                newestFirst = playlist.isAccountFavorites()))
        }
        if (hasCompleteKugouTrackList(playlist.tracks.size, playlist.count) && cursor == null) {
            return PlaylistTrackPage(playlist)
        }
        return loadKugouPlaylistTrackPage(playlist, cookie, hasVipAccess(cookie), cursor)
    }

    fun playbackSource(
        track: MusicTrack,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean = false,
        reuse: Boolean = true,
    ): PlaybackSource {
        // 已登录链路全程使用概念版协议，不回退到 PC/H5 标准版（appid=1001）。
        val login = cookie.requiredKugouSession()
        val key = "${login.userId}:${login.token.hashCode()}|${track.id}|${quality.name}"
        return playbackReuse.obtain(key, inspectMedia, reuse) { loadPlaybackSource(track, cookie, quality, inspectMedia) }
    }

    private fun loadPlaybackSource(
        track: MusicTrack,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean,
    ): PlaybackSource {
        var preparedTrack = track
        var didEnrich = false
        val needsEnrich = track.kugouHashFor(quality) == null ||
            track.catalogId.isBlank() || track.catalogId == "0"
        if (needsEnrich) {
            didEnrich = true
            try {
                val enrichment = playbackResources.enrichAll(track, cookie)
                preparedTrack = enrichment.track
                if (enrichment.resourceRemoved) {
                    val rediscovered = rediscoverRemovedResource(preparedTrack, cookie, quality, inspectMedia)
                    if (rediscovered.directSource != null) return rediscovered.directSource
                    preparedTrack = rediscovered.track
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                kugouPlaybackFailure("pre_resource", quality, error)
                if (error.stopsPlaybackFallback() || error is java.io.IOException) throw error
            }
        }

        val firstFailure = try {
            return playbackSourceAttempt(preparedTrack, cookie, quality, inspectMedia)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            kugouPlaybackFailure("initial", quality, error)
            if (error.stopsPlaybackFallback() || error is java.io.IOException) throw error
            error
        }

        if (didEnrich) throw firstFailure
        val enriched = try {
            val result = playbackResources.enrichAll(track, cookie, forceRefresh = true)
            if (result.resourceRemoved) {
                val rediscovered = rediscoverRemovedResource(result.track, cookie, quality, inspectMedia)
                if (rediscovered.directSource != null) return rediscovered.directSource
                rediscovered.track
            } else result.track
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            kugouPlaybackFailure("resource", quality, error)
            if (error.stopsPlaybackFallback() || error is java.io.IOException) throw error
            throw firstFailure
        }
        if (enriched.qualityIds == track.qualityIds && enriched.catalogId == track.catalogId &&
            enriched.mediaId == track.mediaId) {
            throw firstFailure
        }
        return try {
            playbackSourceAttempt(enriched, cookie, quality, inspectMedia)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            kugouPlaybackFailure("resource_retry", quality, error)
            throw error
        }
    }

    private data class RediscoveryResult(
        val track: MusicTrack,
        val directSource: PlaybackSource? = null,
    )

    /** mediastore 返回 _errno=6 且无 relate_goods 时，借助 album_audio_id 走授权 tracker 重发现现存资源。 */
    private fun rediscoverRemovedResource(
        track: MusicTrack,
        cookie: String,
        requestedQuality: AudioQuality,
        inspectMedia: Boolean,
    ): RediscoveryResult {
        val probeHash = (track.kugouHashFor(AudioQuality.STANDARD) ?: track.remoteId()).lowercase()
        if (probeHash.isBlank() || track.catalogId.isBlank() || track.catalogId == "0") {
            return RediscoveryResult(track)
        }
        val probe = try {
            authPlayback.requestTrackerUrl(track, probeHash, cookie, AudioQuality.STANDARD)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error.stopsPlaybackFallback() || error is java.io.IOException) throw error
            return RediscoveryResult(track)
        }
        val replacementHash = probe.responseHash.trim().lowercase()
        if (replacementHash.length == 32 && replacementHash != probeHash) {
            val replaced = track.copy(
                qualityIds = track.qualityIds + (AudioQuality.STANDARD to replacementHash),
            )
            val refreshed = runCatchingCancellable {
                playbackResources.enrichAll(replaced, cookie, forceRefresh = true).track
            }.getOrDefault(replaced)
            return RediscoveryResult(refreshed)
        }
        if (requestedQuality == AudioQuality.STANDARD) {
            val verified = runCatchingCancellable {
                verifyTrackerResult(probe, track, cookie, AudioQuality.STANDARD, inspectMedia)
                    .withKugouMediaHeaders(cookie)
            }.getOrNull()
            if (verified != null) return RediscoveryResult(track, directSource = verified)
        }
        return RediscoveryResult(track)
    }

    private fun playbackSourceAttempt(
        track: MusicTrack,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean,
    ): PlaybackSource {
        // 目标高音质必须使用对应档位自己的 hash，不能拿标准档 128k hash 冒充请求 320/flac/high。
        val hash = track.kugouHashFor(quality) ?: if (quality == AudioQuality.STANDARD) {
            track.qualityIds.values.firstOrNull() ?: track.remoteId()
        } else {
            throw KugouPlaybackFailure(
                KugouPlaybackFailureReason.RESOURCE_MISSING,
                "酷狗音乐未提供${quality.displayLabel(MusicSource.KUGOU)}音源",
            )
        }
        if (hash.isBlank()) throw PlatformApiException("歌曲音源信息不完整")
        var accountFailure: Exception? = null
        val attempts = listOf<Pair<String, () -> PlaybackSource>>(
            "auth_v5" to { playbackAuthV5(track, hash, cookie, quality, inspectMedia) },
            "v5" to { playbackV5(track, hash, cookie, quality, inspectMedia) },
            "v6" to { playbackV6(track, hash, cookie, quality, inspectMedia) },
        )
        for ((stage, attempt) in attempts) {
            try {
                return attempt().withKugouMediaHeaders(cookie)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                kugouPlaybackFailure(stage, quality, error)
                if (error.stopsPlaybackFallback()) throw error
                if (error !is TrackUnavailableException) {
                    accountFailure = kugouPreferredPlaybackFailure(accountFailure, error)
                } else if (accountFailure == null) {
                    accountFailure = error
                }
            }
        }
        throw (accountFailure ?: KugouPlaybackFailure(
            KugouPlaybackFailureReason.SERVER_NO_URL,
            "当前账号无法播放${quality.displayLabel(MusicSource.KUGOU)}音源",
        ))
    }

    private fun playbackAuthV5(
        track: MusicTrack,
        hash: String,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean,
    ): PlaybackSource {
        val tracker = authPlayback.requestTrackerUrl(track, hash, cookie, quality)
        return verifyTrackerResult(tracker, track, cookie, quality, inspectMedia)
    }

    private fun verifyTrackerResult(
        tracker: KugouAuthTrackerResult,
        track: MusicTrack,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean,
    ): PlaybackSource {
        val item = tracker.response.kugouPrivilegeItem(quality.kugouQuality())
            ?: tracker.response.optJSONObject("data")
            ?: tracker.response
        val detectedQuality = item.optInt("level").kugouQualityFromLevel()
            ?: item.optString("quality").kugouQualityFromName()
            ?: kugouPlaybackQuality(tracker.responseHash, tracker.playUrl, tracker.format, tracker.bitRate, track)
            ?: throw PlatformApiException("酷狗音乐返回了无法识别的音源")
        val media = if (inspectMedia) {
            KugouAudioValidation.verify(tracker.playUrl, track, quality, kugouMediaHeaders(tracker.playUrl, cookie))
        } else null
        val actualQuality = if (quality == AudioQuality.HI_RES && detectedQuality == AudioQuality.LOSSLESS &&
            media?.bitDepth?.let { it > 16 } == true) AudioQuality.HI_RES else detectedQuality
        if (actualQuality != quality) {
            throw KugouPlaybackFailure(
                KugouPlaybackFailureReason.QUALITY_MISMATCH,
                "酷狗音乐未返回${quality.displayLabel(MusicSource.KUGOU)}音源",
            )
        }
        if (inspectMedia && media == null) {
            throw KugouPlaybackFailure(
                KugouPlaybackFailureReason.MEDIA_PROBE,
                "未获取到可验证的完整${quality.displayLabel(MusicSource.KUGOU)}音源",
            )
        }
        return PlaybackSource(
            url = tracker.playUrl,
            requestedQuality = quality,
            actualQuality = actualQuality,
            bitRate = tracker.bitRate.takeIf { it > 0 } ?: quality.bitRate,
            format = tracker.format,
            trial = tracker.isFreePart,
            actualFormat = media?.let(::kugouMediaDescription),
            verificationPending = !inspectMedia,
        )
    }

    fun lyrics(track: MusicTrack, cookie: String): List<TimedLyric> = lyricsClient.lyrics(track, cookie)

    private fun playbackV6(
        track: MusicTrack,
        hash: String,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean,
    ): PlaybackSource {
        val login = cookie.requiredKugouSession()
        val credentials = cookie.cookieValues()
        // 只请求当前目标音质的播放地址，不再一次把所有档位全查一遍
        val lowerHash = hash.lowercase()
        val key = KugouProtocol.md5(lowerHash + KugouProtocol.liteKey + KugouProtocol.appId + login.mid + login.userId)
        val body = JSONObject()
            .put("area_code", "1")
            .put("behavior", "play")
            .put("qualities", JSONArray(listOf(quality.kugouQuality())))
            .put("resource", JSONObject()
                .put("album_audio_id", track.catalogId.ifBlank { "0" })
                .put("collect_list_id", "3")
                .put("collect_time", System.currentTimeMillis())
                .put("hash", lowerHash)
                .put("id", 0)
                .put("page_id", 1)
                .put("type", "audio"))
            .put("token", login.token)
            .put("tracker_param", JSONObject()
                .put("all_m", 1).put("auth", "").put("is_free_part", 0).put("key", key)
                .put("module_id", 0).put("need_climax", 1).put("need_xcdn", 1).put("open_time", "")
                .put("pid", "411").put("pidversion", "3001").put("priv_vip_type", "6")
                .put("viptoken", credentials["vip_token"] ?: credentials["viptoken"].orEmpty()))
            .put("userid", login.userId)
            .put("vip", credentials["vip_type"].orEmpty().ifBlank { "0" })
        val response = cachedPrivilegeResponse(track, login, body, quality, lowerHash)
        val item = response.requireKugouPrivilegeItem(quality)
        val info = item.optJSONObject("info") ?: JSONObject()
        val playUrl = info.pickKugouUrl().ifBlank { item.pickKugouUrl() }
        if (playUrl.isBlank()) throw kugouMissingPlaybackUrl(item, "当前账号无法播放${quality.label}")
        val responseHash = item.optString("hash")
        val bitRate = normalizedKugouBitrate(info.optInt("bitrate", item.optInt("bitrate", 0)))
        val format = info.optString("extname").ifBlank { item.optString("extname") }
            .ifBlank { playUrl.substringBefore('?').substringAfterLast('.', "audio") }
        val detectedQuality = kugouPlaybackQuality(responseHash, playUrl, format, bitRate, track)
        val media = if (inspectMedia) KugouAudioValidation.verify(playUrl, track, quality, kugouMediaHeaders(playUrl, cookie)) else null
        val actualQuality = item.optInt("level").kugouQualityFromLevel()
            ?: item.optString("quality").kugouQualityFromName()
            ?: (if (quality == AudioQuality.HI_RES && detectedQuality == AudioQuality.LOSSLESS &&
                media?.bitDepth?.let { it > 16 } == true) AudioQuality.HI_RES else detectedQuality)
            ?: throw PlatformApiException("酷狗音乐返回了无法识别的音源")
        if (actualQuality != quality) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.QUALITY_MISMATCH, "酷狗音乐未返回${quality.displayLabel(MusicSource.KUGOU)}音源")
        }
        if (inspectMedia && media == null) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.MEDIA_PROBE, "未获取到可验证的完整${quality.displayLabel(MusicSource.KUGOU)}音源")
        }
        val trial = item.optInt("is_free_part", 0) == 1 || item.optInt("fail_process", 0) == 4
        return PlaybackSource(
            url = playUrl,
            requestedQuality = quality,
            actualQuality = actualQuality,
            bitRate = bitRate.takeIf { it > 0 } ?: quality.bitRate,
            format = format,
            trial = trial,
            actualFormat = media?.let(::kugouMediaDescription),
            verificationPending = !inspectMedia,
        )
    }

    private fun cachedPrivilegeResponse(
        track: MusicTrack,
        login: KugouSession,
        body: JSONObject,
        quality: AudioQuality,
        hash: String,
    ): JSONObject {
        val cacheKey = "${track.id}:${login.userId}:${login.token.hashCode()}:${quality.kugouQuality()}:$hash"
        // 缓存按账号、资源 hash 和目标音质隔离，使用有界 LRU 避免长期驻留。
        return synchronized(privilegeCache) {
            privilegeCache[cacheKey]?.takeIf { System.currentTimeMillis() - it.first < 30_000L }
                ?.second?.let { return@synchronized it }
            val clientTime = (System.currentTimeMillis() / 1_000).toString()
            val params = linkedMapOf(
                "dfid" to login.dfid, "mid" to login.mid, "uuid" to "-",
                "appid" to KugouProtocol.appId, "clientver" to KugouProtocol.clientVersion,
                "clienttime" to clientTime, "token" to login.token, "userid" to login.userId,
            )
            val response = JSONObject(PlatformHttp.postJson(
                KugouProtocol.signedAndroidUrl(PRIVILEGE_PLAYBACK_API, params, body.toString()),
                body.toString(),
                login.cookie,
                kugouAndroidHeaders(params, "tracker.kugou.com"),
            ).text)
            if (response.optInt("status", 0) != 1 || response.optInt("error_code", 0) != 0) {
                throw kugouPlaybackApiError(response, "酷狗音乐音源换票失败")
            }
            android.util.Log.i(
                "KugouPlayback",
                "stage=v6_response qualities=${response.kugouPlayableQualityNames().joinToString(",").ifBlank { "none" }}",
            )
            privilegeCache[cacheKey] = System.currentTimeMillis() to response
            response
        }
    }

    private fun hasVipAccess(cookie: String): Boolean = membership.hasVipAccess(cookie)

    private fun playbackV5(
        track: MusicTrack,
        hash: String,
        cookie: String,
        quality: AudioQuality,
        inspectMedia: Boolean,
    ): PlaybackSource {
        val login = cookie.requiredKugouSession()
        val credentials = cookie.cookieValues()
        val clientTime = (System.currentTimeMillis() / 1_000).toString()
        val lowerHash = hash.lowercase()
        val params = linkedMapOf(
            "dfid" to login.dfid, "mid" to login.mid, "uuid" to "-",
            "appid" to KugouProtocol.appId, "clientver" to "11430",
            "clienttime" to clientTime, "token" to login.token, "userid" to login.userId,
            "album_id" to track.mediaId.ifBlank { "0" }, "area_code" to "1", "hash" to lowerHash,
            "ssa_flag" to "is_fromtrack", "version" to "11430", "page_id" to "967177915",
            "quality" to quality.kugouQuality(), "album_audio_id" to track.catalogId.ifBlank { "0" },
            "behavior" to "play", "pid" to "411", "cmd" to "26", "pidversion" to "3001",
            // 请求完整音源时始终传 IsFreePart=0，避免把概念版 VIP 曲目主动请求成试听片段。
            "IsFreePart" to "0",
            "ppage_id" to "356753938,823673182,967485191",
            "cdnBackup" to "1", "module" to "",
        ).apply {
            // 对齐概念版 UrlRequestor：有真实账号 vip_type / m_type 时透传，不凭空捏造。
            credentials["vip_type"]?.toIntOrNull()?.takeIf { it > 0 }?.let { put("vipType", it.toString()) }
            credentials["m_type"]?.toIntOrNull()?.takeIf { it >= 0 }?.let { put("mtype", it.toString()) }
        }
        params["key"] = KugouProtocol.trackerKey(lowerHash, login.mid, login.userId)
        val url = KugouProtocol.signedAndroidUrl("https://gateway.kugou.com/v5/url", params, "")
        val response = JSONObject(PlatformHttp.get(
            url,
            cookie,
            kugouAndroidHeaders(params, "trackercdn.kugou.com"),
        ).text)
        runCatching {
            android.util.Log.i(
                "KugouPlayback",
                "stage=v5_raw quality=${quality.name} status=${response.optInt("status", -1)} " +
                    "code=${response.optInt("error_code", response.optInt("errcode", 0))} " +
                    "ext=${response.optString("extName")} free=${response.optInt("is_free_part", 0)} " +
                    "hasUrl=${response.pickKugouUrl().isNotBlank()}",
            )
        }
        response.requireKugouPlaybackResponse()
        val item = response.kugouPrivilegeItem(quality.kugouQuality())
            ?: response.optJSONObject("data") ?: response
        val data = item.optJSONObject("info") ?: item
        val rawFormat = data.optString("fileType").ifBlank { data.optString("extName") }
            .ifBlank { data.optString("extname") }.ifBlank { item.optString("extname") }
            .ifBlank { response.optString("extName") }
        if (rawFormat.equals("mp4", ignoreCase = true)) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.URL_REJECTED, "酷狗音乐返回了不兼容的 MP4 音频封装")
        }
        val playUrl = data.pickKugouUrl().ifBlank { item.pickKugouUrl() }.ifBlank { response.pickKugouUrl() }
        if (playUrl.isBlank()) throw kugouMissingPlaybackUrl(response, "当前账号无法播放${quality.label}")
        val bitRate = normalizedKugouBitrate(data.optInt("bitRate", data.optInt("bitrate",
            item.optInt("bitRate", item.optInt("bitrate", 0)))))
        val format = rawFormat.ifBlank { playUrl.substringBefore('?').substringAfterLast('.', "audio") }
        val responseHash = listOf("hash", "fileHash", "file_hash", "FileHash")
            .firstNotNullOfOrNull { name -> data.optString(name).takeIf(String::isNotBlank) }.orEmpty()
        val detectedQuality = item.optInt("level").kugouQualityFromLevel()
            ?: item.optString("quality").kugouQualityFromName()
            ?: kugouPlaybackQuality(responseHash, playUrl, format, bitRate, track)
            ?: throw PlatformApiException("酷狗音乐返回了无法识别的音源")
        val media = if (inspectMedia) KugouAudioValidation.verify(playUrl, track, quality, kugouMediaHeaders(playUrl, cookie)) else null
        val actualQuality = if (quality == AudioQuality.HI_RES && detectedQuality == AudioQuality.LOSSLESS &&
            media?.bitDepth?.let { it > 16 } == true) AudioQuality.HI_RES else detectedQuality
        if (actualQuality != quality) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.QUALITY_MISMATCH, "酷狗音乐未返回${quality.displayLabel(MusicSource.KUGOU)}音源")
        }
        val trial = data.optInt("is_free_part", response.optInt("is_free_part", 0)) == 1
        if (inspectMedia && media == null) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.MEDIA_PROBE, "未获取到可验证的完整${quality.displayLabel(MusicSource.KUGOU)}音源")
        }
        return PlaybackSource(
            playUrl,
            quality,
            actualQuality,
            bitRate.takeIf { it > 0 } ?: quality.bitRate,
            format,
            trial,
            actualFormat = media?.let(::kugouMediaDescription),
            verificationPending = !inspectMedia,
        )
    }

    companion object {
        private const val SEARCH_API = "https://songsearch.kugou.com/song_search_v2"
        private const val ALBUM_SEARCH_API = "https://gateway.kugou.com/api/v3/search/album"
        private const val PLAYLIST_SEARCH_API = "https://gateway.kugou.com/api/v3/search/special"
        private const val RECOMMENDED_PLAYLIST_API = "https://m.kugou.com/plist/index&json=true"
        private const val PRIVILEGE_PLAYBACK_API = "https://gateway.kugou.com/v6/priv_url"
    }
}

internal fun normalizedKugouBitrate(value: Int): Int = if (value in 1..9_999) value * 1_000 else value

private fun kugouMediaDescription(info: KugouMediaInfo): String = when (info.mime.lowercase()) {
    "audio/flac" -> "FLAC · ${info.bitDepth}bit / ${java.math.BigDecimal(info.sampleRate)
        .divide(java.math.BigDecimal(1000)).stripTrailingZeros().toPlainString()}kHz"
    "audio/ogg", "audio/vorbis", "audio/opus" -> "OGG"
    else -> "MP3"
}

