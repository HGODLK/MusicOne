package com.musicone.source.subsonic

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.musicone.source.sdk.SourceComponentScope
import com.musicone.source.sdk.SourceSettings
import com.musicone.source.subsonic.internal.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Subsonic 设置页：当前服务器的能力、歌词与播放记录开关、音乐库范围、备用地址与请求头。
 * 服务器的添加、切换和删除仍在登录页；音质沿用宿主的音质选择。
 */
internal class SubsonicSettingsPage(
    private val auth: SubsonicAuthentication,
    private val requests: SubsonicRequests,
    private val client: SubsonicClient,
    private val settings: SubsonicSettingsStore,
    private val components: () -> SourceComponentScope?,
) : SourceSettings {
    private data class Folder(val id: String, val name: String)

    @Composable override fun Content() {
        val scope = rememberCoroutineScope()
        val ui = remember { components() }
        val reduceMotion = auth.reduceMotion
        var server by remember { mutableStateOf(auth.current()) }
        var wordLyrics by remember { mutableStateOf(settings.wordLyrics) }
        var scrobble by remember { mutableStateOf(settings.scrobble) }
        var options by remember(server?.key) { mutableStateOf(server?.let { settings.server(it.key) } ?: SubsonicServerSettings()) }
        var folders by remember(server?.key) { mutableStateOf<List<Folder>?>(null) }
        var alternate by remember(server?.key) { mutableStateOf(options.alternateUrl) }
        var headers by remember(server?.key) { mutableStateOf(formatSubsonicHeaders(options.headers)) }
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf<String?>(null) }
        var error by remember { mutableStateOf<String?>(null) }

        fun launchTask(work: suspend () -> String?) {
            busy = true; status = null; error = null
            scope.launch {
                try { status = work() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message ?: "操作失败，请重试" }
                finally { busy = false }
            }
        }

        LaunchedEffect(server?.key) {
            val current = server ?: return@LaunchedEffect
            folders = try {
                requests.forServer(current.key) { target ->
                    client.get(target, "getMusicFolders").optJSONObject("musicFolders")?.objects("musicFolder").orEmpty()
                        .map { Folder(it.optString("id"), it.optString("name").ifBlank { "音乐库 ${it.optString("id")}" }) }
                        .filter { it.id.isNotBlank() }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
        }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val current = server
            PageGroup(ui, "服务器") {
                if (current == null) Hint("尚未连接服务器，请先在登录页添加。")
                else {
                    Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(current.displayName, style = MaterialTheme.typography.titleMedium)
                        Hint(listOf(current.serverType.replaceFirstChar { it.uppercase() }, current.serverVersion)
                            .filter(String::isNotBlank).joinToString(" ").ifBlank { "未知服务器" } +
                            if (current.openSubsonic) " · OpenSubsonic" else " · 标准 Subsonic")
                        Hint("歌词：" + when {
                            current.supportsWordLyrics -> "支持逐字（songLyrics v2）"
                            current.supportsStructuredLyrics -> "仅逐行（服务器未提供逐字，Navidrome 需 0.64 及以上）"
                            else -> "仅旧接口，只认 LRC 文本"
                        })
                        Hint("正在使用：${client.activeAddress(current)}")
                    }
                    PageButton(ui, if (busy) "检测中..." else "重新检测服务器能力", primary = false, enabled = !busy) {
                        launchTask {
                            server = auth.refreshCapabilities(current.key)
                            "已重新检测"
                        }
                    }
                }
            }

            PageGroup(ui, "歌词与播放记录") {
                SubsonicSwitchRow("请求逐字歌词", "服务器支持时获取逐字时间、翻译和读音；遇到歌词异常可关闭，改用逐行。",
                    wordLyrics, enabled = true, reduceMotion) { settings.wordLyrics = it; wordLyrics = it }
                SubsonicSwitchRow("上报播放记录", "开始播放时报告“正在播放”，听满一半或播完时计入播放次数。共用账号时可关闭。",
                    scrobble, enabled = true, reduceMotion) { settings.scrobble = it; scrobble = it }
            }

            if (current != null) PageGroup(ui, "音乐库范围") {
                val list = folders
                when {
                    list == null -> Hint("正在读取服务器上的音乐库...")
                    list.size < 2 -> Hint(if (list.isEmpty()) "服务器没有提供音乐库列表，始终使用全部内容。" else "服务器只有一个音乐库：${list.single().name}")
                    else -> {
                        Hint("搜索、首页、每日推荐、电台和我喜欢只看选中的库；都不选表示全部。")
                        list.forEach { folder ->
                            SubsonicSwitchRow(folder.name, if (folder.id in options.musicFolderIds) "已选" else "未选",
                                folder.id in options.musicFolderIds, enabled = !busy, reduceMotion) { checked ->
                                try {
                                    settings.updateServer(current.key) {
                                        it.copy(musicFolderIds = if (checked) it.musicFolderIds + folder.id else it.musicFolderIds - folder.id)
                                    }
                                    options = settings.server(current.key)
                                } catch (failure: Exception) { error = failure.message }
                            }
                        }
                    }
                }
            }

            if (current != null) PageGroup(ui, "网络") {
                PageField(ui, "备用地址（可选），例如外网域名", alternate, !busy) { alternate = it; status = null; error = null }
                Hint("主地址连不上时自动改用备用地址，回到能连上主地址的网络后再切回来。")
                SubsonicSwitchRow("封面固定使用备用地址", "封面地址会被保存下来，默认固定用主地址；主地址只在局域网可用时建议打开。",
                    options.coverUsesAlternate, enabled = !busy && options.alternateUrl.isNotBlank(), reduceMotion) { checked ->
                    try {
                        settings.updateServer(current.key) { it.copy(coverUsesAlternate = checked) }
                        options = settings.server(current.key)
                    } catch (failure: Exception) { error = failure.message }
                }
                OutlinedTextField(headers, { headers = it; status = null; error = null }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("自定义请求头（可选），每行一个“名称: 值”") }, minLines = 2)
                Hint("用于反向代理鉴权（如 Cloudflare Access），接口、播放和封面请求都会带上。")
                PageButton(ui, if (busy) "测试中..." else "保存并测试连接", primary = true, enabled = !busy) {
                    launchTask {
                        val alternateUrl = alternate.trim().takeIf(String::isNotEmpty)?.let(::normalizeSubsonicUrl).orEmpty()
                        require(alternateUrl != current.baseUrl) { "备用地址与主地址相同" }
                        val parsed = parseSubsonicHeaders(headers)
                        settings.updateServer(current.key) {
                            it.copy(alternateUrl = alternateUrl, headers = parsed, coverUsesAlternate = it.coverUsesAlternate && alternateUrl.isNotBlank())
                        }
                        options = settings.server(current.key)
                        alternate = alternateUrl
                        headers = formatSubsonicHeaders(parsed)
                        withContext(Dispatchers.IO) { client.get(current, "ping") }
                        "已保存，连接正常（${client.activeAddress(current)}）"
                    }
                }
                Hint("自签名 HTTPS 证书：在系统设置的“加密与凭据 → 安装证书 → CA 证书”中安装服务器证书后即可使用。")
            }

            status?.let { Hint(it) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(96.dp))
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 与宿主 SettingsSwitchRow / MusicOneSettingsSwitch 保持一致的双向动画开关行（同酷狗设置页）。 */
@Composable
private fun SubsonicSwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean, reduceMotion: Boolean,
    onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).alpha(if (enabled) 1f else 0.38f)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SubsonicSwitch(checked, reduceMotion)
    }
}

@Composable
private fun SubsonicSwitch(checked: Boolean, reduceMotion: Boolean) {
    val trackColor by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHighest,
        switchMotion(reduceMotion), label = "Subsonic 设置开关轨道")
    val thumbColor by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
        switchMotion(reduceMotion), label = "Subsonic 设置开关滑块")
    val borderColor by animateColorAsState(MaterialTheme.colorScheme.outline.copy(alpha = if (checked) 0f else 0.35f),
        switchMotion(reduceMotion), label = "Subsonic 设置开关边框")
    val thumbOffset by animateDpAsState(if (checked) 24.dp else 4.dp, switchMotion(reduceMotion), label = "Subsonic 设置开关位移")
    Box(Modifier.size(width = 52.dp, height = 32.dp).background(trackColor, CircleShape).border(1.dp, borderColor, CircleShape)) {
        Box(Modifier.offset(x = thumbOffset, y = 4.dp).size(24.dp).background(thumbColor, CircleShape))
    }
}

private fun <T> switchMotion(reduceMotion: Boolean): FiniteAnimationSpec<T> =
    if (reduceMotion) snap() else tween(240, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))
