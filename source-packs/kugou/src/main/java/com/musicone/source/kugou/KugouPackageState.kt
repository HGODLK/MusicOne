package com.musicone.source.kugou

import android.content.Context
import com.musicone.source.sdk.*
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

internal data class KugouAccountRequest(val cookie: String, val generation: Long)

internal class KugouPackageState(
    val environment: SourceEnvironment,
    private val clearAccountContentMemory: () -> Unit = {},
) : AutoCloseable {
    val membership = KugouMembershipClient.forConceptEdition()
    val deviceRegistration = KugouDeviceRegistrationClient()
    val tokenRefresh = KugouTokenRefreshClient()
    val dailyVip = KugouDailyVipClient()
    val api = KugouApiClient(membership)
    val sessions = KugouSessionClient(membership)
    val sms = KugouSmsLoginClient()
    val preferences = environment.context.getSharedPreferences("platform_settings", Context.MODE_PRIVATE)
    private val lifetime = SupervisorJob()
    val scope = CoroutineScope(lifetime + Dispatchers.Main.immediate)
    val revision = AtomicLong(0)
    val loginGeneration = AtomicLong(0)
    private val refreshLock = Any()
    private val deviceRegisterLock = Any()
    @Volatile private var lastDeviceRegisterAttemptMs = 0L
    @Volatile private var closed = false
    private val lease = environment.host.registerTask { close() }

    fun cookie(): String = preferences.getString(KEY_CREDENTIAL, "").orEmpty()

    fun isExpired(): Boolean = preferences.getBoolean(KEY_EXPIRED, false)

    fun expiredReason(): String? = preferences.getString(KEY_EXPIRED_REASON, null)?.takeIf(String::isNotBlank)

    /** 每日自动领取概念版 VIP 开关，默认关闭，由酷狗设置页显式开启。 */
    fun isAutoDailyVipEnabled(): Boolean = preferences.getBoolean(KEY_AUTO_DAILY_VIP, false)

    fun setAutoDailyVipEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_AUTO_DAILY_VIP, enabled).apply()
    }

    fun lastDailyVipClaimDay(userId: String? = account()?.userId): String? {
        val uid = userId?.takeIf(String::isNotBlank) ?: return null
        return preferences.getString("$KEY_DAILY_VIP_DAY_PREFIX$uid", null)?.takeIf(String::isNotBlank)
    }

    private fun recordDailyVipClaimDay(userId: String, day: String) {
        if (userId.isBlank() || day.isBlank()) return
        preferences.edit().putString("$KEY_DAILY_VIP_DAY_PREFIX$userId", day).apply()
    }

    /** 执行一次当日概念版 VIP 领取，成功后立刻刷新概念版联合 VIP 缓存并落盘。 */
    suspend fun claimDailyVipNow(): KugouDailyVipResult = request { session ->
        val today = dailyVip.todayDateString()
        val result = dailyVip.claimAndUpgradeToday(session.cookie, today)
        if (result.sessionExpired) {
            throw PlatformApiException(result.message.ifBlank { "酷狗音乐登录状态已失效，请重新登录" }, result.errorCode.takeIf { it != 0 } ?: 301)
        }
        if (result.succeeded) {
            val userId = session.cookie.cookieValues()["userid"].orEmpty()
            recordDailyVipClaimDay(userId, today)
            // 领取成功后立即清除旧会员快照并重新核验，让畅听/概念 VIP 立刻生效于高音质取源。
            membership.clear()
            api.clearAccountCaches()
            val refreshed = runCatchingCancellable { membership.verifyAccount(session.cookie) }.getOrNull()
            if (refreshed != null && !refreshed.sessionExpired && !closed) {
                val current = account()
                if (current != null) {
                    val mergedCookie = kugouMergeProfileIntoCookie(session.cookie, refreshed)
                    val updated = current.copy(
                        nickname = refreshed.nickname ?: current.nickname,
                        avatarUrl = refreshed.avatarUrl ?: current.avatarUrl,
                        hasVipAccess = refreshed.hasVipAccess ?: current.hasVipAccess,
                    )
                    runCatching { save(session, mergedCookie, updated) }
                }
            }
        }
        result
    }

    fun account(): MusicAccount? {
        val user = preferences.getString(KEY_USER_ID, "").orEmpty()
        if (kugouAuthenticatedAccountId(cookie(), user) == null) return null
        val cachedVip = membership.cached(cookie())
        val persistedVip = preferences.getBoolean(KEY_VIP_ACCESS, false)
        return MusicAccount(
            MusicSource.KUGOU,
            user,
            preferences.getString(KEY_NICKNAME, "").orEmpty(),
            preferences.getString(KEY_AVATAR_URL, null),
            cachedVip ?: persistedVip,
        )
    }

    /** 读取或初始化持久化的稳定设备身份；退出账号不丢失设备指纹与已注册 dfid。 */
    @Synchronized fun persistedDeviceIdentity(existingCookie: String = cookie()): KugouDeviceIdentity {
        val values = existingCookie.cookieValues()
        var guid = preferences.getString(KEY_DEVICE_GUID, "").orEmpty()
            .ifBlank { values["KUGOU_API_GUID"].orEmpty() }
        var mid = preferences.getString(KEY_DEVICE_MID, "").orEmpty()
            .ifBlank { values["KUGOU_API_MID"].orEmpty() }
        var mac = preferences.getString(KEY_DEVICE_MAC, "").orEmpty()
            .ifBlank { values["KUGOU_API_MAC"].orEmpty() }
        var dev = preferences.getString(KEY_DEVICE_DEV, "").orEmpty()
            .ifBlank { values["KUGOU_API_DEV"].orEmpty() }
        val dfid = preferences.getString(KEY_DEVICE_DFID, "").orEmpty()
            .takeIf(KugouProtocol::isRegisteredDfid)
            ?: values["dfid"].orEmpty().takeIf(KugouProtocol::isRegisteredDfid).orEmpty()
        if (guid.isBlank() || mid.isBlank() || mac.isBlank() || dev.isBlank()) {
            val generated = KugouProtocol.createDeviceCookie().cookieValues()
            if (guid.isBlank()) guid = generated.getValue("KUGOU_API_GUID")
            if (mid.isBlank()) mid = KugouProtocol.calculateMid(guid)
            if (mac.isBlank()) mac = generated.getValue("KUGOU_API_MAC")
            if (dev.isBlank()) dev = generated.getValue("KUGOU_API_DEV")
        }
        val identity = KugouDeviceIdentity(guid, mid, mac, dev, dfid)
        saveDeviceIdentity(identity)
        return identity
    }

    @Synchronized private fun saveDeviceIdentity(identity: KugouDeviceIdentity) {
        preferences.edit()
            .putString(KEY_DEVICE_GUID, identity.guid)
            .putString(KEY_DEVICE_MID, identity.mid)
            .putString(KEY_DEVICE_MAC, identity.mac)
            .putString(KEY_DEVICE_DEV, identity.dev)
            .apply {
                if (identity.hasRegisteredDfid()) putString(KEY_DEVICE_DFID, identity.dfid)
            }
            .apply()
    }

    /** 在网络线程确保设备已完成 /risk/v3/r_register_dev 注册并把真实 dfid 合并进基础 Cookie。 */
    fun ensureRegisteredDeviceCookie(existingCookie: String = ""): String {
        val mergedSeed = existingCookie.ifBlank { cookie() }
        val seedValues = mergedSeed.cookieValues()
        val uid = seedValues["userid"]?.toLongOrNull() ?: 0L
        val token = seedValues["token"].orEmpty()
        val base = persistedDeviceIdentity(mergedSeed)
        val registered = deviceRegistration.ensureRegistered(base, uid, token)
        if (registered != base) saveDeviceIdentity(registered)
        val merged = existingCookie.cookieValues().toMutableMap().apply {
            putAll(registered.toCookieMap())
        }
        return merged.asCookieHeader()
    }

    /** 首次业务请求前同步为缺少服务端 dfid 的旧会话补注册一次（带 60 秒失败退避），避免前 2.5 秒及失败期裸跑。 */
    private fun ensureSessionRegisteredDfid(captured: KugouAccountRequest): KugouAccountRequest {
        val values = captured.cookie.cookieValues()
        if (KugouProtocol.isRegisteredDfid(values["dfid"])) return captured
        val now = System.currentTimeMillis()
        if (now - lastDeviceRegisterAttemptMs in 0 until DEVICE_REGISTER_COOLDOWN_MS) return captured
        return synchronized(deviceRegisterLock) {
            if (closed || revision.get() != captured.generation || cookie() != captured.cookie) return@synchronized captured
            val latestValues = cookie().cookieValues()
            if (KugouProtocol.isRegisteredDfid(latestValues["dfid"])) return@synchronized capture()
            val retryNow = System.currentTimeMillis()
            if (retryNow - lastDeviceRegisterAttemptMs in 0 until DEVICE_REGISTER_COOLDOWN_MS) return@synchronized captured
            lastDeviceRegisterAttemptMs = retryNow
            val upgraded = runCatchingCancellable {
                ensureRegisteredDeviceCookie(captured.cookie)
            }.getOrDefault(captured.cookie)
            val newDfid = upgraded.cookieValues()["dfid"]
            if (KugouProtocol.isRegisteredDfid(newDfid) && upgraded != captured.cookie && !closed) {
                val current = account()
                if (current != null && runCatching { save(captured, upgraded, current) }.isSuccess) {
                    return@synchronized capture()
                }
            }
            captured
        }
    }

    fun verifiedVipAccess(request: KugouAccountRequest): Boolean = membership.hasVipAccess(request.cookie).also { check(request) }

    fun capture(): KugouAccountRequest {
        check(!closed) { "酷狗音源已停用" }
        return KugouAccountRequest(cookie(), revision.get())
    }

    fun check(value: KugouAccountRequest) {
        check(!closed && revision.get() == value.generation && cookie() == value.cookie) { "酷狗账号已变化，旧请求已取消" }
    }

    suspend fun <T> request(block: suspend (KugouAccountRequest) -> T): T {
        val captured = capture()
        // 酷狗音源要求强制登录，任何取流和接口调用前都先检查登录态与过期标记。
        if (isExpired()) {
            throw SourceOperationException("AUTH_REQUIRED", expiredReason() ?: "酷狗音乐登录状态已失效，请重新登录")
        }
        requireKugouAuthenticatedRequest(captured.cookie, account()?.userId)
        return withContext(Dispatchers.IO) {
            val active = ensureSessionRegisteredDfid(captured)
            executeWithRefresh(active, allowRefresh = true, block = block)
        }
    }

    private suspend fun <T> executeWithRefresh(
        captured: KugouAccountRequest,
        allowRefresh: Boolean,
        block: suspend (KugouAccountRequest) -> T,
    ): T {
        return try {
            check(captured)
            block(captured).also { currentCoroutineContext().ensureActive(); check(captured) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (blocked: KugouPlaybackBlocked) {
            if (blocked.sessionExpired) {
                if (allowRefresh) {
                    val refreshed = tryRefreshSession(captured)
                    if (refreshed != null) {
                        return executeWithRefresh(refreshed, allowRefresh = false, block = block)
                    }
                }
                markExpired(captured, blocked.message ?: "酷狗音乐登录状态已失效，请重新登录")
                throw SourceOperationException("AUTH_REQUIRED", blocked.message ?: "酷狗音乐登录状态已失效，请重新登录")
            }
            // 风控与限流绝不标为登录过期，保留清晰提示给调用方。
            throw SourceOperationException("PLAYBACK_RETRY_REQUIRED", blocked.message.orEmpty(), false)
        } catch (apiError: PlatformApiException) {
            if (apiError.apiCode in KUGOU_AUTH_EXPIRED_CODES) {
                if (allowRefresh) {
                    val refreshed = tryRefreshSession(captured)
                    if (refreshed != null) {
                        return executeWithRefresh(refreshed, allowRefresh = false, block = block)
                    }
                }
                val message = "酷狗音乐登录状态已失效（${apiError.apiCode}），请重新登录"
                markExpired(captured, message)
                throw SourceOperationException("AUTH_REQUIRED", message)
            }
            throw apiError
        } catch (unavailable: TrackUnavailableException) {
            throw SourceOperationException("TRACK_UNAVAILABLE", unavailable.message.orEmpty())
        } catch (failure: KugouPlaybackFailure) {
            throw SourceOperationException("PLAYBACK_RETRY_REQUIRED", failure.message.orEmpty(), true)
        }
    }

    /** 尝试通过概念版 v5/login_by_token 静默续期；仅在当前会话未被切换时落盘并返回最新请求快照。 */
    fun tryRefreshSession(captured: KugouAccountRequest): KugouAccountRequest? = synchronized(refreshLock) {
        if (closed) return@synchronized null
        // 若另一并发请求已完成续期，直接复用最新有效会话，避免重复打续期接口。
        if (revision.get() != captured.generation && !isExpired() && cookie().isNotBlank() && cookie() != captured.cookie) {
            val latestAccount = account()?.userId
            val oldUserId = captured.cookie.cookieValues()["userid"]
            if (latestAccount != null && latestAccount == oldUserId) {
                return@synchronized capture()
            }
        }
        if (revision.get() != captured.generation || cookie() != captured.cookie) return@synchronized null
        val refreshResult = runCatchingCancellable { tokenRefresh.refresh(captured.cookie) }.getOrNull()
            ?: return@synchronized null
        val refreshedCookie = refreshResult.refreshedCookie ?: return@synchronized null
        val current = account() ?: return@synchronized null
        val saved = runCatching {
            save(captured, refreshedCookie, current)
            capture()
        }.getOrNull()
        if (saved != null) {
            api.clearAccountCaches()
        }
        saved
    }

    @Synchronized fun beginLogin(): Long = loginGeneration.incrementAndGet()

    @Synchronized fun save(captured: KugouAccountRequest, cookie: String, account: MusicAccount, expectedLogin: Long? = null) {
        check(captured)
        check(expectedLogin == null || loginGeneration.get() == expectedLogin) { "登录请求已取消" }
        val previousAccount = this.account()?.userId
        val wasExpired = isExpired()
        val sessionChanged = kugouSessionChanged(this.cookie(), previousAccount, cookie, account.userId, expectedLogin) || wasExpired
        val cookieMap = cookie.cookieValues()
        if (KugouProtocol.isRegisteredDfid(cookieMap["dfid"])) {
            val device = persistedDeviceIdentity(cookie)
            if (device.dfid != cookieMap["dfid"]) saveDeviceIdentity(device.copy(dfid = cookieMap.getValue("dfid")))
        }
        check(
            preferences.edit()
                .putString(KEY_CREDENTIAL, cookie)
                .putString(KEY_USER_ID, account.userId)
                .putString(KEY_NICKNAME, account.nickname)
                .putString(KEY_AVATAR_URL, account.avatarUrl)
                .putBoolean(KEY_VIP_ACCESS, account.hasVipAccess)
                .putBoolean(KEY_EXPIRED, false)
                .remove(KEY_EXPIRED_REASON)
                .commit(),
        )
        if (sessionChanged) {
            revision.incrementAndGet()
            loginGeneration.incrementAndGet()
            api.clearAccountCaches()
        }
        if (previousAccount != account.userId) clearAccountContentMemory()
    }

    /** 服务端明确返回登录失效码且续期失败时保留本地账号摘要并切入 EXPIRED，便于用户查看原因并重新登录。 */
    @Synchronized fun markExpired(captured: KugouAccountRequest, reason: String) {
        if (closed || revision.get() != captured.generation || cookie() != captured.cookie) return
        val normalized = reason.ifBlank { "酷狗音乐登录状态已失效，请重新登录" }
        if (isExpired() && expiredReason() == normalized) return
        preferences.edit()
            .putBoolean(KEY_EXPIRED, true)
            .putString(KEY_EXPIRED_REASON, normalized)
            .commit()
        membership.clear()
        api.clearAccountCaches()
        revision.incrementAndGet()
    }

    /** 冷启动延迟静默补齐真实 dfid 并核验概念版会员权益，仅在明确失效且续期失败时切 EXPIRED。 */
    fun scheduleStartupVerification() {
        if (closed || cookie().isBlank()) return
        scope.launch(Dispatchers.IO) {
            delay(STARTUP_VERIFY_DELAY_MS)
            if (closed) return@launch
            var captured = runCatching { capture() }.getOrNull() ?: return@launch
            if (captured.cookie.isBlank() || account() == null) return@launch
            // 若历史会话缺少服务端分配的真实 dfid，静默注册一次并回写，减少风控与掉登录。
            if (!KugouProtocol.isRegisteredDfid(captured.cookie.cookieValues()["dfid"])) {
                val upgradedCookie = runCatchingCancellable {
                    ensureRegisteredDeviceCookie(captured.cookie)
                }.getOrDefault(captured.cookie)
                if (upgradedCookie != captured.cookie && !closed) {
                    val current = account()
                    if (current != null && runCatching { save(captured, upgradedCookie, current) }.isSuccess) {
                        captured = runCatching { capture() }.getOrNull() ?: return@launch
                    }
                }
            }
            var checkResult = runCatchingCancellable { membership.verifyAccount(captured.cookie) }.getOrNull()
                ?: return@launch
            if (closed || revision.get() != captured.generation || cookie() != captured.cookie) return@launch
            if (checkResult.sessionExpired) {
                val refreshed = tryRefreshSession(captured)
                if (refreshed != null) {
                    captured = refreshed
                    checkResult = runCatchingCancellable { membership.verifyAccount(captured.cookie) }.getOrNull()
                        ?: return@launch
                }
            }
            if (closed || revision.get() != captured.generation || cookie() != captured.cookie) return@launch
            if (checkResult.sessionExpired) {
                markExpired(captured, "酷狗音乐登录凭证已过期（${checkResult.errorCode}），请重新登录")
                return@launch
            }
            val current = account() ?: return@launch
            val mergedCookie = kugouMergeProfileIntoCookie(captured.cookie, checkResult)
            val updated = current.copy(
                nickname = checkResult.nickname ?: current.nickname,
                avatarUrl = checkResult.avatarUrl ?: current.avatarUrl,
                hasVipAccess = checkResult.hasVipAccess ?: current.hasVipAccess,
            )
            if (updated != current || mergedCookie != captured.cookie || isExpired()) {
                runCatching { save(captured, mergedCookie, updated) }
            }
            // 仅当用户在酷狗设置页开启开关且今天尚未领取时，静默执行一次每日领 VIP。
            if (!closed && isAutoDailyVipEnabled()) {
                val today = dailyVip.todayDateString()
                if (lastDailyVipClaimDay(updated.userId) != today) {
                    runCatchingCancellable { claimDailyVipNow() }
                }
            }
        }
    }

    @Synchronized fun logout() {
        check(!closed)
        val editor = preferences.edit()
        preferences.all.keys.filter { it.startsWith("session_kugou_") }.forEach { editor.remove(it) }
        check(editor.commit())
        revision.incrementAndGet()
        loginGeneration.incrementAndGet()
        membership.clear()
        api.clearAccountCaches()
        clearAccountContentMemory()
    }

    override fun close() {
        if (closed) return
        closed = true
        revision.incrementAndGet()
        loginGeneration.incrementAndGet()
        membership.clear()
        api.clearAccountCaches()
        clearAccountContentMemory()
        lifetime.cancel()
        lease.close()
    }

    companion object {
        private const val KEY_CREDENTIAL = "session_kugou_credential"
        private const val KEY_USER_ID = "session_kugou_user_id"
        private const val KEY_NICKNAME = "session_kugou_nickname"
        private const val KEY_AVATAR_URL = "session_kugou_avatar_url"
        private const val KEY_VIP_ACCESS = "session_kugou_vip_access"
        private const val KEY_EXPIRED = "session_kugou_expired"
        private const val KEY_EXPIRED_REASON = "session_kugou_expired_reason"
        private const val KEY_DEVICE_GUID = "kugou_device_guid"
        private const val KEY_DEVICE_MID = "kugou_device_mid"
        private const val KEY_DEVICE_MAC = "kugou_device_mac"
        private const val KEY_DEVICE_DEV = "kugou_device_dev"
        private const val KEY_DEVICE_DFID = "kugou_device_dfid"
        private const val KEY_AUTO_DAILY_VIP = "kugou_setting_auto_daily_vip"
        private const val KEY_DAILY_VIP_DAY_PREFIX = "kugou_daily_vip_day_"
        private const val STARTUP_VERIFY_DELAY_MS = 2_500L
        private const val DEVICE_REGISTER_COOLDOWN_MS = 60_000L
    }
}

internal fun kugouMergeProfileIntoCookie(cookie: String, check: KugouAccountCheck): String {
    if (cookie.isBlank()) return cookie
    val values = cookie.cookieValues().toMutableMap()
    check.nickname?.takeIf(String::isNotBlank)?.let { values["nickname"] = it }
    check.avatarUrl?.takeIf(String::isNotBlank)?.let { values["avatar"] = it }
    check.vipType?.let { values["vip_type"] = it.toString() }
    check.musicType?.let { values["m_type"] = it.toString() }
    return values.asCookieHeader()
}

internal fun requireKugouAuthenticatedRequest(cookie: String, accountId: String?) {
    if (kugouAuthenticatedAccountId(cookie, accountId) == null) {
        throw SourceOperationException("AUTH_REQUIRED", "请先登录酷狗音乐")
    }
}

/** 本地校验凭证和账号 ID 是否完整（不联网），登录页和接口拦截共用这个判断。 */
internal fun kugouAuthenticatedAccountId(cookie: String, accountId: String?): String? {
    val values = cookie.cookieValues()
    return accountId?.takeIf { user ->
        user.toLongOrNull()?.let { it > 0 } == true &&
            values["userid"] == user && !values["token"].isNullOrBlank() && !values["KUGOU_API_MID"].isNullOrBlank()
    }
}
