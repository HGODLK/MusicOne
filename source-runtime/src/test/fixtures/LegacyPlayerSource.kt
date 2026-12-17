// 旧 SDK 编译夹具源码：由测试资源里的 legacy-player-fixture.jar 编译而来，用于验证旧入口仍能加载与构造。
package org.example.legacy

import androidx.compose.runtime.Composable
import com.musicone.source.sdk.*

/** 模拟旧音源入口：构造时创建旧播放页 provider，其它能力照常可用。 */
class LegacyPlayerSourceEntry : SourceEntry, SourcePlayerUiProviderAccess {
    override val descriptor = SourceDescriptor(
        id = "org.example.legacy",
        name = "旧播放页夹具",
        kind = SourceKind.MAIN,
        versionCode = 7,
        versionName = "1.7",
        capabilities = emptySet(),
    )
    override val implementedCapabilities get() = descriptor.capabilities
    override val playerUiProvider: SourcePlayerUiProvider = LegacyPlayerUi()
    var initialized = false
        private set

    override fun initialize(environment: SourceEnvironment) {
        initialized = true
    }

    override fun close() {}
    @Composable override fun Content(route: SourceRoute) {}
    fun ping(): String = "pong"
}

/** 旧播放页实现：覆盖声明、入场数据类、枚举、默认方法类与宿主数据读取入口。 */
class LegacyPlayerUi : SourcePlayerUiProvider {
    override val playerUiDeclaration = SourcePlayerUiDeclaration(
        supportsPhone = true,
        supportsTablet = true,
        supportsPhoneLandscape = true,
        opening = SourcePlayerOpening(
            durationMillis = 480,
            barParticipates = true,
            sharedElements = setOf(
                SourcePlayerSharedElement.ARTWORK,
                SourcePlayerSharedElement.TITLE,
                SourcePlayerSharedElement.ARTIST,
                SourcePlayerSharedElement.PLAY_PAUSE,
            ),
            pageFade = false,
            sharedOnClose = true,
            sharedScale = mapOf(SourcePlayerSharedElement.TITLE to SourcePlayerSharedScale.UNIFORM),
            artworkCornerDp = 16f,
            glass = true,
            barCrossfade = true,
        ),
    )

    @Composable
    override fun Player(context: SourcePlayerUiContext) {
        val form: SourcePlayerForm = context.form
        val insets: SourcePlayerInsets = context.safeDrawingInsets
        val snapshot: SourcePlayerSnapshot = context.snapshot
        val timeline: SourcePlayerTimeline = context.timeline
        val transition: SourcePlayerTransition = context.transition
        val actions: SourcePlayerUiActions = context.actions
        context.Lyrics()
        context.SharedElement(SourcePlayerSharedElement.ARTWORK) {}
        context.backdropOrNull()
        context.queueSnapshotOrNull()
        context.lyricsDataOrNull()
        context.audioInfoAccessOrNull()
        context.lyricsMotionOrNull()
        actions.seekPreviewOrNull()
        actions.queueGestureOrNull()
        actions.trackMenuOrNull()
        actions.dismissGestureOrNull()
        if (form == SourcePlayerForm.TABLET && insets.left.value >= 0f && snapshot.favorite &&
            timeline.advancing && transition.opening) {
            context.dismiss()
        }
    }
}
