package com.musicone

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** AutoEQ／Equalizer APO 文本导入（文件或剪贴板），当前均衡导出为文件或分享。 */
@Composable
internal fun AudioEffectImportExport(config: AudioEffectConfig, editor: AudioEffectEditorState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatchingCancellable { context.contentResolver.openInputStream(uri)?.use { it.readBytes().take(256 * 1024).toByteArray().decodeToString() } }.getOrNull()
            }
            editor.message = importEqualizerText(text)
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = EqualizerApoFormat.export(config)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatchingCancellable { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null }.getOrDefault(false)
            }
            editor.message = if (ok) "已导出" else "导出失败"
        }
    }
    SettingsGroup("导入与导出") { Column(AudioEffectGroupPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("支持导入 AutoEQ 或 Equalizer APO 格式的调音文本，会自动识别并填好参数",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryActionButton("导入文件", { opener.launch(arrayOf("text/*", "application/octet-stream")) }, Modifier.weight(1f), primary = false)
            LibraryActionButton("从剪贴板导入", { editor.message = importEqualizerText(clipboardText(context)) }, Modifier.weight(1f), primary = false)
        }
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryActionButton("导出文件", { saver.launch("MusicOne 均衡.txt") }, Modifier.weight(1f), primary = false)
                LibraryActionButton("分享", { shareEqualizer(context, config) }, Modifier.weight(1f), primary = false)
            }
            // 提示展开出现，下方内容平滑下移；内容变化时高度跟着过渡。
            val message = editor.message
            val last = remember { arrayOfNulls<String>(1) }
            if (message != null) last[0] = message
            SettingsReveal(message != null) {
                Text(last[0].orEmpty(), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 14.dp).animateContentSize(musicMotion(240)))
            }
        }
    } }
}

/** 解析并套用到当前设备，返回提示文字。 */
private fun importEqualizerText(text: String?): String {
    if (text.isNullOrBlank()) return "里面是空的，没有读到内容"
    val result = EqualizerApoFormat.parse(text) ?: return "没认出这是可用的调音格式"
    AudioEffectStore.update { result.applyTo(it) }
    val what = if (result.mode == EqualizerMode.PARAMETRIC) "${result.parametricBands.size} 个调音频段" else "10 段图形均衡"
    return "已导入 $what" + if (result.skipped > 0) "，有 ${result.skipped} 行没认出来已跳过" else ""
}

private fun clipboardText(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    return clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}

private fun shareEqualizer(context: Context, config: AudioEffectConfig) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, "MusicOne 均衡配置")
        .putExtra(Intent.EXTRA_TEXT, EqualizerApoFormat.export(config))
    runCatching { context.startActivity(Intent.createChooser(intent, "分享均衡配置").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
