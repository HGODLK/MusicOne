// 旧版自建播放页二进制空壳：仅供已编译旧音源包加载、校验和构造时链接，宿主不再查询或调用。
// 新音源不得使用；正式契约见音源清单 players 字段。
package com.musicone.source.sdk

import androidx.compose.runtime.Composable

/**
 * 音源可选的播放器目录。未实现该接口的旧包由运行时按原自建播放器映射为 legacy 条目；
 * 实现后由宿主按声明的目录展示多个播放器及其设置页。
 */
interface SourcePlayerCatalogAccess {
    val players: List<SourcePlayerItem>
    val defaultPlayerId: String?
}

/** 一个可由宿主展示的播放器条目；provider 为空表示该条目没有自建播放页。 */
data class SourcePlayerItem(
    val id: String,
    val name: String,
    val provider: SourcePlayerUiProvider? = null,
    val presetAsset: String? = null,
    val settings: SourcePlayerSettings? = null,
    val author: String = "",
    val version: String = "",
    val description: String = "",
    val previewAsset: String? = null,
)

/** 播放器自己的设置页；返回由宿主通过 onBack 提供，页面不接管应用级导航。 */
interface SourcePlayerSettings {
    @Composable fun Content(onBack: () -> Unit)
}
