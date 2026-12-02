package com.musicone.source.kugou

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** 酷狗概念版每日领 VIP 执行结果。 */
internal data class KugouDailyVipResult(
    val succeeded: Boolean,
    val alreadyClaimed: Boolean = false,
    val upgraded: Boolean = false,
    val message: String = "",
    val errorCode: Int = 0,
    val sessionExpired: Boolean = false,
)

/**
 * 酷狗概念版每日领 VIP（签到）客户端：
 * 1. GET /youth/v1/activity/get_month_vip_record 查询本月领取记录，避免重复请求；
 * 2. POST /youth/v1/recharge/receive_vip_listen_song 领取当日畅听 VIP；
 * 3. POST /youth/v1/listen_song/upgrade_vip_reward 尝试升级当日概念 VIP。
 */
internal class KugouDailyVipClient(
    private val sendGet: (String, String, Map<String, String>) -> JSONObject = { url, cookie, headers ->
        JSONObject(
            PlatformHttp.get(
                url = url,
                cookie = cookie,
                headers = headers,
                connectTimeoutMs = 6_000,
                readTimeoutMs = 10_000,
            ).text,
        )
    },
    private val sendPostForm: (String, String, Map<String, String>) -> JSONObject = { url, cookie, headers ->
        JSONObject(
            PlatformHttp.postRaw(
                url = url,
                body = ByteArray(0),
                contentType = "application/x-www-form-urlencoded",
                cookie = cookie,
                headers = headers,
                connectTimeoutMs = 6_000,
                readTimeoutMs = 10_000,
            ).text,
        )
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    /** 格式化本地自然日（yyyy-MM-dd），与概念版 receive_day 参数一致。 */
    fun todayDateString(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(clockMs()))

    /** 查询当月已领取记录，返回已领取的日期集合（yyyy-MM-dd）。 */
    fun fetchMonthClaimedDays(cookie: String): Set<String> {
        val session = cookie.requiredKugouSession()
        val params = baseParams(session) + ("latest_limit" to "100")
        val url = KugouProtocol.signedAndroidUrl(MONTH_RECORD_API, params, "")
        val response = sendGet(url, cookie, kugouAndroidHeaders(params, router = null))
        val code = kugouResponseErrorCode(response)
        if (response.optInt("status", 0) != 1 || code != 0) {
            throw PlatformApiException(
                response.optString("error_msg").ifBlank { response.optString("msg") }.ifBlank { "查询酷狗 VIP 领取记录失败" },
                code.takeIf { it != 0 },
            )
        }
        return parseKugouClaimedVipDays(response)
    }

    /** 执行一次当日领取并尝试升级：若今天已在服务端领过，则直接尝试升级并返回已领取。 */
    fun claimAndUpgradeToday(cookie: String, receiveDay: String = todayDateString()): KugouDailyVipResult {
        val session = cookie.requiredKugouSession()
        val claimedDays = try {
            fetchMonthClaimedDays(cookie)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (apiError: PlatformApiException) {
            if (apiError.apiCode in KUGOU_AUTH_EXPIRED_CODES) {
                return KugouDailyVipResult(
                    succeeded = false,
                    message = "酷狗登录状态已失效，请重新登录",
                    errorCode = apiError.apiCode ?: 301,
                    sessionExpired = true,
                )
            }
            emptySet()
        } catch (_: Exception) {
            emptySet()
        }

        val alreadyClaimed = receiveDay in claimedDays
        if (!alreadyClaimed) {
            val claimParams = baseParams(session) + mapOf(
                "source_id" to DAILY_VIP_SOURCE_ID,
                "receive_day" to receiveDay,
            )
            val claimUrl = KugouProtocol.signedAndroidUrl(RECEIVE_DAY_VIP_API, claimParams, "")
            val claimResp = sendPostForm(claimUrl, cookie, kugouAndroidHeaders(claimParams, router = null))
            val status = claimResp.optInt("status", 0)
            val code = kugouResponseErrorCode(claimResp)
            logStep("claim", status, code, receiveDay)
            if (isKugouSessionExpiredError(claimResp)) {
                return KugouDailyVipResult(
                    succeeded = false,
                    message = "酷狗登录状态已失效（$code），请重新登录",
                    errorCode = code,
                    sessionExpired = true,
                )
            }
            val msg = claimResp.optString("error_msg").ifBlank { claimResp.optString("msg") }
            val duplicateClaim = code == CODE_ALREADY_CLAIMED || msg.contains("已领取") || msg.contains("重复")
            if (status != 1 && !duplicateClaim) {
                return KugouDailyVipResult(
                    succeeded = false,
                    message = msg.ifBlank { "领取今日 VIP 失败（$code）" },
                    errorCode = code,
                )
            }
            val upgraded = tryUpgrade(session, cookie, receiveDay)
            return KugouDailyVipResult(
                succeeded = true,
                alreadyClaimed = duplicateClaim,
                upgraded = upgraded,
                message = when {
                    duplicateClaim && upgraded -> "今日已领取，已尝试升级概念 VIP"
                    duplicateClaim -> "今日 VIP 已领取"
                    upgraded -> "今日概念 VIP 领取并升级成功"
                    else -> "今日畅听 VIP 领取成功"
                },
            )
        }

        val upgraded = tryUpgrade(session, cookie, receiveDay)
        logStep("already_claimed", 1, 0, receiveDay)
        return KugouDailyVipResult(
            succeeded = true,
            alreadyClaimed = true,
            upgraded = upgraded,
            message = if (upgraded) "今日已领取，已升级概念 VIP" else "今日 VIP 已领取",
        )
    }

    private fun tryUpgrade(session: KugouSession, cookie: String, receiveDay: String): Boolean {
        val uid = session.userId.toLongOrNull() ?: return false
        return try {
            val params = baseParams(session) + mapOf(
                "kugouid" to uid.toString(),
                "ad_type" to "1",
            )
            val url = KugouProtocol.signedAndroidUrl(UPGRADE_DAY_VIP_API, params, "")
            val response = sendPostForm(url, cookie, kugouAndroidHeaders(params, router = null))
            val status = response.optInt("status", 0)
            val code = kugouResponseErrorCode(response)
            logStep("upgrade", status, code, receiveDay)
            status == 1 && code == 0
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun baseParams(session: KugouSession): LinkedHashMap<String, String> = linkedMapOf(
        "dfid" to session.dfid,
        "mid" to session.mid,
        "uuid" to "-",
        "appid" to KugouProtocol.appId,
        "clientver" to KugouProtocol.clientVersion,
        "clienttime" to (clockMs() / 1_000L).toString(),
        "token" to session.token,
        "userid" to session.userId,
    )

    private fun logStep(step: String, status: Int, code: Int, day: String) {
        runCatching {
            android.util.Log.i("KugouDailyVip", "step=$step day=$day status=$status code=$code")
        }
    }

    companion object {
        private const val MONTH_RECORD_API = "https://gateway.kugou.com/youth/v1/activity/get_month_vip_record"
        private const val RECEIVE_DAY_VIP_API = "https://gateway.kugou.com/youth/v1/recharge/receive_vip_listen_song"
        private const val UPGRADE_DAY_VIP_API = "https://gateway.kugou.com/youth/v1/listen_song/upgrade_vip_reward"
        private const val DAILY_VIP_SOURCE_ID = "90139"
        private const val CODE_ALREADY_CLAIMED = 131001
    }
}

/** 从当月领取记录响应中提取已领取的日期集合（格式 yyyy-MM-dd）。 */
internal fun parseKugouClaimedVipDays(response: JSONObject): Set<String> {
    val result = linkedSetOf<String>()
    val data = response.opt("data")
    val list: JSONArray? = when (data) {
        is JSONArray -> data
        is JSONObject -> data.optJSONArray("list")
            ?: data.optJSONArray("records")
            ?: data.optJSONArray("vip_list")
        else -> null
    }
    if (list == null) return result
    val datePattern = Regex("""\d{4}-\d{2}-\d{2}""")
    for (index in 0 until list.length()) {
        val raw = list.opt(index) ?: continue
        val text = when (raw) {
            is String -> raw
            is JSONObject -> listOf("day", "receive_day", "date", "create_time", "vip_begin_time", "begin_time")
                .firstNotNullOfOrNull { key -> raw.optString(key).takeIf(String::isNotBlank) }.orEmpty()
            else -> raw.toString()
        }
        datePattern.find(text)?.value?.let(result::add)
    }
    return result
}
