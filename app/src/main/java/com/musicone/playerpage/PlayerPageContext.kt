package com.musicone.playerpage

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** MSCS 页面与宿主经典动效共用的页面上下文，仅供宿主内部使用。 */
internal interface PlayerPageContext {
    val favorite: Boolean
    val timeline: PlayerPageTimeline
    val form: PlayerPageForm
    val safeDrawingInsets: PlayerPageInsets
    val transition: PlayerPageTransition
    val actions: PlayerPageActions
    fun dismiss()
    fun onFailure(message: String)
    @Composable fun Lyrics(modifier: Modifier = Modifier)
    @Composable fun SharedElement(element: PlayerSharedElement, modifier: Modifier = Modifier,
        content: @Composable () -> Unit)
}

internal interface PlayerPageActions {
    fun togglePlay()
    fun next()
    fun previous()
    fun seekTo(trackId: String, generation: Long, positionMs: Long)
    fun cyclePlaybackMode()
    fun selectQuality(id: String)
    fun refreshQualities()
    fun openQueue()
    fun toggleFavorite()
    fun retryLyrics()
}

/** 拖动进度时让宿主歌词跟手预览；拖动中反复调用 previewSeek，松手用 seekTo 提交，取消传 null。 */
internal interface PlayerSeekPreviewActions {
    fun previewSeek(trackId: String, generation: Long, positionMs: Long?)
}

/** 跟手拉出播放队列。位移与速度均为页面坐标中朝打开方向的分量，单位 px 与 px/s。 */
internal interface PlayerQueueGestureActions {
    fun queueDragStart(): Boolean
    fun queueDrag(deltaPx: Float)
    fun queueDragEnd(velocityPxPerSecond: Float)
    fun queueDragCancel()
}

/** 打开当前歌曲关联菜单；锚点为以页面根布局左上角为原点的页面坐标区域（px）。 */
internal interface PlayerTrackMenuActions {
    fun openTrackMenu(left: Float, top: Float, right: Float, bottom: Float, lyricOffset: Boolean): Boolean
}

/** 下拉收起播放页。位移与速度取页面坐标中朝收起方向的分量，单位 px 与 px/s。 */
internal interface PlayerDismissGestureActions {
    fun dismissDragStart(): Boolean
    fun dismissDrag(deltaPx: Float)
    fun dismissDragEnd(velocityPxPerSecond: Float)
    fun dismissDragCancel()
}

/** STACKED 为竖屏编排；SIDE 为横屏/双栏编排。 */
internal enum class PlayerLyricsStyle { STACKED, SIDE }

internal interface PlayerPageComponentsAccess {
    val components: PlayerPageComponents
}

internal interface PlayerPageComponents {
    @Composable fun Element(type: String, modifier: Modifier)
}

internal interface PlayerPageSettingsAccess {
    val hasSettings: Boolean
    fun openSettings()
}

/** PlayerPageComponents.Element 支持的组件类型常量。 */
internal object PlayerPageComponentType {
    const val ARTWORK = "artwork"
    const val TITLE = "title"
    const val ARTIST = "artist"
    const val CONTROLS = "controls"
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
    const val PREVIOUS = "previous"
    const val NEXT = "next"
    const val PLAY_MODE = "playMode"
}

internal fun PlayerPageContext.componentsOrNull(): PlayerPageComponents? =
    (this as? PlayerPageComponentsAccess)?.components

internal fun PlayerPageContext.settingsAccessOrNull(): PlayerPageSettingsAccess? =
    this as? PlayerPageSettingsAccess

internal fun PlayerPageActions.seekPreviewOrNull(): PlayerSeekPreviewActions? =
    this as? PlayerSeekPreviewActions

internal fun PlayerPageActions.queueGestureOrNull(): PlayerQueueGestureActions? =
    this as? PlayerQueueGestureActions

internal fun PlayerPageActions.trackMenuOrNull(): PlayerTrackMenuActions? =
    this as? PlayerTrackMenuActions

internal fun PlayerPageActions.dismissGestureOrNull(): PlayerDismissGestureActions? =
    this as? PlayerDismissGestureActions