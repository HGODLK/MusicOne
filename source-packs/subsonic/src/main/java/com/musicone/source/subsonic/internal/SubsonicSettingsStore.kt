package com.musicone.source.subsonic.internal

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** 单台服务器的附加设置；按服务器 key（地址＋用户名）保存，登录前也能先填好。 */
internal data class SubsonicServerSettings(
    /** 只看这些音乐库；为空表示全部。 */
    val musicFolderIds: Set<String> = emptySet(),
    /** 备用地址（如外网域名）；主地址连不上时自动改用。 */
    val alternateUrl: String = "",
    /** 封面地址会被宿主保存，固定用一个两边都能访问的地址；默认主地址。 */
    val coverUsesAlternate: Boolean = false,
    /** 反向代理鉴权等需要的自定义请求头，接口、播放和封面请求都会带上。 */
    val headers: Map<String, String> = emptyMap(),
)

/** 按服务器读取附加设置；客户端只依赖这个接口，单元测试可以直接给一份设置，不需要 Android 环境。 */
internal fun interface SubsonicServerSettingsSource {
    fun server(key: String): SubsonicServerSettings
}

/** Subsonic 音源自己的设置；全局开关与按服务器的设置分开保存，读取走内存快照。 */
internal class SubsonicSettingsStore(context: Context) : SubsonicServerSettingsSource {
    val preferences: SharedPreferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val servers = ConcurrentHashMap<String, SubsonicServerSettings>()

    /** 向服务器请求逐字歌词（songLyrics v2）；关掉后只取逐行。 */
    var wordLyrics: Boolean
        get() = preferences.getBoolean(KEY_WORD_LYRICS, true)
        set(value) { preferences.edit().putBoolean(KEY_WORD_LYRICS, value).apply() }

    /** 上报“正在播放”和播放次数。 */
    var scrobble: Boolean
        get() = preferences.getBoolean(KEY_SCROBBLE, true)
        set(value) { preferences.edit().putBoolean(KEY_SCROBBLE, value).apply() }

    override fun server(key: String): SubsonicServerSettings = servers.getOrPut(key) {
        runCatching { decode(preferences.getString(serverKey(key), null)) }.getOrNull() ?: SubsonicServerSettings()
    }

    fun updateServer(key: String, change: (SubsonicServerSettings) -> SubsonicServerSettings) = synchronized(this) {
        val next = change(server(key))
        check(preferences.edit().putString(serverKey(key), encode(next)).commit()) { "设置保存失败，请重试" }
        servers[key] = next
    }

    fun removeServer(key: String) = synchronized(this) {
        preferences.edit().remove(serverKey(key)).apply()
        servers.remove(key)
    }

    private fun encode(value: SubsonicServerSettings): String = JSONObject()
        .put("musicFolderIds", JSONArray(value.musicFolderIds.sorted()))
        .put("alternateUrl", value.alternateUrl)
        .put("coverUsesAlternate", value.coverUsesAlternate)
        .put("headers", JSONObject(value.headers))
        .toString()

    private fun decode(text: String?): SubsonicServerSettings? {
        if (text.isNullOrBlank()) return null
        val json = JSONObject(text)
        val folders = json.optJSONArray("musicFolderIds")
        val headers = json.optJSONObject("headers")
        return SubsonicServerSettings(
            musicFolderIds = folders?.let { list -> (0 until list.length()).map(list::optString).filter(String::isNotBlank).toSet() }.orEmpty(),
            alternateUrl = json.optString("alternateUrl"),
            coverUsesAlternate = json.optBoolean("coverUsesAlternate"),
            headers = headers?.keys()?.asSequence()?.associateWith { headers.optString(it) }.orEmpty(),
        )
    }

    private fun serverKey(key: String) = "$KEY_SERVER_PREFIX$key"

    companion object {
        const val PREFERENCES = "subsonic_settings"
        const val KEY_WORD_LYRICS = "subsonic_setting_word_lyrics"
        const val KEY_SCROBBLE = "subsonic_setting_scrobble"
        const val KEY_SERVER_PREFIX = "subsonic_setting_server_"
    }
}

/**
 * 解析用户填写的请求头，每行一个“名称: 值”。
 * 认证参数由音源自己管理，不允许覆盖；格式不对的行直接报错，避免静默丢失。
 */
internal fun parseSubsonicHeaders(text: String): Map<String, String> {
    val result = linkedMapOf<String, String>()
    text.lineSequence().map(String::trim).filter(String::isNotEmpty).forEach { line ->
        val name = line.substringBefore(':', "").trim()
        val value = line.substringAfter(':', "").trim()
        require(name.isNotEmpty() && ':' in line) { "请求头格式应为“名称: 值”：$line" }
        require(name.all { it.isLetterOrDigit() || it in "-_" }) { "请求头名称只能包含字母、数字、- 和 _：$name" }
        require(value.none { it == '\r' || it == '\n' }) { "请求头的值不能换行：$name" }
        require(!name.equals("Host", ignoreCase = true) && !name.equals("Content-Length", ignoreCase = true)) { "不能自定义 $name 请求头" }
        result[name] = value
    }
    return result
}

internal fun formatSubsonicHeaders(headers: Map<String, String>): String =
    headers.entries.joinToString("\n") { (name, value) -> "$name: $value" }
