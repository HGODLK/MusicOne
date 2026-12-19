package com.musicone.source.kugou

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** 账号在线核验与会员快照：同时返回资料刷新、会员判定与明确的登录失效信号。 */
internal data class KugouAccountCheck(
    val nickname: String? = null,
    val avatarUrl: String? = null,
    val hasVipAccess: Boolean? = null,
    val vipType: Int? = null,
    val musicType: Int? = null,
    val sessionExpired: Boolean = false,
    val errorCode: Int = 0,
)

/** 通过酷狗概念版接口查询真实会员状态，同时识别概念版独立 VIP、超级/豪华 VIP、传统音乐包与限时免费 VIP。 */
internal class KugouMembershipClient(
    private val load: (String) -> JSONObject = ::loadKugouMembership,
    private val now: () -> Long = System::currentTimeMillis,
    private val loadUnionVip: ((String) -> JSONObject)? = null,
    private val loadAdVipTime: ((String) -> JSONObject)? = null,
) {
    private data class Snapshot(val cookie: String, val checkedAt: Long, val access: Boolean?)
    @Volatile private var snapshot: Snapshot? = null
    private val publication = Any()
    private val generation = AtomicLong()
    val revision = AtomicLong()

    fun cached(cookie: String): Boolean? = snapshot?.takeIf {
        it.cookie == cookie && now() - it.checkedAt in 0 until KUGOU_MEMBERSHIP_REFRESH_MS
    }?.access

    fun hasVipAccess(cookie: String): Boolean = detectMembership(cookie) == true

    @Synchronized fun detectMembership(cookie: String): Boolean? {
        val previous = snapshot?.takeIf { it.cookie == cookie }
        val age = previous?.let { now() - it.checkedAt }
        val refreshAfter = if (previous?.access == null) KUGOU_MEMBERSHIP_RETRY_MS else KUGOU_MEMBERSHIP_REFRESH_MS
        if (age != null && age in 0 until refreshAfter) return previous.access
        val captured = generation.get()
        val access = queryMembership(cookie)
        return publish(cookie, captured, previous, access)
    }

    /** 账号刷新或登录核验：实时查询资料、概念版联合 VIP 及凭证是否明确失效。 */
    @Synchronized fun verifyAccount(cookie: String): KugouAccountCheck {
        val captured = generation.get()
        val previous = snapshot?.takeIf { it.cookie == cookie }
        var nickname: String? = null
        var avatarUrl: String? = null
        var vipType: Int? = null
        var musicType: Int? = null
        var access: Boolean? = null
        var expired = false
        var errorCode = 0

        val myInfo = safeCall { load(cookie) }
        if (myInfo != null) {
            val code = kugouResponseErrorCode(myInfo)
            if (isKugouSessionExpiredError(myInfo)) {
                expired = true
                errorCode = code
            } else if (myInfo.optInt("status", 0) == 1 && code == 0) {
                val data = myInfo.optJSONObject("data")
                nickname = data?.kugouMembershipNickname()
                avatarUrl = data?.kugouMembershipAvatar()
                vipType = data?.kugouOptInt("vip_type")
                musicType = data?.kugouOptInt("m_type")
                access = parseKugouMembership(myInfo)
            } else if (code != 0) {
                errorCode = code
            }
        }

        if (!expired && loadUnionVip != null) {
            val union = safeCall { loadUnionVip.invoke(cookie) }
            if (union != null) {
                val code = kugouResponseErrorCode(union)
                val unionAccess = if (isKugouSessionExpiredError(union)) null else parseKugouUnionVip(union)
                logUnionVipResult("verify", union, unionAccess)
                if (isKugouSessionExpiredError(union)) {
                    expired = true
                    errorCode = code
                } else if (code != 0) {
                    if (errorCode == 0) errorCode = code
                    if (access == false) access = null
                } else {
                    val data = union.optJSONObject("data")
                    if (vipType == null) vipType = data?.kugouOptInt("vip_type")
                    if (musicType == null) musicType = data?.kugouOptInt("m_type")
                    access = mergeMembershipResult(unionAccess, access)
                }
            } else {
                // 概念版联合 VIP 接口异常时，不拿 get_my_info 的 m_type=0 误判成确定非会员。
                logUnionVipFailure("verify")
                if (access == false) access = null
            }
        }

        if (!expired && access != true && loadAdVipTime != null) {
            val adVip = safeCall { loadAdVipTime.invoke(cookie) }
            if (adVip != null) {
                val code = kugouResponseErrorCode(adVip)
                if (isKugouSessionExpiredError(adVip)) {
                    expired = true
                    errorCode = code
                } else if (code != 0) {
                    if (errorCode == 0) errorCode = code
                } else {
                    val adAccess = parseKugouAdVipTime(adVip, now())
                    if (adAccess == true) access = true
                    else if (access == null && loadUnionVip == null) access = adAccess
                }
            }
        }

        if (!expired) {
            publish(cookie, captured, previous, access)
        }
        return KugouAccountCheck(
            nickname = nickname,
            avatarUrl = avatarUrl,
            hasVipAccess = access,
            vipType = vipType,
            musicType = musicType,
            sessionExpired = expired,
            errorCode = errorCode,
        )
    }

    private fun queryMembership(cookie: String): Boolean? {
        var access: Boolean? = null
        var unionConfirmedNonMember = false
        // 优先查询概念版联合 VIP（涵盖 busi_vip 的 svip/tvip/wvip/dvip/qvip/evip、超级/豪华 VIP 与音乐包）。
        if (loadUnionVip != null) {
            val union = safeCall { loadUnionVip.invoke(cookie) }
            if (union != null) {
                val unionAccess = parseKugouUnionVip(union)
                logUnionVipResult("query", union, unionAccess)
                if (unionAccess == true) return true
                if (unionAccess == false) {
                    unionConfirmedNonMember = true
                    access = false
                }
            } else {
                logUnionVipFailure("query")
            }
        }
        val myInfo = safeCall { load(cookie) }
        if (myInfo != null) {
            val myAccess = parseKugouMembership(myInfo)
            if (myAccess == true) return true
            // 概念版模式下，只有联合 VIP 接口也明确确认非会员时才允许返回 false，否则保留 null 以便 30 秒重试。
            if (myAccess == false && (loadUnionVip == null || unionConfirmedNonMember)) {
                access = false
            }
        }
        if (loadAdVipTime != null) {
            val adVip = safeCall { loadAdVipTime.invoke(cookie) }
            if (adVip != null) {
                val adAccess = parseKugouAdVipTime(adVip, now())
                if (adAccess == true) return true
                if (access == null && (loadUnionVip == null || unionConfirmedNonMember)) access = adAccess
            }
        }
        return access
    }

    private fun publish(cookie: String, captured: Long, previous: Snapshot?, access: Boolean?): Boolean? =
        synchronized(publication) {
            if (generation.get() == captured) {
                if (previous?.access != access || snapshot?.cookie != cookie) revision.incrementAndGet()
                snapshot = Snapshot(cookie, now(), access)
                access
            } else null
        }

    private inline fun safeCall(block: () -> JSONObject): JSONObject? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (interrupted: InterruptedException) {
        throw interrupted
    } catch (_: Exception) {
        null
    }

    fun clear() {
        synchronized(publication) {
            generation.incrementAndGet()
            snapshot = null
            revision.incrementAndGet()
        }
    }

    companion object {
        /** 生产默认工厂：组合概念版联合 VIP、账号基础资料与限时免费 VIP 检测。 */
        fun forConceptEdition(): KugouMembershipClient = KugouMembershipClient(
            load = ::loadKugouMembership,
            now = System::currentTimeMillis,
            loadUnionVip = ::loadKugouUnionVip,
            loadAdVipTime = ::loadKugouAdVipTime,
        )
    }
}

private fun mergeMembershipResult(primary: Boolean?, secondary: Boolean?): Boolean? = when {
    primary == true || secondary == true -> true
    primary != null -> primary
    else -> secondary
}

/** 识别酷狗概念版服务端返回的明确登录态失效错误码（仅 20017 / 20018 / 301 / 401 / 35005）。 */
internal fun isKugouSessionExpiredError(response: JSONObject): Boolean {
    val code = kugouResponseErrorCode(response)
    if (code in KUGOU_AUTH_EXPIRED_CODES) return true
    val message = response.optString("msg").ifBlank { response.optString("error") }
    return message.contains("登录已过期")
}

internal fun kugouResponseErrorCode(response: JSONObject): Int {
    val top = response.optInt("error_code", response.optInt("errcode", 0))
    if (top != 0) return top
    val data = response.optJSONObject("data") ?: return 0
    return data.optInt("error_code", data.optInt("errcode", 0))
}

/** 判断 v3/get_my_info 响应中的听歌会员（看概念版 busi_vip、音乐包或畅听权益位，不看通用展示位）。 */
internal fun parseKugouMembership(response: JSONObject): Boolean? {
    if (response.optInt("status", 0) != 1 || kugouResponseErrorCode(response) != 0) return null
    val data = response.optJSONObject("data") ?: return null
    if (data.hasConceptEditionVip() == true) return true
    val user = data.kugouOptInt("user_type")
    // 256 对应畅听权益位，和音乐包一样算有听歌会员
    if (user != null && user >= 0 && user and 256 != 0) return true
    return when (data.kugouOptInt("m_type")) {
        0 -> false
        in 1..4 -> true
        else -> null
    }
}

/** 解析概念版 v1/get_union_vip（busi_type=concept）响应，覆盖概念 VIP、畅听 VIP、周卡、超级 VIP 与豪华 VIP。 */
internal fun parseKugouUnionVip(response: JSONObject): Boolean? {
    if (response.optInt("status", 0) != 1 || kugouResponseErrorCode(response) != 0) return null
    val data = response.optJSONObject("data") ?: return null
    val conceptVip = data.hasConceptEditionVip()
    if (conceptVip == true) return true
    val userType = data.kugouOptInt("user_type")
    if (userType != null && userType >= 0 && ((userType and 16 != 0) || (userType and 256 != 0))) return true
    val vipType = data.kugouOptInt("vip_type")
    if (vipType == 6) return true
    val musicType = data.kugouOptInt("m_type")
    if (musicType != null && musicType in 1..4) return true
    return when {
        conceptVip == false -> false
        musicType == 0 || vipType == 0 -> false
        else -> null
    }
}

/** 解析概念版 youth/v1/ad/get_ad_vip_time 响应中的限时免费 VIP 截止时间戳（秒）。 */
internal fun parseKugouAdVipTime(response: JSONObject, nowMs: Long = System.currentTimeMillis()): Boolean? {
    if (response.optInt("status", 0) != 1 || kugouResponseErrorCode(response) != 0) return null
    val data = response.optJSONObject("data") ?: return null
    if (!data.has("vip_end_time") || data.isNull("vip_end_time")) return null
    val endSeconds = data.opt("vip_end_time")?.toString()?.toLongOrNull() ?: return null
    return endSeconds > 0L && endSeconds * 1_000L > nowMs
}

/** 对照概念版 5.2.9 BusiVip：svip（概念 VIP）、tvip（畅听 VIP）、wvip（周卡 VIP）均享听歌会员。 */
private fun JSONObject.hasConceptEditionVip(): Boolean? {
    val array: JSONArray = optJSONArray("busi_vip") ?: return null
    var sawEntry = false
    for (index in 0 until array.length()) {
        val item = array.optJSONObject(index) ?: continue
        sawEntry = true
        val isVip = item.kugouOptInt("is_vip") == 1
        val productType = item.optString("product_type").trim().lowercase()
        if (isVip && productType in CONCEPT_VIP_PRODUCT_TYPES) return true
    }
    return if (sawEntry) false else null
}

private fun JSONObject.kugouOptInt(key: String): Int? =
    if (!has(key) || isNull(key)) null else opt(key)?.toString()?.toIntOrNull()

private fun JSONObject.kugouMembershipNickname(): String? =
    listOf("nickname", "t_nickname", "username", "nick_name")
        .firstNotNullOfOrNull { name -> optString(name).takeIf(String::isNotBlank) }

private fun JSONObject.kugouMembershipAvatar(): String? =
    listOf("pic", "t_pic", "userpic", "avatar", "headimgurl", "img")
        .firstNotNullOfOrNull { name -> optString(name).takeIf(String::isNotBlank) }
        ?.let { if (it.startsWith("//")) "https:$it" else it.replaceFirst("http://", "https://") }

internal fun kugouMembershipBody(session: KugouSession, seconds: Long): JSONObject = JSONObject()
    .put("visit_time", seconds).put("usertype", 1)
    .put("p", KugouLoginCrypto.rawRsaEncrypt(JSONObject().put("token", session.token).put("clienttime", seconds).toString()))
    .put("userid", session.userId.toLong())

internal fun loadKugouMembership(cookie: String): JSONObject {
    val session = cookie.requiredKugouSession()
    val seconds = System.currentTimeMillis() / 1_000
    val params = linkedMapOf(
        "dfid" to session.dfid, "mid" to session.mid, "uuid" to "-",
        "appid" to KugouProtocol.appId, "clientver" to KugouProtocol.clientVersion,
        "clienttime" to seconds.toString(), "token" to session.token, "userid" to session.userId, "plat" to "1",
    )
    val body = kugouMembershipBody(session, seconds).toString()
    return JSONObject(PlatformHttp.postJson(
        KugouProtocol.signedAndroidUrl("https://gateway.kugou.com/v3/get_my_info", params, body),
        body, cookie, kugouAndroidHeaders(params, "usercenter.kugou.com"),
        connectTimeoutMs = 5_000, readTimeoutMs = 8_000,
    ).text)
}

private fun loadKugouUnionVip(cookie: String): JSONObject {
    val session = cookie.requiredKugouSession()
    val seconds = System.currentTimeMillis() / 1_000
    val params = linkedMapOf(
        "dfid" to session.dfid, "mid" to session.mid, "uuid" to "-",
        "appid" to KugouProtocol.appId, "clientver" to KugouProtocol.clientVersion,
        "clienttime" to seconds.toString(), "token" to session.token, "userid" to session.userId,
        "busi_type" to "concept", "opt_product_types" to "dvip,qvip,wvip,evip", "product_type" to "svip",
    )
    return JSONObject(PlatformHttp.get(
        KugouProtocol.signedAndroidUrl("https://kugouvip.kugou.com/v1/get_union_vip", params, ""),
        cookie, kugouAndroidHeaders(params, null),
        connectTimeoutMs = 5_000, readTimeoutMs = 8_000,
    ).text)
}

private fun loadKugouAdVipTime(cookie: String): JSONObject {
    val session = cookie.requiredKugouSession()
    val seconds = System.currentTimeMillis() / 1_000
    val params = linkedMapOf(
        "dfid" to session.dfid, "mid" to session.mid, "uuid" to "-",
        "appid" to KugouProtocol.appId, "clientver" to KugouProtocol.clientVersion,
        "clienttime" to seconds.toString(), "token" to session.token, "userid" to session.userId,
    )
    return JSONObject(PlatformHttp.get(
        KugouProtocol.signedAndroidUrl("https://gateway.kugou.com/youth/v1/ad/get_ad_vip_time", params, ""),
        cookie, kugouAndroidHeaders(params, null),
        connectTimeoutMs = 5_000, readTimeoutMs = 8_000,
    ).text)
}

private fun logUnionVipResult(stage: String, response: JSONObject, result: Boolean?) {
    runCatching {
        val data = response.optJSONObject("data")
        val busiSummary = data?.optJSONArray("busi_vip")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { "${it.optString("product_type")}:${it.optInt("is_vip", -1)}" }
            }.joinToString(",")
        }.orEmpty()
        android.util.Log.i(
            "KugouMembership",
            "stage=$stage status=${response.optInt("status", -1)} code=${kugouResponseErrorCode(response)} " +
                "vipType=${data?.kugouOptInt("vip_type")} userType=${data?.kugouOptInt("user_type")} " +
                "mType=${data?.kugouOptInt("m_type")} busi=[$busiSummary] result=$result",
        )
    }
}

private fun logUnionVipFailure(stage: String) {
    runCatching {
        android.util.Log.w("KugouMembership", "stage=$stage union_vip=failed")
    }
}

// 覆盖概念版 BusiVip 全部有效听歌权益类型（svip 概念VIP、tvip 畅听VIP、wvip 周卡、dvip 每日概念VIP、qvip 音质VIP、evip）。
private val CONCEPT_VIP_PRODUCT_TYPES = setOf("svip", "tvip", "wvip", "dvip", "qvip", "evip")
private const val KUGOU_MEMBERSHIP_REFRESH_MS = 5 * 60_000L
private const val KUGOU_MEMBERSHIP_RETRY_MS = 30_000L
