package com.musicone.source.qq.internal

import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/** 官方安卓统一扫码推送事件。 */
internal sealed interface QqAndroidQrEvent {
    data class Scanned(val appName: String, val appType: Int, val expiresIn: Long) : QqAndroidQrEvent
    data class Authorized(val uin: String, val qrcodeId: String, val musicKey: String, val appType: Int) : QqAndroidQrEvent
    data object Canceled : QqAndroidQrEvent
    data object Failed : QqAndroidQrEvent
    data object Ignored : QqAndroidQrEvent
}

/** 解析来自 MQTT 5.0 或长轮询的官方扫码推送事件。 */
internal fun parseQqAndroidQrEvent(type: String, payloadText: String): QqAndroidQrEvent {
    val payload = runCatching { JSONObject(payloadText) }.getOrNull() ?: JSONObject()
    return when (type) {
        "scanned" -> QqAndroidQrEvent.Scanned(
            appName = payload.optString("appName").trim(),
            appType = payload.optInt("appType", 0),
            expiresIn = payload.optLong("expiresIn", 0L),
        )
        "cookies" -> {
            val cookies = payload.optJSONObject("cookies") ?: return QqAndroidQrEvent.Ignored
            val uin = cookies.optJSONObject("qqmusic_uin")?.optString("value").orEmpty().trim()
            val qrId = cookies.optJSONObject("qrcode_id")?.optString("value").orEmpty().trim()
            val key = cookies.optJSONObject("qqmusic_key")?.optString("value").orEmpty().trim()
            if (uin.isBlank() || qrId.isBlank() || key.isBlank()) QqAndroidQrEvent.Ignored
            else QqAndroidQrEvent.Authorized(uin, qrId, key, payload.optInt("appType", 0))
        }
        "canceled" -> QqAndroidQrEvent.Canceled
        "loginFailed" -> QqAndroidQrEvent.Failed
        else -> QqAndroidQrEvent.Ignored
    }
}

/**
 * 官方安卓客户端统一扫码登录（`LOGIN_SCAN_QRCODE = 6`）：
 * 1. `CreateQRCode` 生成支持 QQ / 微信 / QQ音乐三端扫描的统一二维码；
 * 2. 通过 `wss://mu.y.qq.com/ws/handshake`（MQTT 5.0）实时接收推送，异常时回退 `longpolling/api/v1/subscribe`；
 * 3. 收到授权凭据后调用 `music.login.LoginServer/Login`（`tmeLoginType=6, tmeLoginMethod=6`）签发官方安卓票据。
 */
internal class QqAndroidQrClient(
    private val postJson: (url: String, body: String, cookie: String, headers: Map<String, String>, readTimeoutMs: Int) -> PlatformHttpResponse =
        { url, body, cookie, headers, readTimeoutMs ->
            PlatformHttp.postJson(url, body, cookie = cookie, headers = headers, readTimeoutMs = readTimeoutMs)
        },
    private val openPushSession: (String) -> QqAndroidQrPushSession = { qrcodeId ->
        QqAndroidQrSocket(qrcodeId).also { it.connect() }
    },
    private val pollTimeoutMs: Long = 18_000L,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
    private val diagnostic: (String) -> Unit = { Log.w("QqAndroidQr", it) },
) {
    private val activeSessions = ConcurrentHashMap<String, QqAndroidQrPushSession>()
    private val lastMessageIds = ConcurrentHashMap<String, String>()
    private val scannedAppTypes = ConcurrentHashMap<String, Int>()

    fun createQrCode(deviceId: String): PlatformQrChallenge {
        val body = JSONObject()
            .put("comm", JSONObject())
            .put("req_0", JSONObject()
                .put("module", "music.login.LoginServer")
                .put("method", "CreateQRCode")
                .put("param", JSONObject()
                    .put("tmeAppID", "qqmusic")
                    .put("ct", 11)
                    .put("cv", QQ_ANDROID_CLIENT_VERSION)))
        val raw = postJson(
            MUSIC_U_API,
            body.toString(),
            "",
            mapOf("Referer" to "https://y.qq.com/", "User-Agent" to QQ_ANDROID_USER_AGENT),
            15_000,
        )
        val root = JSONObject(raw.text)
        if (root.optInt("code", -1) != 0) throw qqLoginError(root, "获取登录二维码失败")
        val item = root.optJSONObject("req_0") ?: throw PlatformApiException("QQ 音乐未返回二维码数据")
        if (item.optInt("code", -1) != 0) throw qqLoginError(item, "获取登录二维码失败")
        val data = item.optJSONObject("data") ?: throw PlatformApiException("QQ 音乐未返回二维码内容")
        val qrcodeId = data.optString("qrcodeID").trim()
        if (qrcodeId.isBlank()) throw PlatformApiException("QQ 音乐未返回二维码会话标识")
        val rawImage = data.optString("qrcode").trim()
        val pureBase64 = rawImage.substringAfter("base64,", rawImage).trim()
        val imageBytes = decodeBase64Bytes(pureBase64)
        if (pureBase64.isBlank() || !qqQrImage(imageBytes)) {
            throw PlatformApiException("QQ 音乐未返回有效的二维码图片，请重试")
        }
        val expiresIn = data.optLong("expiresIn", DEFAULT_QR_EXPIRES_SECONDS)
            .coerceIn(60L, 1_800L)
        val webConf = runCatching { JSONObject(data.optString("webConf")) }.getOrNull()
        val scanDesc = webConf?.optString("qrcodeDesc").orEmpty().trim()
            .ifBlank { DEFAULT_SCAN_MESSAGE }
        diagnostic("CreateQRCode 成功: expiresIn=${expiresIn}s, bytes=${imageBytes.size}")
        return PlatformQrChallenge(
            source = MusicSource.QQ,
            key = qrcodeId,
            imageBase64 = pureBase64,
            loginMethod = PlatformLoginMethod.QR_CODE,
            deviceId = deviceId,
            scanMessage = scanDesc,
            expiresInSeconds = expiresIn,
        )
    }

    fun checkQrCode(challenge: PlatformQrChallenge): PlatformQrResult {
        require(challenge.source == MusicSource.QQ)
        val qrcodeId = challenge.key
        if (qrcodeId.isBlank()) throw PlatformApiException("扫码会话已失效，请重新生成二维码")
        val event = pollNextEvent(qrcodeId)
        return when (event) {
            null, QqAndroidQrEvent.Ignored -> PlatformQrResult(
                status = PlatformQrLoginStatus.WAITING_SCAN,
                message = challenge.scanMessage.ifBlank { DEFAULT_SCAN_MESSAGE },
                credential = challenge.credentialSeed,
            )
            is QqAndroidQrEvent.Scanned -> {
                if (event.appType != 0) scannedAppTypes[qrcodeId] = event.appType
                val appLabel = event.appName.takeIf(String::isNotBlank)
                val message = if (appLabel != null) "已在${appLabel}扫描，请在手机上确认登录"
                else "已扫码，请在手机上确认登录"
                PlatformQrResult(
                    status = PlatformQrLoginStatus.WAITING_CONFIRM,
                    message = message,
                    credential = challenge.credentialSeed,
                )
            }
            is QqAndroidQrEvent.Authorized -> {
                closeSession(qrcodeId)
                val login = exchangeLogin(
                    uin = event.uin,
                    qrcodeId = event.qrcodeId,
                    token = event.musicKey,
                    deviceId = challenge.deviceId,
                    verificationCredential = challenge.verificationCredential,
                )
                PlatformQrResult(
                    status = PlatformQrLoginStatus.SUCCESS,
                    message = "登录成功",
                    credential = login.cookie,
                    account = login.account,
                )
            }
            QqAndroidQrEvent.Canceled -> {
                closeSession(qrcodeId)
                PlatformQrResult(
                    status = PlatformQrLoginStatus.FAILED,
                    message = "已取消登录，请点击刷新二维码",
                    credential = challenge.credentialSeed,
                )
            }
            QqAndroidQrEvent.Failed -> {
                closeSession(qrcodeId)
                PlatformQrResult(
                    status = PlatformQrLoginStatus.FAILED,
                    message = "授权失败，请点击刷新二维码重试",
                    credential = challenge.credentialSeed,
                )
            }
        }
    }

    /** 释放指定二维码的实时连接与临时状态，离页或刷新时必须调用。 */
    fun closeSession(qrcodeId: String) {
        if (qrcodeId.isBlank()) return
        activeSessions.remove(qrcodeId)?.let { runCatching { it.close() } }
        lastMessageIds.remove(qrcodeId)
        scannedAppTypes.remove(qrcodeId)
    }

    fun closeAll() {
        val keys = activeSessions.keys.toList()
        keys.forEach(::closeSession)
    }

    internal fun exchangeLogin(
        uin: String,
        qrcodeId: String,
        token: String,
        deviceId: String,
        verificationCredential: String = "",
    ): QqSmsLoginResult {
        val comm = qqAndroidLoginComm(deviceId, login = true)
            .put("tmeLoginType", 6)
            .put("tmeLoginMethod", 6)
        val body = JSONObject()
            .put("comm", comm)
            .put("qrLogin", JSONObject()
                .put("module", "music.login.LoginServer")
                .put("method", "Login")
                .put("param", JSONObject()
                    .put("tmeAppID", "qqmusic")
                    .put("str_musicid", uin)
                    .put("qrCodeID", qrcodeId)
                    .put("token", token)))
        val raw = postJson(
            MUSIC_U_API,
            body.toString(),
            verificationCredential,
            mapOf("Referer" to "https://y.qq.com/", "User-Agent" to QQ_ANDROID_USER_AGENT),
            20_000,
        )
        val root = JSONObject(raw.text)
        if (root.optInt("code", -1) != 0) throw qqLoginError(root, "QQ 音乐扫码登录失败", "二维码已过期，请重新扫码")
        val result = root.optJSONObject("qrLogin") ?: throw PlatformApiException("QQ 音乐未返回扫码登录结果")
        val mergedCookie = mergePlatformCredentials(verificationCredential, raw.cookies().asCookieHeader())
        result.throwIfQqSecurityVerificationRequired(mergedCookie)
        if (result.optInt("code", -1) != 0) throw qqLoginError(result, "QQ 音乐扫码登录失败", "二维码已过期，请重新扫码")
        val data = result.optJSONObject("data") ?: throw PlatformApiException("QQ 音乐未返回登录凭据")
        val musicKey = listOf("musickey", "music_key", "qqmusic_key", "qm_keyst", "strMusicKey")
            .firstNotNullOfOrNull { data.optString(it).takeIf(String::isNotBlank) }.orEmpty()
        // 对齐官方 t0.java：loginType 优先取服务端返回，缺省时按 musickey 前缀区分微信(1)/QQ(2)
        val resolvedLoginType = data.optInt("loginType", 0).takeIf { it == 1 || it == 2 }
            ?: if (musicKey.startsWith("W_X")) 1 else 2
        data.put("loginType", resolvedLoginType)
        // 对齐官方 t0.java:78/110（o1.f0("3")）：官方安卓扫码换票后统一归入 tmeLoginMethod=3 续期链路
        return data.toQqSmsLoginResult(
            baseCookie = mergedCookie,
            loginMethod = QQ_LOGIN_METHOD_ANDROID_UNIFIED,
            refreshedAtSeconds = nowSeconds(),
        )
    }

    private fun pollNextEvent(qrcodeId: String): QqAndroidQrEvent? {
        val mqttAttempt = runCatchingCancellable {
            val session = getOrOpenSession(qrcodeId)
            val publish = session.pollPublish(pollTimeoutMs) ?: return@runCatchingCancellable null
            val msgId = publish.userProperties["msgID"].orEmpty()
            if (msgId.isNotBlank()) lastMessageIds[qrcodeId] = msgId
            val type = publish.userProperties["type"].orEmpty()
            val payload = publish.payload.toString(StandardCharsets.UTF_8)
            parseQqAndroidQrEvent(type, payload)
        }
        if (mqttAttempt.isSuccess) return mqttAttempt.getOrNull()
        val mqttError = mqttAttempt.exceptionOrNull()
        diagnostic("MQTT 通道异常，切换长轮询兜底：${mqttError?.javaClass?.simpleName}")
        activeSessions.remove(qrcodeId)?.let { runCatching { it.close() } }
        return pollViaLongPolling(qrcodeId, mqttError)
    }

    private fun getOrOpenSession(qrcodeId: String): QqAndroidQrPushSession {
        activeSessions[qrcodeId]?.let { return it }
        val opened = openPushSession(qrcodeId)
        val existing = activeSessions.putIfAbsentCompat(qrcodeId, opened)
        if (existing != null) {
            runCatching { opened.close() }
            return existing
        }
        return opened
    }

    private fun pollViaLongPolling(qrcodeId: String, primaryError: Throwable?): QqAndroidQrEvent? {
        val lpBody = JSONObject()
            .put("topicFilter", "${QqAndroidQrSocket.QR_TOPIC_PREFIX}$qrcodeId")
            .put("userID", qrcodeId)
            .put("lastMsgID", lastMessageIds[qrcodeId].orEmpty().ifBlank { "0" })
            .put("clientTag", "management.user")
            .put("hashTag", qrcodeId)
        val raw = try {
            postJson(
                LONG_POLLING_API,
                lpBody.toString(),
                "",
                mapOf(
                    "x-goms-serial" to "json",
                    "Origin" to "https://y.qq.com",
                    "Referer" to "https://y.qq.com/",
                    "User-Agent" to QQ_ANDROID_USER_AGENT,
                ),
                pollTimeoutMs.toInt().coerceIn(5_000, 30_000),
            )
        } catch (_: SocketTimeoutException) {
            return null
        } catch (error: IOException) {
            throw primaryError ?: error
        }
        val json = runCatching { JSONObject(raw.text) }.getOrNull() ?: return null
        val packets = json.optJSONArray("packets") ?: return null
        var latest: QqAndroidQrEvent? = null
        for (i in 0 until packets.length()) {
            val pkt = packets.optJSONObject(i) ?: continue
            val metadata = pkt.optJSONObject("metadata") ?: JSONObject()
            val msgId = metadata.optString("msgID").trim()
            if (msgId.isNotBlank()) lastMessageIds[qrcodeId] = msgId
            val type = metadata.optString("type").trim()
            val payloadEncoded = pkt.optString("payload").trim()
            val payloadText = decodeBase64Bytes(payloadEncoded).toString(StandardCharsets.UTF_8)
            val parsed = parseQqAndroidQrEvent(type, payloadText)
            if (parsed !is QqAndroidQrEvent.Ignored) {
                latest = parsed
                if (parsed is QqAndroidQrEvent.Authorized) return parsed
            }
        }
        return latest
    }

    companion object {
        private const val MUSIC_U_API = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        private const val LONG_POLLING_API = "https://mu.y.qq.com/longpolling/api/v1/subscribe"
        private const val DEFAULT_QR_EXPIRES_SECONDS = 900L
        const val DEFAULT_SCAN_MESSAGE = "使用 QQ / 微信 / QQ音乐扫码授权登录"
    }
}

/** 兼容 minSdk 23 的 ConcurrentHashMap 插入辅助（避免直接触发 API 24 Map.putIfAbsent 检查）。 */
private fun <K : Any, V : Any> ConcurrentHashMap<K, V>.putIfAbsentCompat(key: K, value: V): V? = synchronized(this) {
    val current = this[key]
    if (current != null) current else {
        this[key] = value
        null
    }
}

/** 零依赖标准 Base64 解码，确保 Android 与 JVM 单元测试表现一致。 */
internal fun decodeBase64Bytes(input: String): ByteArray {
    val clean = input.filter { !it.isWhitespace() }
    if (clean.isEmpty()) return ByteArray(0)
    val out = ByteArray((clean.length * 3) / 4)
    var outPos = 0
    var acc = 0
    var bits = 0
    for (ch in clean) {
        if (ch == '=') break
        val value = when (ch) {
            in 'A'..'Z' -> ch - 'A'
            in 'a'..'z' -> ch - 'a' + 26
            in '0'..'9' -> ch - '0' + 52
            '+', '-' -> 62
            '/', '_' -> 63
            else -> return ByteArray(0)
        }
        acc = (acc shl 6) or value
        bits += 6
        if (bits >= 8) {
            bits -= 8
            if (outPos < out.size) out[outPos++] = ((acc ushr bits) and 0xFF).toByte()
        }
    }
    return out.copyOf(outPos)
}
