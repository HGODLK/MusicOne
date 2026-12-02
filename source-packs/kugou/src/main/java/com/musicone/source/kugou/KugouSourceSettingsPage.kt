package com.musicone.source.kugou

import android.content.SharedPreferences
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.musicone.source.sdk.SourceSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 酷狗音源包设置页：直接复用宿主 SettingsGroup / ActionButton 与设置开关动效，继承宿主主题。 */
internal class KugouSourceSettingsPage(
    private val state: () -> KugouPackageState,
) : SourceSettings {
    @Composable
    override fun Content() {
        val owner = state()
        val scope = rememberCoroutineScope()
        val reduceMotion = owner.environment.host.reduceMotion
        val components = remember(owner) {
            owner.environment.host.contentUi?.components?.forSource(KUGOU_SOURCE_ID)
        }

        var autoDailyVip by remember(owner) { mutableStateOf(owner.isAutoDailyVipEnabled()) }
        var signedIn by remember(owner) { mutableStateOf(owner.account() != null && !owner.isExpired()) }
        var lastClaimDay by remember(owner) { mutableStateOf(owner.lastDailyVipClaimDay()) }
        var busy by remember { mutableStateOf(false) }
        var statusMessage by remember { mutableStateOf<String?>(null) }
        var errorMessage by remember { mutableStateOf<String?>(null) }

        DisposableEffect(owner) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key.startsWith("session_kugou_") || key.startsWith("kugou_setting_") || key.startsWith("kugou_daily_vip_")) {
                    autoDailyVip = owner.isAutoDailyVipEnabled()
                    signedIn = owner.account() != null && !owner.isExpired()
                    lastClaimDay = owner.lastDailyVipClaimDay()
                }
            }
            owner.preferences.registerOnSharedPreferenceChangeListener(listener)
            val task = owner.environment.host.registerTask { scope.cancel() }
            onDispose {
                owner.preferences.unregisterOnSharedPreferenceChangeListener(listener)
                task.close()
            }
        }

        fun claimNow() {
            scope.launch {
                busy = true
                errorMessage = null
                statusMessage = "正在领取今日概念版 VIP..."
                try {
                    val result = owner.claimDailyVipNow()
                    lastClaimDay = owner.lastDailyVipClaimDay()
                    if (result.succeeded) {
                        statusMessage = result.message.ifBlank { "今日概念版 VIP 已领取" }
                    } else {
                        statusMessage = null
                        errorMessage = result.message.ifBlank { "领取失败，请稍后重试" }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    statusMessage = null
                    errorMessage = failure.asUserMessage()
                } finally {
                    busy = false
                }
            }
        }

        val today = owner.dailyVip.todayDateString()
        val summaryText = when {
            !signedIn -> "当前未登录酷狗账号"
            lastClaimDay == today -> "今日（$today）已完成领取"
            !lastClaimDay.isNullOrBlank() -> "上次领取日期：$lastClaimDay"
            else -> "今日尚未领取"
        }

        val groupContent: @Composable () -> Unit = {
            KugouSettingsSwitchRow(
                title = "每日自动签到领 VIP",
                subtitle = "默认关闭。开启后，已登录账号每天首次启动时自动领取当日概念版畅听 VIP 并尝试升级，同时刷新会员权益。",
                checked = autoDailyVip,
                enabled = !busy,
                reduceMotion = reduceMotion,
                onChange = { enabled ->
                    owner.setAutoDailyVipEnabled(enabled)
                    autoDailyVip = enabled
                    errorMessage = null
                    if (enabled) {
                        if (signedIn) claimNow() else statusMessage = "已开启，登录酷狗账号后生效"
                    } else {
                        statusMessage = "已关闭每日自动领取"
                    }
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                if (components != null) {
                    components.ActionButton(
                        title = if (busy) "领取中..." else "立即领取",
                        enabled = signedIn && !busy,
                        primary = false,
                        onClick = ::claimNow,
                    )
                } else {
                    Surface(
                        onClick = ::claimNow,
                        enabled = signedIn && !busy,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.heightIn(min = 40.dp).alpha(if (signedIn && !busy) 1f else 0.38f),
                    ) {
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                            Text(if (busy) "领取中..." else "立即领取", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            statusMessage?.takeIf(String::isNotBlank)?.let { tip ->
                Text(
                    text = tip,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            errorMessage?.takeIf(String::isNotBlank)?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (components != null) {
                    components.SettingsGroup(title = "概念版权益", content = groupContent)
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    ) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("概念版权益", style = MaterialTheme.typography.titleMedium)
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
private fun KugouSettingsSwitchRow(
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
        KugouSettingsSwitch(checked = checked, reduceMotion = reduceMotion)
    }
}

@Composable
private fun KugouSettingsSwitch(checked: Boolean, reduceMotion: Boolean) {
    val trackColor by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHighest,
        kugouSettingsMotion(reduceMotion),
        label = "酷狗设置开关轨道",
    )
    val thumbColor by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
        kugouSettingsMotion(reduceMotion),
        label = "酷狗设置开关滑块",
    )
    val borderColor by animateColorAsState(
        MaterialTheme.colorScheme.outline.copy(alpha = if (checked) 0f else 0.35f),
        kugouSettingsMotion(reduceMotion),
        label = "酷狗设置开关边框",
    )
    val thumbOffset by animateDpAsState(
        if (checked) 24.dp else 4.dp,
        kugouSettingsMotion(reduceMotion),
        label = "酷狗设置开关位移",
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

private fun <T> kugouSettingsMotion(reduceMotion: Boolean): FiniteAnimationSpec<T> =
    if (reduceMotion) snap() else tween(240, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
