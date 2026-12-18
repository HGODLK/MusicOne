package com.musicone.source.netease

import android.content.Context
import com.musicone.source.sdk.SourceAccount
import com.musicone.source.sdk.SourceAccountState
import com.musicone.source.sdk.SourceSessionStatus
import java.util.concurrent.atomic.AtomicLong

internal const val NETEASE_SOURCE_ID = "com.musicone.source.netease"
internal const val NETEASE_PAGE_COLOR = 0xFFE84F50L

/**
 * 网易云会话与账号状态：只负责凭证读写和账号版本号，不含任何页面导航。
 * 偏好键沿用 platform_settings 里的 session_netease_*，兼容旧版迁移数据。
 */
internal class NeteaseSession(val context: Context) : AutoCloseable {
    private val preferences = context.getSharedPreferences("platform_settings", Context.MODE_PRIVATE)
    val collectionSort = NeteaseCollectionSort(context)
    val revision = NeteaseAccountRevision()
    val loginGeneration = AtomicLong(0)
    @Volatile private var closed = false
    @Volatile var expired = false
    val api = NeteaseApiClient { deviceId() }

    @Volatile var account: NeteaseAccount? = readAccount()
        private set

    fun check(expected: Long = revision.get()) {
        if (closed || revision.get() != expected) throw kotlinx.coroutines.CancellationException("网易云任务已失效")
    }

    fun credential(): String = preferences.getString("session_netease_credential", "").orEmpty()

    fun deviceId(): String = preferences.getString("session_netease_device_id", "").orEmpty().ifBlank {
        NeteaseCrypto.randomDeviceId().also { check(preferences.edit().putString("session_netease_device_id", it).commit()) }
    }

    fun currentAccount(): SourceAccountState = SourceAccountState(
        if (expired) SourceSessionStatus.EXPIRED
        else if (account != null && credential().isNotBlank()) SourceSessionStatus.AUTHENTICATED else SourceSessionStatus.GUEST,
        account?.toSourceAccount(), revision.get())

    private fun readAccount(): NeteaseAccount? {
        val id = preferences.getString("session_netease_user_id", "").orEmpty()
        if (id.isBlank() || credential().isBlank()) return null
        return NeteaseAccount(userId = id, nickname = preferences.getString("session_netease_nickname", "").orEmpty(),
            avatarUrl = preferences.getString("session_netease_avatar_url", null),
            hasVipAccess = preferences.getBoolean("session_netease_vip_access", false),
            backgroundUrl = preferences.getString("session_netease_background_url", null),
            signature = preferences.getString("session_netease_signature", "").orEmpty(),
            follows = preferences.getInt("session_netease_follows", 0),
            followers = preferences.getInt("session_netease_followers", 0))
    }

    @Synchronized fun saveSession(cookie: String, value: NeteaseAccount, expected: Long, login: Long? = null, refreshing: Boolean = false) {
        check(expected)
        if (login != null) check(loginGeneration.get() == login) { "登录已取消" }
        require(neteaseHasLoginCookie(cookie)) { "缺少完整网易云登录凭证" }
        check(preferences.edit().putString("session_netease_credential", cookie).putString("session_netease_user_id", value.userId)
            .putString("session_netease_nickname", value.nickname).putString("session_netease_avatar_url", value.avatarUrl)
            .putBoolean("session_netease_vip_access", value.hasVipAccess).putString("session_netease_background_url", value.backgroundUrl)
            .putString("session_netease_signature", value.signature).putInt("session_netease_follows", value.follows)
            .putInt("session_netease_followers", value.followers).commit()) { "会话写入失败" }
        revision.saved(account?.userId, value.userId, refreshing, expired)
        account = value
        expired = false
    }

    @Synchronized fun logout() {
        check()
        loginGeneration.incrementAndGet()
        revision.incrementAndGet()
        val editor = preferences.edit()
        preferences.all.keys.filter { it.startsWith("session_netease_") && it != "session_netease_device_id" }.forEach(editor::remove)
        // 写入空字符串标记用户主动退出登录，防止下次启动又把旧版账号自动迁回来
        check(editor.putString("session_netease_credential", "").commit())
        account = null
        expired = false
    }

    fun reloadSession() {
        account = readAccount()
        revision.incrementAndGet()
    }

    override fun close() {
        if (closed) return
        closed = true
        loginGeneration.incrementAndGet()
        revision.incrementAndGet()
    }
}

internal fun NeteaseAccount.toSourceAccount() = SourceAccount(userId, nickname, avatarUrl,
    if (hasVipAccess) "VIP" else null, backgroundUrl, signature, follows.toLong(), followers.toLong())