package com.musicone.source.netease

import android.content.Context
import android.content.SharedPreferences

/** “猜你喜欢”的播放偏好，和登录信息存在同一份音源设置里，退出登录不清除。 */
internal class NeteaseRadioPreferences(context: Context) {
    private val preferences: SharedPreferences = context.getSharedPreferences("platform_settings", Context.MODE_PRIVATE)

    /** 开：心动模式放完接私人 FM；关：只播放私人 FM。 */
    var heartFirst: Boolean
        get() = preferences.getBoolean(KEY_HEART_FIRST, true)
        set(value) = preferences.edit().putBoolean(KEY_HEART_FIRST, value).apply()

    private companion object { const val KEY_HEART_FIRST = "netease_setting_radio_heart_first" }
}
