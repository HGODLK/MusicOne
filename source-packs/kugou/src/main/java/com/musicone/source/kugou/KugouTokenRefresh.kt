package com.musicone.source.kugou

import org.json.JSONObject

/** 令牌续期结果：保留续期成功后的完整 Cookie，或明确反馈登录态已彻底失效。 */
internal data class KugouTokenRefreshResult(
    val refreshedCookie: String? = null,
    val sessionExpired: Boolean = false,
    val errorCode: Int = 0,
    val message: String = "",
)

/** 概念版令牌续期客户端（POST https://login.user.kugou.com/v5/login_by_token）。 */
internal class KugouTokenRefreshClient(
    private val sendJson: (String, String, String, Map<String, String>) -> JSONObject = { url, body, cookie, headers ->
        JSONObject(
            PlatformHttp.postJson(
                url = url,
                body = body,
                cookie = cookie,
                headers = headers,
                connectTimeoutMs = 6_000,
                readTimeoutMs = 10_000,
            ).text,
        )
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    /** 使用现有 token（以及可选 t1）向概念版登录服务换取新凭证；扫码登录缺少 t1 时同样支持刷新。 */
    fun refresh(cookie: String): KugouTokenRefreshResult {
        val session = cookie.requiredKugouSession()
        val values = cookie.cookieValues()
        val nowMs = clockMs()
        val nowSeconds = nowMs / 1_000L
        val guid = values["KUGOU_API_GUID"].orEmpty()
        val mac = values["KUGOU_API_MAC"].orEmpty()
        val dev = values["KUGOU_API_DEV"].orEmpty()
        val existingT1 = values["t1"].orEmpty()

        val p3Plain = JSONObject().put("clienttime", nowSeconds).put("token", session.token).toString()
        val p3 = KugouLoginCrypto.encryptFixed(p3Plain, LITE_TOKEN_KEY, LITE_TOKEN_IV)
        val encryptedParams = KugouLoginCrypto.encryptCredential("{}")
        val pk = KugouLoginCrypto.rawRsaEncrypt(
            JSONObject().put("clienttime_ms", nowMs).put("key", encryptedParams.key).toString(),
        )
        val t1Plain = if (existingT1.isNotBlank()) "$existingT1|$nowMs" else "|$nowMs"
        val t1 = KugouLoginCrypto.encryptFixed(t1Plain, LITE_T1_KEY, LITE_T1_IV)
        val t2Plain = "$guid|$LOGIN_DEVICE_SALT|$mac|$dev|$nowMs"
        val t2 = KugouLoginCrypto.encryptFixed(t2Plain, LITE_T2_KEY, LITE_T2_IV)

        val body = JSONObject()
            .put("dfid", session.dfid)
            .put("p3", p3)
            .put("plat", 1)
            .put("t1", t1)
            .put("t2", t2)
            .put("t3", STATIC_T3)
            .put("pk", pk)
            .put("params", encryptedParams.ciphertext)
            .put("userid", session.userId)
            .put("clienttime_ms", nowMs)
            .put("dev", dev)
            .toString()

        val params = linkedMapOf(
            "dfid" to session.dfid,
            "mid" to session.mid,
            "uuid" to "-",
            "appid" to KugouProtocol.appId,
            "clientver" to KugouProtocol.clientVersion,
            "clienttime" to nowSeconds.toString(),
            "token" to session.token,
            "userid" to session.userId,
        )
        val url = KugouProtocol.signedAndroidUrl(LOGIN_BY_TOKEN_API, params, body)
        val response = sendJson(url, body, cookie, kugouAndroidHeaders(params, router = null))
        val errorCode = response.optInt("error_code", response.optInt("errcode", 0))
        val status = response.optInt("status", 0)
        if (status != 1 || errorCode != 0) {
            val expired = errorCode in setOf(20_017, 20_018, 301, 401)
            val message = response.optString("error").ifBlank { response.optString("msg") }
            return KugouTokenRefreshResult(
                refreshedCookie = null,
                sessionExpired = expired,
                errorCode = errorCode,
                message = message,
            )
        }
        val data = response.optJSONObject("data") ?: return KugouTokenRefreshResult(
            refreshedCookie = null,
            sessionExpired = false,
            errorCode = 0,
            message = "酷狗令牌续期响应缺少数据",
        )
        val mergedData = JSONObject(data.toString())
        data.optString("secu_params").takeIf(String::isNotBlank)?.let { secureValue ->
            val decrypted = runCatching { KugouLoginCrypto.decryptCredential(secureValue, encryptedParams.key) }
                .getOrNull()
            if (!decrypted.isNullOrBlank()) {
                runCatching { JSONObject(decrypted) }
                    .onSuccess { obj -> obj.keys().forEach { key -> mergedData.put(key, obj.opt(key)) } }
                    .onFailure { mergedData.put("token", decrypted.trim().trim('"')) }
            }
        }
        val newToken = mergedData.optString("token").takeIf(String::isNotBlank) ?: return KugouTokenRefreshResult(
            refreshedCookie = null,
            sessionExpired = false,
            errorCode = 0,
            message = "酷狗令牌续期未返回有效凭证",
        )
        val newUserId = mergedData.opt("userid")?.toString()?.takeIf { it.isNotBlank() && it != "0" } ?: session.userId
        val nextCookie = values.toMutableMap().apply {
            put("token", newToken)
            put("userid", newUserId)
            listOf("t1", "vip_type", "vip_token").forEach { key ->
                val value = mergedData.opt(key)?.toString().orEmpty()
                if (value.isNotBlank() && value != "null") put(key, value)
            }
        }.asCookieHeader()
        return KugouTokenRefreshResult(refreshedCookie = nextCookie, sessionExpired = false)
    }

    companion object {
        private const val LOGIN_BY_TOKEN_API = "https://login.user.kugou.com/v5/login_by_token"
        private const val LITE_TOKEN_KEY = "c24f74ca2820225badc01946dba4fdf7"
        private const val LITE_TOKEN_IV = "adc01946dba4fdf7"
        private const val LITE_T1_KEY = "5e4ef500e9597fe004bd09a46d8add98"
        private const val LITE_T1_IV = "04bd09a46d8add98"
        private const val LITE_T2_KEY = "fd14b35e3f81af3817a20ae7adae7020"
        private const val LITE_T2_IV = "17a20ae7adae7020"
        private const val LOGIN_DEVICE_SALT = "0f607264fc6318a92b9e13c65db7cd3c"
        private const val STATIC_T3 = "MCwwLDAsMCwwLDAsMCwwLDA="
    }
}
