package com.musicone.source.qq

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musicone.source.qq.internal.PlatformLoginMethod

/** 短信登录与官方安卓统一扫码二选一，与宿主其他音源登录页视觉统一。 */
@Composable
internal fun QqLoginMethodSelector(method: PlatformLoginMethod, onSelect: (PlatformLoginMethod) -> Unit, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QqLoginMethodButton(
            label = "短信登录",
            selected = method == PlatformLoginMethod.SMS,
            enabled = enabled,
            onClick = { onSelect(PlatformLoginMethod.SMS) },
            modifier = Modifier.weight(1f),
        )
        QqLoginMethodButton(
            label = "扫码登录",
            selected = method != PlatformLoginMethod.SMS,
            enabled = enabled,
            onClick = { onSelect(PlatformLoginMethod.QR_CODE) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QqLoginMethodButton(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val buttonModifier = modifier.heightIn(min = 48.dp)
    if (selected) Button(onClick = onClick, enabled = enabled, modifier = buttonModifier) { Text(label) }
    else OutlinedButton(onClick = onClick, enabled = enabled, modifier = buttonModifier) { Text(label) }
}
