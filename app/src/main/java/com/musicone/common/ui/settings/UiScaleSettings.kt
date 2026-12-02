package com.musicone

import androidx.compose.runtime.Composable

/** “界面大小”四档菜单，和歌词大小同一套设置行。 */
@Composable
internal fun UiScaleSettings() {
    val selected = ExperiencePreferences.options.uiScale
    SettingsMenuRow("界面大小", selected.label,
        UiScale.entries.map { scale ->
            PlaybackSettingsMenuOption(scale.label, scale == selected) {
                ExperiencePreferences.update(ExperiencePreferences.options.copy(uiScale = scale))
            }
        })
}
