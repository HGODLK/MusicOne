package com.musicone.sample.classicplayer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musicone.source.sdk.SourceDescriptor
import com.musicone.source.sdk.SourceEntry
import com.musicone.source.sdk.SourceEnvironment
import com.musicone.source.sdk.SourceKind
import com.musicone.source.sdk.SourcePresentation
import com.musicone.source.sdk.SourceRoute

internal const val CLASSIC_SOURCE_ID = "com.musicone.sample.classicplayer"
internal const val CLASSIC_SOURCE_NAME = "经典播放器示例"
internal const val CLASSIC_VERSION_CODE = 1L
internal const val CLASSIC_VERSION_NAME = "0.1"
internal const val CLASSIC_PLAYER_ID = "classic"
internal const val CLASSIC_PLAYER_NAME = "经典播放器（纯数据样例）"
internal const val CLASSIC_PLAYER_ASSET = "players/classic.mscs"
internal const val CLASSIC_PAGE_COLOR_ARGB = 0xFF6C5CE7L

/**
 * 独立编译的音源包示例。
 *
 * 不写任何播放页接口，只在音源清单 players 里声明随包的 .mscs，播放页管理与设置都由宿主复用现成流程。
 * 不提供曲库、网络或真实音频服务。
 */
class ClassicPlayerSourceEntry : SourceEntry {
    override val descriptor = SourceDescriptor(
        id = CLASSIC_SOURCE_ID,
        name = CLASSIC_SOURCE_NAME,
        kind = SourceKind.MAIN,
        versionCode = CLASSIC_VERSION_CODE,
        versionName = CLASSIC_VERSION_NAME,
        capabilities = emptySet(),
        useCustomPages = false,
        requiresLogin = false,
        presentation = SourcePresentation(pageColorArgb = CLASSIC_PAGE_COLOR_ARGB),
    )

    override val implementedCapabilities get() = descriptor.capabilities

    override fun initialize(environment: SourceEnvironment) {}

    override fun close() {}

    /** 示例不提供真实曲库，仅展示本包用途。 */
    @Composable
    override fun Content(route: SourceRoute) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("经典播放器示例", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "本音源包只附带一个 .mscs 播放器示例，不提供曲库、账号或真实音频。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("播放器由音源清单 players 声明，在宿主的播放器管理中选择或切换；当前示例页面：${route.page}")
            }
        }
    }
}
