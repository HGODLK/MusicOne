package com.musicone.playerstyle

import com.musicone.ExperienceOptions

/**
 * 作者能读到的用户显示偏好，只读。名字统一以 pref. 开头；
 * 总开关关掉时分项也算关掉，作者不用自己把两个条件拼起来。
 */
internal val MSCS_HOST_PREFS: Map<String, (ExperienceOptions) -> Boolean> = linkedMapOf(
    "pref.compact" to { it.compactPlayerControls },
    "pref.reduceMotion" to { it.reduceMotion },
    "pref.noBlur" to { it.disableBlur },
    "pref.noLyricBlur" to { it.disableBlur || it.disableLyricBlur },
    "pref.noControlsBlur" to { it.disableBlur || it.disablePlayerControlsBlur },
    "pref.noWordHighlight" to { !it.verbatimLyricAnimation },
)

/** 此刻成立的偏好条件。清单没提到任何一项时不读取设置，用户改设置也不会惊动页面。 */
internal fun mscsActivePrefs(mentioned: Set<String>, options: () -> ExperienceOptions): Set<String> {
    val wanted = MSCS_HOST_PREFS.filterKeys { it in mentioned }
    if (wanted.isEmpty()) return emptySet()
    val now = options()
    return wanted.filterValues { it(now) }.keys
}
