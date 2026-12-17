package com.musicone

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun AppFontSettings(onOpenCustomFonts: () -> Unit = {}) {
    val context = LocalContext.current
    val selected = ExperiencePreferences.options.fontMode
    SettingsMenuRow("字体", selected.label,
        AppFontMode.entries.map { mode ->
            PlaybackSettingsMenuOption(mode.label, mode == selected, description = when (mode) {
                AppFontMode.DEFAULT -> "界面与歌词都使用更纱黑体"
                AppFontMode.SYSTEM -> "全局使用系统字体"
                AppFontMode.CLASSIC -> if (ClassicFontStore.state != ClassicFontState.NONE) "歌词与展示标题使用思源宋体"
                    else "歌词与展示标题使用思源宋体，需下载 ${formatFontFileSize(ClassicFontPack.totalBytes)}"
                AppFontMode.CUSTOM -> "分别自定义各语系界面、歌词与横屏时钟字体"
            }) {
                if (mode == AppFontMode.CLASSIC) ClassicFontSession.choose(ClassicFontUse.APP)
                else ExperiencePreferences.update(ExperiencePreferences.options.copy(fontMode = mode))
            }
        })
    ClassicFontRow()
    SettingsReveal(selected == AppFontMode.CUSTOM) {
        CustomFontStore.initialize(context)
        val customConfig = CustomFontStore.config
        CustomFontStore.revision
        val activeTask = CustomFontImportSession.activeTask
        val subtitle = when {
            activeTask != null -> activeTask.summary
            customConfig.records.isEmpty() && !customConfig.hasActiveOverrides() ->
                "未做修改时按默认显示，点此按语系导入与配置"
            else -> "已导入 ${customConfig.records.size} 个字体 · 界面、歌词与横屏时钟"
        }
        SettingsEntryRow("自定义字体配置", subtitle, trailing = {
            Text(" ›", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }, onClick = onOpenCustomFonts)
    }
}

/** 正在下载时显示进度，点开可取消；用着经典但没有完整包时提供下载；有经典字体时可删除。 */
@Composable
private fun ClassicFontRow() {
    val task = ClassicFontSession.task
    val state = ClassicFontStore.state
    val use = when {
        ExperiencePreferences.options.fontMode == AppFontMode.CLASSIC -> ClassicFontUse.APP
        ExperiencePreferences.options.fontMode == AppFontMode.CUSTOM &&
            CustomFontStore.config.fallback == CustomFontFallback.CLASSIC -> ClassicFontUse.CUSTOM_FALLBACK
        else -> null
    }
    SettingsReveal(task != null) {
        if (task != null) SettingsEntryRow(task.label, "已完成 ${task.downloadedBytes * 100 / task.totalBytes.coerceAtLeast(1L)}%，点此查看或取消", trailing = {}) {
            ClassicFontSession.openDownload(use ?: ClassicFontUse.APP)
        }
    }
    SettingsReveal(task == null && use != null && state != ClassicFontState.FULL) {
        val size = formatFontFileSize(ClassicFontPack.totalBytes)
        SettingsEntryRow(if (state == ClassicFontState.KEPT) "下载完整经典字体" else "经典字体未下载",
            if (state == ClassicFontState.KEPT) "正在用更新前保留的宋体，少数生僻字可能缺失；完整版 $size"
            else "暂时用更纱黑体显示，点此下载 $size", trailing = {}) {
            ClassicFontSession.openDownload(use ?: ClassicFontUse.APP)
        }
    }
    // 收起动画期间仍显示删除前的大小。
    val lastInstalledBytes = remember { LongArray(1) }
    val installedBytes = remember(ClassicFontStore.revision, state) {
        if (state != ClassicFontState.NONE) ClassicFontStore.installedBytes().also { lastInstalledBytes[0] = it }
        else lastInstalledBytes[0]
    }
    SettingsReveal(task == null && state != ClassicFontState.NONE) {
        SettingsEntryRow("删除经典字体", "释放 ${formatFontFileSize(installedBytes)}，正在使用时改回默认",
            trailing = {}, onClick = ClassicFontStore::delete)
    }
}
