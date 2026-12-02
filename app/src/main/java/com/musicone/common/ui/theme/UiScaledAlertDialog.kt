package com.musicone

import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable

/**
 * 跟随“界面大小”的 AlertDialog：弹窗是独立窗口会重置密度，这里给每个内容槽位补上缩放。
 * 外框的固定边距和宽度仍由 Material 按系统密度决定，档位差别不大，不单独重写外框。
 */
@Composable
internal fun UiScaledAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = { ProvideUiScale(confirmButton) },
        dismissButton = dismissButton?.let { slot -> { ProvideUiScale(slot) } },
        title = title?.let { slot -> { ProvideUiScale(slot) } },
        text = text?.let { slot -> { ProvideUiScale(slot) } },
    )
}
