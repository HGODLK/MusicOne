// 旧版自建播放页二进制空壳：仅供已编译旧音源包加载、校验和构造时链接，宿主不再查询或调用。
// 新音源不得使用；正式契约见音源清单 players 字段。
package com.musicone.source.sdk

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 宿主的原生播放器组件复用能力。
 *
 * 主音源自建播放页可通过 [componentsOrNull] 取得宿主提供的组件；每个元素只负责渲染对应部件，
 * 具体尺寸与位置由调用方的 modifier 决定。旧宿主未实现该接口时返回 null，音源包应自行降级。
 */
interface SourcePlayerComponentsAccess {
    val components: SourcePlayerComponents
}

/**
 * 宿主原生播放器组件的统一入口。
 *
 * `type` 取 [SourcePlayerComponentType] 中的常量；未知类型静默忽略，
 * 以便新音源包在旧宿主上仍能正常显示其余部件。
 */
interface SourcePlayerComponents {
    @Composable fun Element(type: String, modifier: Modifier)
}

/** 当前播放器设置页入口；由宿主播放器上下文按需实现。 */
interface SourcePlayerSettingsAccess {
    /** 当前播放器是否声明了可打开的设置页。 */
    val hasSettings: Boolean
    /** 请求宿主打开当前播放器的设置页；不可用或页面不可交互时由宿主忽略。 */
    fun openSettings()
}

/** [SourcePlayerComponents.Element] 支持的组件类型常量。 */
object SourcePlayerComponentType {
    const val ARTWORK = "artwork"
    const val TITLE = "title"
    const val ARTIST = "artist"
    const val CONTROLS = "controls"
    /** 已单独放置共享播放键时，播控行只保留两侧操作。 */
    const val CONTROL_SIDES = "controlSides"
    const val PROGRESS = "progress"
    const val TIME = "time"
    const val LYRICS = "lyrics"
    const val FAVORITE = "favorite"
    const val QUEUE = "queue"
    const val MENU = "menu"
    const val SETTINGS = "settings"
    const val PLAY_PAUSE = "playPause"
    const val QUALITY = "quality"
    const val AUDIO_INFO = "audioInfo"
    /** 单独摆放的上一首、下一首与播放模式；较早的宿主会忽略，不占位置以外的空间。 */
    const val PREVIOUS = "previous"
    const val NEXT = "next"
    const val PLAY_MODE = "playMode"
}

// 以下获取函数为内联：包内展开后不依赖宿主中的同名方法，旧宿主缺少接口类时返回 null 以便降级。
@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiContext.componentsOrNull(): SourcePlayerComponents? =
    try { (this as? SourcePlayerComponentsAccess)?.components } catch (_: LinkageError) { null }

@Suppress("NOTHING_TO_INLINE")
inline fun SourcePlayerUiContext.settingsAccessOrNull(): SourcePlayerSettingsAccess? =
    try { this as? SourcePlayerSettingsAccess } catch (_: LinkageError) { null }
