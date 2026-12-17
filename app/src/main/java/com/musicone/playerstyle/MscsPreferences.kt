package com.musicone.playerstyle

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musicone.AudioEffectHorizontalSlider
import com.musicone.AudioEffectSliderScale
import com.musicone.PlaybackSettingsMenuHost
import com.musicone.PlaybackSettingsMenuOption
import com.musicone.SettingsGroup
import com.musicone.SettingsHeader
import com.musicone.SettingsMenuRow
import com.musicone.SettingsRowInset
import com.musicone.SettingsSwitchRow
import org.json.JSONObject
import java.util.Locale

/** 一个播放器风格设置页的运行时数据：持久化读写器、manifest 定义和当前值。 */
private class MscsPreferencesState(
    val store: MscsValueStore,
    val definitions: List<MscsSettingDefinition>,
    val values: Map<String, Any>,
)

/** 监听偏好变化并读取当前值；设置页与播放页渲染共用同一份持久化数据，写入后实时同步。 */
@Composable
private fun rememberMscsPreferencesState(styleKey: String, manifest: JSONObject): MscsPreferencesState {
    val context = LocalContext.current
    val preferences = remember(context) { mscsPreferences(context) }
    val store = remember(preferences) { createMscsValueStore(preferences) }
    val definitions = remember(manifest) { parseMscsSettings(manifest) }
    var values by remember(preferences, styleKey, definitions) {
        mutableStateOf(store.read(styleKey, definitions))
    }
    DisposableEffect(preferences, styleKey, definitions) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == null || changedKey == mscsStorageKey(styleKey)) {
                values = store.read(styleKey, definitions)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        // 注册后再读一次，避免刚好错过注册瞬间写入的值。
        values = store.read(styleKey, definitions)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return MscsPreferencesState(store, definitions, values)
}

/** 供自定义播放器渲染层读取当前 styleKey 的设置值：开关为 Boolean、滑块为 Float、选项为 String。 */
@Composable
internal fun rememberMscsValues(styleKey: String, manifest: JSONObject): Map<String, Any> =
    rememberMscsPreferencesState(styleKey, manifest).values

/**
 * 自定义播放器设置页：复用现有设置标题、卡片、开关、菜单与滑块组件，
 * 按 styleKey 隔离并实时写入本机偏好；各形态统一使用居中的单栏列表，平板不额外拉宽阅读距离。
 */
@Composable
internal fun MscsPreferences(styleKey: String, manifest: JSONObject, bottomInset: Dp = 0.dp, onBack: () -> Unit) {
    val state = rememberMscsPreferencesState(styleKey, manifest)
    val context = LocalContext.current
    val title = remember(manifest) { mscsPreferencesTitle(manifest) }
    val description = remember(manifest) { manifest.optString("description").trim() }
    // 底栏高度已含系统导航栏；从播放页里打开时没有底栏，只避让导航栏。
    val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom = maxOf(bottomInset, navigation)
    PlaybackSettingsMenuHost(bottom) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(
                Modifier.fillMaxSize().statusBarsPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val gutter = if (maxWidth >= 600.dp) 32.dp else 20.dp
                LazyColumn(
                    Modifier.widthIn(max = 760.dp).fillMaxSize(),
                    contentPadding = PaddingValues(start = gutter, end = gutter, top = 20.dp, bottom = bottom + 24.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    item {
                        Column {
                            SettingsHeader(title, onBack, singleLine = true)
                            if (description.isNotEmpty()) {
                                Text(
                                    description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 5.dp, end = 4.dp, top = 8.dp),
                                )
                            }
                        }
                    }
                    if (state.definitions.isEmpty()) {
                        item {
                            Text(
                                "该播放器没有提供可调整的设置。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    } else {
                        item {
                            SettingsGroup("设置项") {
                                state.definitions.forEach { definition ->
                                    MscsSettingRow(
                                        styleKey = styleKey,
                                        definition = definition,
                                        value = state.values[definition.key] ?: definition.defaultValue,
                                        onChange = { rawValue ->
                                            val saved = state.store.update(styleKey, state.definitions, definition.key, rawValue)
                                            if (definition.type == MscsSettingType.IMAGE) pruneMscsUserImages(context, styleKey, saved.values)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MscsSettingRow(styleKey: String, definition: MscsSettingDefinition, value: Any, onChange: (Any) -> Unit) {
    when (definition.type) {
        MscsSettingType.SWITCH -> {
            val checked = value as? Boolean ?: definition.defaultValue as Boolean
            SettingsSwitchRow(
                title = definition.label,
                subtitle = null,
                checked = checked,
                onChange = { onChange(it) },
            )
        }

        MscsSettingType.SLIDER -> MscsSliderRow(definition, value, onChange)
        MscsSettingType.COLOR -> MscsColorRow(definition, value as? String ?: definition.defaultValue as String, onChange)
        MscsSettingType.IMAGE -> MscsImageRow(styleKey, definition, value as? String ?: definition.defaultValue as String, onChange)

        MscsSettingType.CHOICE -> {
            val current = value as? String ?: definition.defaultValue as String
            SettingsMenuRow(
                title = definition.label,
                value = current,
                options = definition.options.map { option ->
                    PlaybackSettingsMenuOption(option, option == current) { onChange(option) }
                },
            )
        }
    }
}

/** 滑块行：沿用音效页同款滑条与双击恢复默认手势，标题右侧显示当前数值。 */
@Composable
private fun MscsSliderRow(definition: MscsSettingDefinition, value: Any, onChange: (Any) -> Unit) {
    val min = definition.min
    val max = definition.max.takeIf { it > min } ?: (min + 1f)
    val current = ((value as? Number)?.toFloat()?.takeIf { it.isFinite() }
        ?: (definition.defaultValue as Number).toFloat()).coerceIn(min, max)
    val scale = remember(min, max) { AudioEffectSliderScale(min.toDouble(), max.toDouble()) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = SettingsRowInset, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(definition.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(
                formatMscsSliderValue(current),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        AudioEffectHorizontalSlider(
            value = current.toDouble(),
            scale = scale,
            onChange = { onChange(it.toFloat()) },
            onReset = { onChange(definition.defaultValue) },
            bipolar = false,
        )
    }
}

/** 滑块文字：整数不带小数点，小数最多保留两位并去掉末尾零。 */
internal fun formatMscsSliderValue(value: Float): String {
    val text = String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    return if (text == "-0") "0" else text
}

private fun mscsPreferencesTitle(manifest: JSONObject): String {
    val name = manifest.optString("name").trim()
    return when {
        name.isEmpty() -> "播放器设置"
        name.endsWith("设置") -> name
        else -> "${name}设置"
    }
}