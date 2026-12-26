package com.musicone.source.netease

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.musicone.source.sdk.SourceEnvironment
import com.musicone.source.sdk.SourceSettings

/** 网易云音源设置页：与酷狗设置页同一套卡片和开关样式，跟随宿主主题。 */
internal class NeteaseSourceSettingsPage(
    private val environment: SourceEnvironment,
    private val preferences: NeteaseRadioPreferences,
) : SourceSettings {
    @Composable
    override fun Content() {
        val components = remember { environment.host.contentUi?.components?.forSource(NETEASE_SOURCE_ID) }
        var heartFirst by remember { mutableStateOf(preferences.heartFirst) }
        val groupContent: @Composable () -> Unit = {
            NeteaseSettingsSwitchRow(
                title = "优先播放心动模式",
                subtitle = "红心歌曲和相似推荐穿插播放，放完后自动接私人 FM。关闭后只播放私人 FM。",
                checked = heartFirst,
                enabled = true,
                reduceMotion = environment.host.reduceMotion,
                onChange = { enabled ->
                    preferences.heartFirst = enabled
                    heartFirst = enabled
                },
            )
        }
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (components != null) {
                    components.SettingsGroup(title = "猜你喜欢", content = groupContent)
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    ) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("猜你喜欢", style = MaterialTheme.typography.titleMedium)
                            groupContent()
                        }
                    }
                }
            }
        }
    }
}

/** 与宿主 SettingsSwitchRow / MusicOneSettingsSwitch 保持一致的双向动画开关行。 */
@Composable
private fun NeteaseSettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        NeteaseSettingsSwitch(checked = checked, reduceMotion = reduceMotion)
    }
}

@Composable
private fun NeteaseSettingsSwitch(checked: Boolean, reduceMotion: Boolean) {
    val trackColor by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHighest,
        neteaseSettingsMotion(reduceMotion),
        label = "网易云设置开关轨道",
    )
    val thumbColor by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
        neteaseSettingsMotion(reduceMotion),
        label = "网易云设置开关滑块",
    )
    val borderColor by animateColorAsState(
        MaterialTheme.colorScheme.outline.copy(alpha = if (checked) 0f else 0.35f),
        neteaseSettingsMotion(reduceMotion),
        label = "网易云设置开关边框",
    )
    val thumbOffset by animateDpAsState(
        if (checked) 24.dp else 4.dp,
        neteaseSettingsMotion(reduceMotion),
        label = "网易云设置开关位移",
    )
    Box(
        Modifier
            .size(width = 52.dp, height = 32.dp)
            .background(trackColor, CircleShape)
            .border(1.dp, borderColor, CircleShape),
    ) {
        Box(Modifier.offset(x = thumbOffset, y = 4.dp).size(24.dp).background(thumbColor, CircleShape))
    }
}

private fun <T> neteaseSettingsMotion(reduceMotion: Boolean): FiniteAnimationSpec<T> =
    if (reduceMotion) snap() else tween(240, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
