package com.musicone.source.kugou

import com.musicone.source.sdk.SourceArtwork
import com.musicone.source.sdk.SourceTrack
import com.musicone.source.sdk.SourceTrackDetails
import com.musicone.source.sdk.TrackIdentity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KugouConceptAlignmentTest {
    private val sampleCookie = "userid=10086; token=tok-abc; KUGOU_API_MID=123456789; KUGOU_API_GUID=guid-1; dfid=realDfidValue123"
    private val sampleTrack = MusicTrack(
        "kugou-abcdef123456", MusicSource.KUGOU, "歌曲", "歌手", "专辑",
        210_000L, 0, 0, "曲", "", mediaId = "456", catalogId = "778899",
        qualityIds = mapOf(AudioQuality.STANDARD to "abcdef123456", AudioQuality.LOSSLESS to "abcdef123456"),
    )

    @Test fun deviceRegistrationEncryptsAndDecryptsRealDfid() {
        val identity = KugouDeviceIdentity(
            guid = "guid-1234",
            mid = KugouProtocol.calculateMid("guid-1234"),
            mac = "AABBCCDDEEFF",
            dev = "DEV1234567890ABC",
            dfid = "",
        )
        val fixedSeed = "a1b2c3"
        val envelope = buildKugouRegistrationEnvelope(identity.guid, fixedSeed)
        var capturedUrl = ""
        val client = KugouDeviceRegistrationClient(
            sendRaw = { url, body, headers ->
                capturedUrl = url
                assertEquals("-", headers["dfid"])
                assertTrue(body.contentEquals(envelope.base64Body))
                // 服务端使用同样 seed 的 MD5(seed) 做 AES-128-CBC 加密回传 dfid。
                val hash = KugouProtocol.md5(fixedSeed).toByteArray(Charsets.UTF_8)
                KugouLoginCrypto.encryptAes128Cbc(
                    """{"status":1,"error_code":0,"data":{"dfid":"server-dfid-8888"}}""".toByteArray(Charsets.UTF_8),
                    hash.copyOfRange(0, 16),
                    hash.copyOfRange(16, 32),
                )
            },
            clockSeconds = { 1_700_000_000L },
            seedGenerator = { fixedSeed },
        )
        val registered = client.ensureRegistered(identity)
        assertTrue(capturedUrl.contains("/risk/v3/r_register_dev?"))
        assertTrue(capturedUrl.contains("appid=3116"))
        val pValue = capturedUrl.substringAfter("p=").substringBefore('&')
        assertEquals(256, pValue.length)
        assertTrue(pValue.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals("server-dfid-8888", registered.dfid)
        assertTrue(registered.hasRegisteredDfid())
    }

    @Test fun deviceRegistrationRejectsUnassignedEmptyArrayOrDashDfid() {
        assertNull(parseKugouRegisteredDfid("""{"status":1,"error_code":0,"data":[]}"""))
        assertNull(parseKugouRegisteredDfid("""{"status":1,"error_code":0,"data":{}}"""))
        assertNull(parseKugouRegisteredDfid("""{"status":1,"error_code":0,"data":{"dfid":"-"}}"""))
        assertEquals("real-dfid", parseKugouRegisteredDfid("""{"status":1,"error_code":0,"data":{"dfid":"real-dfid"}}"""))
    }

    @Test fun tokenRefreshWorksWithoutT1AndSeparatesExpiredFromRiskControl() {
        val refreshClient = KugouTokenRefreshClient(
            sendJson = { url, body, _, _ ->
                assertTrue(url.contains("/v5/login_by_token?"))
                val json = JSONObject(body)
                assertEquals("10086", json.getString("userid"))
                assertTrue(json.getString("p3").isNotBlank())
                assertTrue(json.getString("pk").isNotBlank())
                assertTrue(json.getString("t1").isNotBlank())
                JSONObject(
                    """{"status":1,"error_code":0,"data":{"token":"new-tok-xyz","t1":"new-t1","vip_type":6,"vip_token":"vt-1"}}""",
                )
            },
            clockMs = { 1_700_000_000_000L },
        )
        val refreshed = refreshClient.refresh(sampleCookie)
        assertNotNull(refreshed.refreshedCookie)
        assertFalse(refreshed.sessionExpired)
        val newValues = refreshed.refreshedCookie!!.cookieValues()
        assertEquals("new-tok-xyz", newValues["token"])
        assertEquals("new-t1", newValues["t1"])
        assertEquals("6", newValues["vip_type"])
        assertEquals("vt-1", newValues["vip_token"])

        val expiredClient = KugouTokenRefreshClient(
            sendJson = { _, _, _, _ -> JSONObject("""{"status":0,"error_code":20017,"error":"token expired"}""") },
        )
        val expired = expiredClient.refresh(sampleCookie)
        assertNull(expired.refreshedCookie)
        assertTrue(expired.sessionExpired)
        assertEquals(20017, expired.errorCode)

        val riskClient = KugouTokenRefreshClient(
            sendJson = { _, _, _, _ -> JSONObject("""{"status":0,"error_code":20028,"error":"risk control"}""") },
        )
        val risk = riskClient.refresh(sampleCookie)
        assertNull(risk.refreshedCookie)
        assertFalse(risk.sessionExpired)
        assertEquals(20028, risk.errorCode)
    }

    private fun httpJson(json: String, headers: Map<String, List<String>> = emptyMap()) =
        PlatformHttpResponse(200, json.toByteArray(Charsets.UTF_8), headers)

    @Test fun authPlaybackExecutesThreeStepFlowAndRefreshesOn35007() {
        var verifyCount = 0
        var authCount = 0
        var trackerUrl = ""
        var trackerHeaders: Map<String, String> = emptyMap()
        val client = KugouAuthPlaybackClient(
            get = { url, _, headers ->
                when {
                    url.contains("/v1/user_verify?") -> {
                        verifyCount += 1
                        assertEquals("trackercdngz.kugou.com", headers["x-router"])
                        httpJson("""{"status":1,"error_code":0,"data":{"auth":"user-auth-$verifyCount"}}""")
                    }
                    url.contains("/v1/authorization?") -> {
                        authCount += 1
                        assertEquals("trackercdngz.kugou.com", headers["x-router"])
                        if (authCount == 1) {
                            // 首次触发 35007，验证自动重拉 user_verify 再取 authorization。
                            httpJson("""{"status":0,"error_code":35007,"error":"verify expired"}""")
                        } else {
                            httpJson("""{"status":1,"error_code":0,"data":{"auth":"song-auth-$authCount","open_time":"1700000100"}}""")
                        }
                    }
                    url.contains("/tracker/v5/url?") -> {
                        trackerUrl = url
                        trackerHeaders = headers
                        httpJson("""{"status":1,"extName":"flac","url":["https://fs.open.kugou.com/song.flac"],"timeLength":210000,"bitRate":960}""")
                    }
                    else -> error("未知请求：$url")
                }
            },
            clockSeconds = { 1_700_000_000L },
        )
        val result = client.requestTrackerUrl(sampleTrack, "ABCDEF123456", sampleCookie, AudioQuality.LOSSLESS)
        assertEquals(2, verifyCount)
        assertEquals(2, authCount)
        assertTrue(trackerUrl.contains("version=11430"))
        assertTrue(trackerUrl.contains("clientver=11561"))
        assertTrue(trackerUrl.contains("need_ogg=1"))
        assertTrue(trackerUrl.contains("album_audio_id=778899"))
        assertFalse(trackerHeaders.containsKey("x-router"))
        assertEquals("https://fs.open.kugou.com/song.flac", result.playUrl)
        assertFalse(result.isFreePart)

        // 二次请求应命中 user_verify 内存缓存，不再重新请求 user_verify。
        client.requestTrackerUrl(sampleTrack, "ABCDEF123456", sampleCookie, AudioQuality.EXHIGH)
        assertEquals(2, verifyCount)
        assertEquals(3, authCount)
    }

    @Test fun authPlaybackRejectsMp4AndClassifiesSsaHeaderAsRiskNotSessionExpired() {
        val mp4Client = KugouAuthPlaybackClient(
            get = { url, _, _ ->
                when {
                    url.contains("/v1/user_verify?") -> httpJson("""{"status":1,"data":{"auth":"u"}}""")
                    url.contains("/v1/authorization?") -> httpJson("""{"status":1,"data":{"auth":"s","open_time":"1"}}""")
                    else -> httpJson("""{"status":1,"extName":"mp4","url":["https://fs.open.kugou.com/mv.mp4"]}""")
                }
            },
        )
        val mp4Error = runCatching {
            mp4Client.requestTrackerUrl(sampleTrack, "ABCDEF123456", sampleCookie, AudioQuality.STANDARD)
        }.exceptionOrNull()
        assertTrue(mp4Error is KugouPlaybackFailure)

        val ssaClient = KugouAuthPlaybackClient(
            get = { url, _, _ ->
                when {
                    url.contains("/v1/user_verify?") -> httpJson("""{"status":1,"data":{"auth":"u"}}""")
                    url.contains("/v1/authorization?") -> httpJson("""{"status":1,"data":{"auth":"s","open_time":"1"}}""")
                    else -> httpJson("""{"status":0,"error_code":0}""", mapOf("ssa-code" to listOf("20028")))
                }
            },
        )
        val ssaError = runCatching {
            ssaClient.requestTrackerUrl(sampleTrack, "ABCDEF123456", sampleCookie, AudioQuality.STANDARD)
        }.exceptionOrNull() as KugouPlaybackBlocked
        assertFalse(ssaError.sessionExpired)
    }

    @Test fun audioValidationAllowsVorbisAndOpusForConceptOggPlayback() {
        assertTrue(kugouMediaMatches(KugouMediaInfo(210_000L, "audio/vorbis"), 210_000L, AudioQuality.STANDARD))
        assertTrue(kugouMediaMatches(KugouMediaInfo(210_000L, "audio/opus"), 210_000L, AudioQuality.STANDARD))
        assertTrue(kugouMediaMatches(KugouMediaInfo(210_000L, "audio/vorbis"), 210_000L, AudioQuality.EXHIGH))
        assertTrue(kugouMediaMatches(KugouMediaInfo(210_000L, "audio/opus"), 210_000L, AudioQuality.EXHIGH))
        // 概念版 OGG 流估算时长偏小 3%~12% 仍为完整歌曲，必须放行；典型 30s/60s 试听继续拦截。
        assertTrue(kugouMediaMatches(KugouMediaInfo(160_731L, "audio/vorbis"), 165_000L, AudioQuality.STANDARD))
        assertTrue(kugouMediaMatches(KugouMediaInfo(296_932L, "audio/vorbis"), 328_000L, AudioQuality.STANDARD))
        assertTrue(kugouMediaMatches(KugouMediaInfo(163_561L, "audio/vorbis"), 184_000L, AudioQuality.STANDARD))
        assertFalse(kugouMediaMatches(KugouMediaInfo(60_000L, "audio/vorbis"), 240_000L, AudioQuality.STANDARD))
        assertFalse(kugouMediaMatches(KugouMediaInfo(30_000L, "audio/vorbis"), 180_000L, AudioQuality.STANDARD))
        assertFalse(kugouMediaMatches(KugouMediaInfo(210_000L, "video/mp4"), 210_000L, AudioQuality.STANDARD))
        assertEquals(
            AudioQuality.EXHIGH,
            kugouPlaybackQuality("", "https://fs.open.kugou.com/track.ogg", "vorbis", 320, sampleTrack),
        )
        assertEquals(
            AudioQuality.STANDARD,
            kugouPlaybackQuality("", "https://fs.open.kugou.com/track.ogg", "opus", 128, sampleTrack),
        )
    }

    @Test fun sessionUsesStableFallbackDfidInsteadOfDashWhenUnregistered() {
        val cookieWithoutDfid = "userid=10086; token=tok-abc; KUGOU_API_MID=123456789"
        val first = cookieWithoutDfid.requiredKugouSession().dfid
        val second = cookieWithoutDfid.requiredKugouSession().dfid
        assertNotEquals("-", first)
        assertEquals(24, first.length)
        assertEquals(first, second)
    }

    @Test fun resourceEnrichmentExtractsAllTiersAndDetectsErrnoSixRemoval() {
        val base = MusicTrack("kugou-base", MusicSource.KUGOU, "歌曲", "歌手", "专辑", 200_000, 0, 0, "曲", "")
        val allRequest = kugouAllQualitiesResourceRequest(base).getJSONArray("qualities")
        assertEquals(9, allRequest.length())
        val multiTier = JSONObject(
            """{"data":[{"album_audio_id":555,"album_id":66,"relate_goods":[
                {"quality":"128","hash":"h128"},
                {"quality":"320","hash":"h320"},
                {"quality":"flac","hash":"hflac"},
                {"quality":"high","hash":"hhigh"}
            ]}]}""",
        ).toKugouResourceEnrichment(base)
        assertFalse(multiTier.resourceRemoved)
        assertEquals("555", multiTier.track.catalogId)
        assertEquals("66", multiTier.track.mediaId)
        assertEquals("h128", multiTier.track.qualityIds[AudioQuality.STANDARD])
        assertEquals("h320", multiTier.track.qualityIds[AudioQuality.EXHIGH])
        assertEquals("hflac", multiTier.track.qualityIds[AudioQuality.LOSSLESS])
        assertEquals("hhigh", multiTier.track.qualityIds[AudioQuality.HI_RES])

        val removed = JSONObject("""{"data":[{"_errno":6}]}""").toKugouResourceEnrichment(base)
        assertTrue(removed.resourceRemoved)
    }

    @Test fun unionVipAndAdVipRecognizeConceptEditionMembership() {
        for (type in listOf("svip", "tvip", "wvip", "dvip", "qvip", "evip")) {
            assertEquals(
                "应识别概念版权益 $type",
                true,
                parseKugouUnionVip(
                    JSONObject("""{"status":1,"error_code":0,"data":{"busi_vip":[{"product_type":"$type","is_vip":1}]}}"""),
                ),
            )
        }
        assertEquals(
            true,
            parseKugouUnionVip(
                JSONObject("""{"status":1,"error_code":0,"data":{"vip_type":6,"m_type":0}}"""),
            ),
        )
        assertEquals(
            true,
            parseKugouUnionVip(
                JSONObject("""{"status":1,"error_code":0,"data":{"user_type":16,"m_type":0}}"""),
            ),
        )
        assertEquals(
            false,
            parseKugouUnionVip(
                JSONObject("""{"status":1,"error_code":0,"data":{"vip_type":0,"m_type":0,"user_type":0,"busi_vip":[]}}"""),
            ),
        )
        assertEquals(
            true,
            parseKugouAdVipTime(
                JSONObject("""{"status":1,"error_code":0,"data":{"vip_end_time":1700003600}}"""),
                nowMs = 1_700_000_000_000L,
            ),
        )
        assertEquals(
            false,
            parseKugouAdVipTime(
                JSONObject("""{"status":1,"error_code":0,"data":{"vip_end_time":1699999000}}"""),
                nowMs = 1_700_000_000_000L,
            ),
        )
    }

    @Test fun membershipVerifyAccountDistinguishesExpiredFromRiskAndReadsConceptUnionVip() {
        val conceptVipClient = KugouMembershipClient(
            load = { JSONObject("""{"status":1,"error_code":0,"data":{"nickname":"概念用户","vip_type":0,"m_type":0}}""") },
            loadUnionVip = { JSONObject("""{"status":1,"error_code":0,"data":{"busi_vip":[{"product_type":"svip","is_vip":1}]}}""") },
            loadAdVipTime = { JSONObject("""{"status":1,"error_code":0,"data":{"vip_end_time":0}}""") },
        )
        val vipResult = conceptVipClient.verifyAccount(sampleCookie)
        assertFalse(vipResult.sessionExpired)
        assertEquals(true, vipResult.hasVipAccess)
        assertEquals("概念用户", vipResult.nickname)
        assertTrue(conceptVipClient.hasVipAccess(sampleCookie))

        val expiredClient = KugouMembershipClient(
            load = { JSONObject("""{"status":0,"error_code":20017,"error":"token expired"}""") },
        )
        val expiredResult = expiredClient.verifyAccount(sampleCookie)
        assertTrue(expiredResult.sessionExpired)
        assertEquals(20017, expiredResult.errorCode)

        val riskClient = KugouMembershipClient(
            load = { JSONObject("""{"status":0,"error_code":20028,"error":"risk control"}""") },
        )
        val riskResult = riskClient.verifyAccount(sampleCookie)
        assertFalse(riskResult.sessionExpired)
        assertEquals(20028, riskResult.errorCode)

        // 概念版联合 VIP 接口异常失败时，不能拿 get_my_info 的 m_type=0 把账号错锁成确定非会员。
        val unionFailedClient = KugouMembershipClient(
            load = { JSONObject("""{"status":1,"error_code":0,"data":{"vip_type":0,"m_type":0}}""") },
            loadUnionVip = { throw java.io.IOException("timeout") },
            loadAdVipTime = { JSONObject("""{"status":1,"error_code":0,"data":{"vip_end_time":0}}""") },
        )
        assertNull(unionFailedClient.detectMembership(sampleCookie))
        assertNull(unionFailedClient.verifyAccount(sampleCookie).hasVipAccess)
    }

    @Test fun qrStatusAndPollingScheduleMatchConceptBehavior() {
        assertEquals(PlatformQrLoginStatus.EXPIRED, parseKugouQrStatus(0))
        assertEquals(PlatformQrLoginStatus.WAITING_SCAN, parseKugouQrStatus(1))
        assertEquals(PlatformQrLoginStatus.WAITING_CONFIRM, parseKugouQrStatus(2))
        assertEquals(PlatformQrLoginStatus.WAITING_CONFIRM, parseKugouQrStatus(3))
        assertEquals(PlatformQrLoginStatus.SUCCESS, parseKugouQrStatus(4))
        assertEquals(1_000L, kugouQrPollDelayMs(0L))
        assertEquals(1_000L, kugouQrPollDelayMs(59_999L))
        assertEquals(4_000L, kugouQrPollDelayMs(60_000L))
    }

    @Test fun lyricsLeadTimeKrcOffsetAndConceptSearchCandidatesAreAligned() {
        val entry = KugouSourceEntry()
        assertEquals(265L, entry.descriptor.presentation.lineLeadMs)
        assertEquals(115L, entry.descriptor.presentation.wordLeadMs)

        val positiveOffsetKrc = """
            [offset:250]
            [1000,1000]<0,500,0>你<500,500,0>好
            [100,400]<0,400,0>前奏
        """.trimIndent()
        val parsedPositive = parseKugouKrc(positiveOffsetKrc)
        assertEquals(2, parsedPositive.size)
        assertEquals(0L, parsedPositive[0].timeMs)
        assertEquals(750L, parsedPositive[1].timeMs)
        assertEquals(750L, parsedPositive[1].words.first().startMs)
        assertEquals(CURRENT_KUGOU_LYRIC_PARSER_VERSION, parsedPositive[1].parserVersion)

        val negativeOffsetKrc = """
            [offset:-150]
            [1000,1000]<0,500,0>世<500,500,0>界
        """.trimIndent()
        val parsedNegative = parseKugouKrc(negativeOffsetKrc)
        assertEquals(1150L, parsedNegative.single().timeMs)

        val searchJson = JSONObject(
            """{
                "candidates":[
                    {"id":"1","accesskey":"k1","krctype":0,"contenttype":0,"score":90},
                    {"id":"2","accesskey":"k2","krctype":1,"contenttype":0,"score":70}
                ],
                "ugccandidates":[
                    {"id":"2","accesskey":"k2","krctype":1,"contenttype":0,"score":99},
                    {"id":"3","accesskey":"k3","krctype":1,"contenttype":0,"score":95}
                ]
            }""",
        )
        val ordered = selectKugouLyricCandidates(searchJson)
        assertEquals(listOf("3", "2", "1"), ordered.map { it.getString("id") })

        val requestedUrls = mutableListOf<String>()
        val lyricsClient = KugouLyricsClient(
            get = { url, _, _ ->
                requestedUrls += url
                when {
                    url.contains("lyrics.kugou.com/v1/search?") -> """{"candidates":[]}"""
                    url.contains("lyrics.kugou.com/search?") -> """{"candidates":[{"id":"9","accesskey":"ak","krctype":0,"contenttype":0,"score":80}]}"""
                    url.contains("lyrics.kugou.com/download?") -> """{"fmt":"lrc","content":"[00:01.00]测试歌词"}"""
                    else -> error("未知请求：$url")
                }
            },
        )
        val track = MusicTrack(
            "kugou-hash1", MusicSource.KUGOU, "歌名", "歌手", "专辑", 180_000, 0, 0, "歌", "",
            catalogId = "654321", qualityIds = mapOf(AudioQuality.STANDARD to "hash1"),
        )
        val result = lyricsClient.lyrics(track, sampleCookie)
        assertTrue(requestedUrls[0].contains("/v1/search?"))
        assertTrue(requestedUrls[0].contains("album_audio_id=654321"))
        assertTrue(requestedUrls[1].contains("/search?"))
        assertEquals("测试歌词", result.single().text)
    }

    @Test fun recentReporterResolvesMissingMixSongIdBeforeUpload() = runBlocking {
        var uploadedBody = JSONObject()
        val reporter = KugouRecentReporter(
            client = KugouContentClient(KugouContentTransport { request, _ ->
                assertTrue(request.path in setOf("/playhistory/youth/v1/upload_songs", "/playhistory/v1/upload_songs"))
                uploadedBody = requireNotNull(request.body)
                assertEquals(1, uploadedBody.getInt("type"))
                JSONObject("""{"status":1,"error_code":0}""")
            }),
            now = { 1_700_000_000L },
        )
        val details = SourceTrackDetails(
            track = SourceTrack(
                identity = TrackIdentity(KUGOU_SOURCE_ID, "10086", "hash1"),
                title = "歌曲",
                artists = listOf("歌手"),
                artworkUrl = null,
                opaqueData = mapOf("catalogId" to ""),
            ),
            stableId = "kugou-hash1",
            album = "专辑",
            durationMs = 180_000L,
            artwork = SourceArtwork(null, 0L, 0L, "歌"),
        )
        reporter.report(details, sampleCookie) { _, _ -> 888999L }
        val song = uploadedBody.getJSONArray("songs").getJSONObject(0)
        assertEquals(888999L, song.getLong("mxid"))
        assertEquals(1_700_000_000L, song.getLong("ot"))
    }

    @Test fun settingsCapabilityAndDailyVipClaimUpgradeWorkAsExpected() {
        val entry = KugouSourceEntry()
        assertTrue(com.musicone.source.sdk.SourceCapability.SETTINGS in entry.descriptor.capabilities)
        assertNotNull(entry.settings)

        assertEquals(
            setOf("2026-11-29", "2026-11-30"),
            parseKugouClaimedVipDays(
                JSONObject("""{"status":1,"data":{"list":[{"receive_day":"2026-11-29"},{"day":"2026-11-30 12:00:00"}]}}"""),
            ),
        )

        val called = mutableListOf<String>()
        val client = KugouDailyVipClient(
            sendGet = { url, _, _ ->
                called += url
                JSONObject("""{"status":1,"error_code":0,"data":{"list":[{"day":"2026-11-29"}]}}""")
            },
            sendPostForm = { url, _, _ ->
                called += url
                JSONObject("""{"status":1,"error_code":0}""")
            },
            clockMs = { 1_700_000_000_000L },
        )
        val first = client.claimAndUpgradeToday(sampleCookie, "2026-11-30")
        assertTrue(first.succeeded)
        assertFalse(first.alreadyClaimed)
        assertTrue(first.upgraded)
        assertEquals(3, called.size)
        assertTrue(called[0].contains("/youth/v1/activity/get_month_vip_record?"))
        assertTrue(called[1].contains("/youth/v1/recharge/receive_vip_listen_song?"))
        assertTrue(called[1].contains("source_id=90139"))
        assertTrue(called[1].contains("receive_day=2026-11-30"))
        assertTrue(called[2].contains("/youth/v1/listen_song/upgrade_vip_reward?"))
        assertTrue(called[2].contains("kugouid=10086"))
        assertTrue(called[2].contains("ad_type=1"))

        val calledAlready = mutableListOf<String>()
        val alreadyClient = KugouDailyVipClient(
            sendGet = { url, _, _ ->
                calledAlready += url
                JSONObject("""{"status":1,"error_code":0,"data":{"list":[{"receive_day":"2026-11-30"}]}}""")
            },
            sendPostForm = { url, _, _ ->
                calledAlready += url
                JSONObject("""{"status":1,"error_code":0}""")
            },
        )
        val second = alreadyClient.claimAndUpgradeToday(sampleCookie, "2026-11-30")
        assertTrue(second.succeeded)
        assertTrue(second.alreadyClaimed)
        assertTrue(second.upgraded)
        assertEquals(2, calledAlready.size)
        assertTrue(calledAlready[1].contains("/youth/v1/listen_song/upgrade_vip_reward?"))
    }
}
