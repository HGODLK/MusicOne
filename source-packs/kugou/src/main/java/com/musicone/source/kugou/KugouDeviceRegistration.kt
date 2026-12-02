package com.musicone.source.kugou

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** 概念版持久化的设备指纹与注册后的 dfid。 */
internal data class KugouDeviceIdentity(
    val guid: String,
    val mid: String,
    val mac: String,
    val dev: String,
    val dfid: String = "",
) {
    fun hasRegisteredDfid(): Boolean = KugouProtocol.isRegisteredDfid(dfid)

    fun toCookieMap(): Map<String, String> = buildMap {
        put("KUGOU_API_GUID", guid)
        put("KUGOU_API_MID", mid)
        put("KUGOU_API_MAC", mac)
        put("KUGOU_API_DEV", dev)
        if (hasRegisteredDfid()) put("dfid", dfid)
    }

    fun asCookieHeader(): String = toCookieMap().asCookieHeader()
}

/** 设备注册封包：AES-128-CBC 加密固定字段顺序 JSON + RSA PKCS#1 v1.5 加密会话密钥。 */
internal data class KugouRegistrationEnvelope(
    val seed: String,
    val portrait: String,
    val cipherBytes: ByteArray,
    val base64Body: ByteArray,
) {
    fun decryptResponse(rawBytes: ByteArray): ByteArray {
        val hash = KugouProtocol.md5(seed).toByteArray(Charsets.UTF_8)
        return KugouLoginCrypto.decryptAes128Cbc(rawBytes, hash.copyOfRange(0, 16), hash.copyOfRange(16, 32))
    }
}

/** 概念版设备注册客户端（POST https://userservice.kugou.com/risk/v3/r_register_dev）。 */
internal class KugouDeviceRegistrationClient(
    private val sendRaw: (String, ByteArray, Map<String, String>) -> ByteArray = { url, body, headers ->
        PlatformHttp.postRaw(
            url = url,
            body = body,
            contentType = "application/x-www-form-urlencoded",
            cookie = "",
            headers = headers,
            connectTimeoutMs = 6_000,
            readTimeoutMs = 10_000,
        ).bytes
    },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
    private val seedGenerator: () -> String = { KugouLoginCrypto.randomAlphanumericLowercase(6) },
) {
    /** 向风控注册服务申请真实 dfid（已登录时可附带 uid/token）；上游未分配时返回 null，绝不捏造假 dfid。 */
    fun register(device: KugouDeviceIdentity, userId: Long = 0L, token: String = ""): String? {
        if (device.guid.isBlank() || device.mid.isBlank()) return null
        val seed = seedGenerator()
        val envelope = buildKugouRegistrationEnvelope(device.guid, seed, userId, token)
        val clientTime = clockSeconds().toString()
        val params = linkedMapOf(
            "dfid" to "-",
            "mid" to device.mid,
            "uuid" to "-",
            "appid" to KugouProtocol.appId,
            "clientver" to KugouProtocol.clientVersion,
            "clienttime" to clientTime,
            "part" to "1",
            "platid" to "1",
            "p" to envelope.portrait,
        )
        val url = KugouProtocol.signedAndroidUrl(REGISTER_DEV_API, params, envelope.base64Body)
        val headers = kugouAndroidHeaders(params, router = null)
        val rawResponse = sendRaw(url, envelope.base64Body, headers)
        val plainBytes = runCatching { envelope.decryptResponse(rawResponse) }
            .getOrElse { rawResponse }
        val plainText = plainBytes.toString(Charsets.UTF_8)
        val assigned = parseKugouRegisteredDfid(plainText)
        runCatching {
            val root = runCatching { JSONObject(plainText) }.getOrNull()
            android.util.Log.i(
                "KugouDeviceReg",
                "status=${root?.optInt("status", -1) ?: -1} code=${root?.optInt("error_code", root.optInt("errcode", -1)) ?: -1} assigned=${assigned != null}",
            )
        }
        return assigned
    }

    /** 注册失败时静默返回原设备身份，由后续时机重试；不中断当前用户操作。 */
    fun ensureRegistered(device: KugouDeviceIdentity, userId: Long = 0L, token: String = ""): KugouDeviceIdentity {
        if (device.hasRegisteredDfid()) return device
        val assigned = try {
            register(device, userId, token)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: Exception) {
            null
        }
        return if (KugouProtocol.isRegisteredDfid(assigned)) device.copy(dfid = assigned!!) else device
    }

    companion object {
        private const val REGISTER_DEV_API = "https://userservice.kugou.com/risk/v3/r_register_dev"
    }
}

/** 构造固定字段顺序的设备画像 JSON 并完成 AES-128-CBC + RSA PKCS#1 v1.5 封包。 */
internal fun buildKugouRegistrationEnvelope(
    guid: String,
    seed: String,
    userId: Long = 0L,
    token: String = "",
): KugouRegistrationEnvelope {
    val profileJson = buildKugouDeviceProfileJson(guid)
    val hash = KugouProtocol.md5(seed).toByteArray(Charsets.UTF_8)
    val cipher = KugouLoginCrypto.encryptAes128Cbc(
        profileJson.toByteArray(Charsets.UTF_8),
        hash.copyOfRange(0, 16),
        hash.copyOfRange(16, 32),
    )
    val portraitPlain = """{"aes":"${escapeJsonString(seed)}","uid":$userId,"token":"${escapeJsonString(token)}"}"""
    val portrait = KugouLoginCrypto.pkcs1RsaEncryptHex(portraitPlain)
    val base64Body = encodeStandardBase64(cipher).toByteArray(Charsets.US_ASCII)
    return KugouRegistrationEnvelope(seed, portrait, cipher, base64Body)
}

/** 解析设备注册响应中的真实 dfid；data 为 []、{} 或 dfid 为 "-" 时均返回 null。 */
internal fun parseKugouRegisteredDfid(jsonText: String): String? {
    val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
    val code = root.optInt("error_code", root.optInt("errcode", 0))
    if (root.optInt("status", 0) != 1 || code != 0) return null
    val data = root.optJSONObject("data") ?: return null
    val dfid = data.opt("dfid")?.toString()?.trim().orEmpty()
    return dfid.takeIf(KugouProtocol::isRegisteredDfid)
}

/** 保持与概念版/KuGouMusicApi 黄金向量完全一致的字段顺序，避免 JSONObject 无序序列化破坏协议。 */
internal fun buildKugouDeviceProfileJson(guid: String): String {
    val escapedGuid = escapeJsonString(guid)
    return "{" +
        "\"availableRamSize\":4983533568," +
        "\"availableRomSize\":48114719," +
        "\"availableSDSize\":48114717," +
        "\"basebandVer\":\"\"," +
        "\"batteryLevel\":100," +
        "\"batteryStatus\":3," +
        "\"brand\":\"Redmi\"," +
        "\"buildSerial\":\"unknown\"," +
        "\"device\":\"marble\"," +
        "\"imei\":\"$escapedGuid\"," +
        "\"imsi\":\"\"," +
        "\"manufacturer\":\"Xiaomi\"," +
        "\"uuid\":\"$escapedGuid\"," +
        "\"accelerometer\":false," +
        "\"accelerometerValue\":\"\"," +
        "\"gravity\":false," +
        "\"gravityValue\":\"\"," +
        "\"gyroscope\":false," +
        "\"gyroscopeValue\":\"\"," +
        "\"light\":false," +
        "\"lightValue\":\"\"," +
        "\"magnetic\":false," +
        "\"magneticValue\":\"\"," +
        "\"orientation\":false," +
        "\"orientationValue\":\"\"," +
        "\"pressure\":false," +
        "\"pressureValue\":\"\"," +
        "\"step_counter\":false," +
        "\"step_counterValue\":\"\"," +
        "\"temperature\":false," +
        "\"temperatureValue\":\"\"" +
        "}"
}

private fun escapeJsonString(value: String): String = buildString(value.length) {
    value.forEach { ch ->
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
}

/** 兼容 API 23 与纯 JVM 单元测试的标准 Base64 编码实现。 */
internal fun encodeStandardBase64(input: ByteArray): String {
    if (input.isEmpty()) return ""
    val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val out = StringBuilder(((input.size + 2) / 3) * 4)
    var i = 0
    while (i < input.size) {
        val b0 = input[i].toInt() and 0xff
        val hasB1 = i + 1 < input.size
        val hasB2 = i + 2 < input.size
        val b1 = if (hasB1) input[i + 1].toInt() and 0xff else 0
        val b2 = if (hasB2) input[i + 2].toInt() and 0xff else 0
        out.append(table[b0 ushr 2])
        out.append(table[((b0 and 0x03) shl 4) or (b1 ushr 4)])
        out.append(if (hasB1) table[((b1 and 0x0f) shl 2) or (b2 ushr 6)] else '=')
        out.append(if (hasB2) table[b2 and 0x3f] else '=')
        i += 3
    }
    return out.toString()
}
