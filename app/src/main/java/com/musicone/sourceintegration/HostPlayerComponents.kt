@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package com.musicone.sourceintegration
import com.musicone.playerpage.*

import androidx.compose.ui.geometry.RoundRect
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import com.musicone.mscsHandWindowClip
import com.musicone.playerstyle.LocalMscsLineWindow
import com.musicone.softMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.*
import com.musicone.source.sdk.*

/**
 * 宿主提供给音源自建播放页的原生组件复用实现。
 *
 * 进度、拖动、播控、封面、文字、收藏、音质菜单、音频信息等直接复用经典原生控件与同一份运行数据；
 * 关联菜单、队列、背景、歌词仍由宿主 SDK 的既有接口承担，这里只负责在元素槽位里摆出对应入口。
 * 每个类型都必须输出一个布局节点，保证 MSCS 元素画布按索引配对测量时不缺项。
 */
internal class HostPlayerComponents(
    private val context: PlayerPageContext,
    private val playback: PlayerPlayback,
) : PlayerPageComponents {

    @Composable
    override fun Element(type: String, modifier: Modifier) {
        val interactive by rememberInteractive()
        ElementContent(type, modifier.hostInputGate(interactive))
    }

    /** 开合进度逐帧变化，只在能否操作真正改变时重组各控件。 */
    @Composable
    private fun rememberInteractive(): State<Boolean> =
        remember(context) { derivedStateOf { context.transition.interactive } }

    @Composable
    private fun ElementContent(type: String, modifier: Modifier) {
        when (type) {
            PlayerPageComponentType.ARTWORK -> ArtworkElement(modifier)
            PlayerPageComponentType.TITLE -> TitleElement(modifier)
            PlayerPageComponentType.ARTIST -> ArtistElement(modifier)
            PlayerPageComponentType.CONTROLS -> ControlsElement(modifier)
            PlayerPageComponentType.CONTROL_SIDES -> ControlsElement(modifier, separatePlay = true)
            PlayerPageComponentType.PROGRESS -> ProgressElement(modifier)
            PlayerPageComponentType.TIME -> TimeElement(modifier)
            PlayerPageComponentType.LYRICS -> LyricsElement(modifier)
            PlayerPageComponentType.FAVORITE -> FavoriteElement(modifier)
            PlayerPageComponentType.QUEUE -> QueueElement(modifier)
            PlayerPageComponentType.MENU -> MenuElement(modifier)
            PlayerPageComponentType.SETTINGS -> SettingsElement(modifier)
            PlayerPageComponentType.PLAY_PAUSE -> PlayPauseElement(modifier)
            PlayerPageComponentType.QUALITY -> QualityElement(modifier)
            PlayerPageComponentType.AUDIO_INFO -> AudioInfoElement(modifier)
            PlayerPageComponentType.PREVIOUS -> SkipElement(modifier, next = false)
            PlayerPageComponentType.NEXT -> SkipElement(modifier, next = true)
            PlayerPageComponentType.PLAY_MODE -> PlayModeElement(modifier)
            // 未知类型保持空槽位占位，兼容更新版本音源包新增的组件名。
            else -> Box(modifier)
        }
    }

    /** 封面：沿用经典封面加载、占位渐变与切歌淡变，铺满调用方给定的槽位。 */
    @Composable
    private fun ArtworkElement(modifier: Modifier) {
        val style = LocalHostElementStyle.current
        val currentTrack by playback.collectPlaybackState { it.currentTrack }
        val item = LocalHostElementTrack.current
        val settled = currentTrack ?: PlayerWarmupTrack
        val visual by rememberPlayerVisualTrack(settled, playback.rapidTrackSwitch, playback.state)
        val track = item?.track ?: visual
        val shape = style.shape ?: if (style.circle) CircleShape else RoundedCornerShape((style.corner ?: 16f).dp)
        // 列表里的小封面只取缩略图，也不为它准备整页配色。
        if (item?.thumbnail == true) {
            RemoteArtwork(track.artworkUrl, track.artworkStart, track.artworkEnd, track.artworkMark, modifier, 14.sp, shape, maxSide = 256)
            return
        }
        val preview by rememberPlayerArtwork(track)
        // 开合途中按飞行的圆角裁，圆形封面才能和播放条的方形互相变过去；停稳后用自己的外形。
        val corner = LocalHostElementCorner.current.takeIf { LocalHostElementSelfClip.current }
        val stretch = LocalHostElementStretch.current.takeIf { corner != null }
        SizedPlayerCover(track, preview, modifier) { frame, measured ->
            ReadyArtworkCrossfade(
                frame = frame,
                durationMillis = 420,
                modifier = if (corner == null) measured else measured.graphicsLayer {
                    this.shape = corner()?.let { radius ->
                        val round = hostFlightRadius(radius, stretch?.invoke())
                        if (round.x == round.y) RoundedCornerShape(radius) else GenericShape { area, _ ->
                            addRoundRect(RoundRect(Rect(Offset.Zero, area), round)) }
                    } ?: (shape as? HostLiveShape)?.now() ?: shape
                    clip = true
                },
                modulateAlpha = true,
                autoMixDriven = item == null,
            ) { current ->
                val bitmap = current.bitmap
                if (bitmap != null && stretch != null) {
                    val image = remember(bitmap) { bitmap.asImageBitmap() }
                    // 共享飞行期间按屏幕实时显示框比例 Crop 绘制，避免非正方形槽位经 hostFlightFill 二次放大并在落地瞬间缩回。
                    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                        drawCoverBitmap(
                            image,
                            Rect(Offset.Zero, size),
                            destinationAspectRatio = hostFlightAspectRatio(size, stretch()),
                        )
                    }
                } else {
                    ArtworkBitmapOrPlaceholder(
                        bitmap = bitmap,
                        start = current.identity.start,
                        end = current.identity.end,
                        mark = current.identity.mark,
                        modifier = if (stretch == null) Modifier.fillMaxSize() else Modifier.fillMaxSize().graphicsLayer {
                            val fill = hostFlightFill(stretch())
                            scaleX = fill.x
                            scaleY = fill.y
                        },
                        markSize = 24.sp,
                        shape = if (corner == null) shape else RectangleShape,
                    )
                }
            }
        }
    }

    /** 歌名：复用经典 TrackTitle，保留主歌名裁剪、无障碍注音文本与跑马灯。 */
    @Composable
    private fun TitleElement(modifier: Modifier) {
        val settled by playback.collectPlaybackState { it.currentTrack }
        val visual = settled?.let { rememberPlayerVisualTrack(it, playback.rapidTrackSwitch, playback.state).value }
        val track = LocalHostElementTrack.current?.track ?: visual
        val style = LocalHostElementStyle.current
        val ink = style.color ?: LocalContentColor.current
        val textStyle = MusicOneTextStyles.playerTitle.styled(style)
        if (track == null) {
            Box(modifier, contentAlignment = Alignment.CenterStart) {
                Text("暂无歌曲", color = ink, style = textStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            return
        }
        if (style.vertical) {
            val raw = playerPrimaryTitle(track.title)
            val verticalText = raw.toCharArray().joinToString("\n")
            Box(modifier, contentAlignment = Alignment.TopCenter) {
                Text(
                    text = if (style.fontFamily == null) musicOneUiAnnotatedString(verticalText) else AnnotatedString(verticalText),
                    style = textStyle,
                    color = ink,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            return
        }
        val marqueeRunning = com.musicone.LocalPlayerMotion.current
            ?.let { com.musicone.playerTextMarqueeEnabled(it.phase, it.targetContentHandoff) } ?: true
        TrackTitle(
            track = track,
            modifier = modifier,
            style = textStyle,
            color = ink,
            annotated = style.fontFamily == null,
            marquee = style.marquee,
            marqueeRunning = marqueeRunning,
            badgeOnDark = ink.luminance() > .5f,
            showBadges = false,
            primaryTitleOnly = true,
            turnKey = LocalHostElementTurnKey.current,
            handWindow = LocalMscsLineWindow.current,
        )
    }

    /** 歌手：与经典播放页同源的主创作者文本、字号、次要墨色和双向文字处理。 */
    @Composable
    private fun ArtistElement(modifier: Modifier) {
        val settled by playback.collectPlaybackState { it.currentTrack }
        val visual = settled?.let { rememberPlayerVisualTrack(it, playback.rapidTrackSwitch, playback.state).value }
        val track = LocalHostElementTrack.current?.track ?: visual
        val style = LocalHostElementStyle.current
        val ink = style.color ?: LocalContentColor.current.copy(alpha = .62f)
        val artistText = track?.let { playerPrimaryArtists(it.artists) }?.takeIf { it.isNotBlank() } ?: "未知歌手"
        if (style.vertical) {
            val verticalText = artistText.toCharArray().joinToString("\n")
            Box(modifier, contentAlignment = Alignment.TopCenter) {
                Text(
                    text = if (style.fontFamily == null) musicOneUiAnnotatedString(verticalText) else AnnotatedString(verticalText),
                    style = MusicOneTextStyles.playerArtist.styled(style),
                    color = ink,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            return
        }
        val handWindow = LocalMscsLineWindow.current
        val marqueeRunning = com.musicone.LocalPlayerMotion.current
            ?.let { com.musicone.playerTextMarqueeEnabled(it.phase, it.targetContentHandoff) } ?: true
        val direction = if (isRtlStrongText(artistText)) LayoutDirection.Rtl else LocalLayoutDirection.current
        Box(modifier, contentAlignment = Alignment.CenterStart) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Text(
                    text = if (style.fontFamily == null) musicOneUiAnnotatedString(artistText) else AnnotatedString(artistText),
                    style = MusicOneTextStyles.playerArtist.styled(style).copy(textDirection = contentTextDirection(artistText)),
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (style.marquee) Modifier.softMarquee(running = marqueeRunning, text = artistText,
                        turnKey = LocalHostElementTurnKey.current, handWindow = handWindow)
                        else Modifier.mscsHandWindowClip(handWindow),
                )
            }
        }
    }

    /**
     * 经典播控行：上一首、播放暂停、下一首，槽位足够宽时再在右侧补上播放模式。
     * 两侧始终对称，播放键落在槽位正中，便于与独立 playPause 共享元素对齐；尺寸随槽位等比收缩。
     */
    @Composable
    private fun ControlsElement(modifier: Modifier, separatePlay: Boolean = false) {
        val mode by playback.collectPlaybackState {
            HostPlaybackModeState(it.shuffle, it.repeatMode, it.radioActive)
        }
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        val compactPreferences = ExperiencePreferences.options.compactPlayerControls
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val boundedHeight = maxHeight.value.isFinite() && maxHeight > 0.dp
            val base = playerControlsMetrics(compact = if (boundedHeight && maxHeight < 84.dp) true else compactPreferences)
            val wideWidth = base.sideButton * 2 + base.trackButton * 2 + base.playButton
            val narrowWidth = base.trackButton * 2 + base.playButton
            val wide = maxWidth.value.isFinite() && maxWidth >= wideWidth
            val totalWidth = if (wide) wideWidth else narrowWidth
            val fit = if (maxWidth.value.isFinite() && maxWidth > 0.dp && maxWidth < totalWidth) {
                maxWidth / totalWidth
            } else 1f
            val side = base.sideButton * fit
            val track = base.trackButton * fit
            val play = base.playButton * fit
            val trackIcon = style.icon(base.trackIcon) * fit
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 宽槽位左侧留出与右侧播放模式按钮等宽的占位，让播放键保持居中。
                if (wide) Spacer(Modifier.size(side))
                HostTurnElement("previous") {
                    HostButtonInk(style) {
                        PlaybackControlButton(
                            onClick = { if (interactive) context.actions.previous() },
                            modifier = Modifier.size(track).hostButtonPlate(style),
                            horizontalMotion = (-7 * fit).dp,
                        ) { Icon(PlayerControlIcons.FastRewind, "上一首", Modifier.size(trackIcon)) }
                    }
                }
                if (separatePlay) Spacer(Modifier.size(play))
                else HostTurnElement(HOST_PLAY_TURN_KEY) { PlayPauseButton(Modifier.size(play)) }
                HostTurnElement("next") {
                    HostButtonInk(style) {
                        PlaybackControlButton(
                            onClick = { if (interactive) context.actions.next() },
                            modifier = Modifier.size(track).hostButtonPlate(style),
                            horizontalMotion = (7 * fit).dp,
                        ) { Icon(PlayerControlIcons.FastForward, "下一首", Modifier.size(trackIcon)) }
                    }
                }
                if (wide) HostTurnElement("mode") {
                    HostButtonInk(style) {
                        PlaybackModeButton(
                            mode = playerPlaybackMode(mode.shuffle, mode.repeatMode),
                            onClick = { if (interactive) context.actions.cyclePlaybackMode() },
                            modifier = Modifier.size(side).hostButtonPlate(style),
                            enabled = !mode.radioActive,
                            // 模式图标按经典比例跟随上一首、下一首的图标大小。
                            iconSize = 25.dp * (trackIcon / base.trackIcon),
                        )
                    }
                }
            }
        }
    }

    /** 单独的上一首或下一首，与播控行里的同一个按钮。 */
    @Composable
    private fun SkipElement(modifier: Modifier, next: Boolean) {
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        HostButtonInk(style) {
            PlaybackControlButton(
                onClick = { if (interactive) { if (next) context.actions.next() else context.actions.previous() } },
                modifier = modifier.hostButtonPlate(style),
                horizontalMotion = if (next) 7.dp else (-7).dp,
            ) {
                HostIcon(style, Modifier.size(style.icon(playerControlsMetrics().trackIcon))) {
                    Icon(if (next) PlayerControlIcons.FastForward else PlayerControlIcons.FastRewind,
                        if (next) "下一首" else "上一首", it)
                }
            }
        }
    }

    /** 单独的播放模式按钮。 */
    @Composable
    private fun PlayModeElement(modifier: Modifier) {
        val mode by playback.collectPlaybackState {
            HostPlaybackModeState(it.shuffle, it.repeatMode, it.radioActive)
        }
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        val icons = style.icons
        HostButtonInk(style) {
            PlaybackModeButton(
                mode = playerPlaybackMode(mode.shuffle, mode.repeatMode),
                onClick = { if (interactive) context.actions.cyclePlaybackMode() },
                modifier = modifier.hostButtonPlate(style),
                enabled = !mode.radioActive,
                iconSize = style.icon(25.dp),
                icon = if (icons == null) null else ({ mode, size -> PlayModeIcon(style, mode, size) }),
            )
        }
    }

    @Composable
    private fun PlayModeIcon(style: HostElementStyle, mode: PlayerPlaybackMode, modifier: Modifier) {
        val (slot, default) = when (mode) {
            PlayerPlaybackMode.LIST -> HostIconSlot.NORMAL to Icons.Default.Repeat
            PlayerPlaybackMode.SHUFFLE -> HostIconSlot.SHUFFLE to Icons.Default.Shuffle
            PlayerPlaybackMode.SINGLE -> HostIconSlot.REPEAT_ONE to Icons.Default.RepeatOne
        }
        HostIcon(style, modifier, slot) { Icon(default, null, it) }
    }

    /** 进度条与拖动：复用经典 PlayerProgressTimeline 的拖拽、预览与等待歌词衔接逻辑，只保留滑轨本身。 */
    @Composable
    private fun ProgressElement(modifier: Modifier) {
        val style = LocalHostElementStyle.current
        Box(modifier, contentAlignment = Alignment.Center) {
            // 经典紧凑底栏模式会隐藏时间文字并把滑轨下移 27dp，这里反向平移抵消，让滑轨在槽位内居中。
            PlayerProgressTimeline(
                viewModel = playback,
                motion = LocalHostElementMotion.current,
                modifier = Modifier.fillMaxWidth().offset(y = (-27).dp),
                compactBottomTrack = true,
                trackStyle = PlayerTrackStyle(
                    thickness = (style.thickness ?: 5f).dp,
                    color = style.color,
                    trackColor = style.trackColor,
                    thumb = style.icons?.of(HostIconSlot.THUMB),
                    thumbSize = style.icons?.thumbSize ?: 16.dp,
                    liveColor = style.liveColor,
                    liveTrackColor = style.liveTrackColor,
                    liveThickness = style.liveThickness,
                    liveThumbSize = style.liveThumbSize,
                    overscroll = style.overscroll,
                ),
            )
        }
    }

    /** 时间文字：与经典横屏端点一致的已播与剩余时长，使用同一时间线快照和格式化函数。 */
    @Composable
    private fun TimeElement(modifier: Modifier) {
        val timeline by rememberPlayerTimelineSnapshot(playback)
        // 拖进度时显示手指所在的时间。
        val scrub by playback.seekPreview.position.collectAsStateWithLifecycle()
        val position = scrub ?: timeline.positionMs
        val style = LocalHostElementStyle.current
        val ink = style.color ?: LocalContentColor.current.copy(alpha = .48f)
        val size = (style.fontSize ?: 11f).sp
        val weight = style.fontWeight?.let(::FontWeight)
        val timeText = LocalTextStyle.current.let { if (style.textShadow == null) it else it.copy(shadow = style.textShadow) }
        Row(
            modifier = modifier,
            // 默认分列两端，指定对齐时两段时间靠在一起。
            horizontalArrangement = when (style.align) {
                null -> Arrangement.SpaceBetween
                HostElementAlign.LEFT -> Arrangement.spacedBy(8.dp, Alignment.Start)
                HostElementAlign.CENTER -> Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                HostElementAlign.RIGHT -> Arrangement.spacedBy(8.dp, Alignment.End)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HostTurnElement("elapsed") {
                Text(formatDuration(position), color = ink, fontSize = size, fontWeight = weight,
                    fontFamily = style.fontFamily, maxLines = 1, softWrap = false, style = timeText)
            }
            HostTurnElement("remaining") {
                Text("−" + formatDuration((timeline.durationMs - position).coerceAtLeast(0L)),
                    color = ink, fontSize = size, fontWeight = weight, fontFamily = style.fontFamily,
                    maxLines = 1, softWrap = false, style = timeText)
            }
        }
    }

    /** 歌词：完全走宿主现有 SDK 歌词组件，保留时间轴、滚动与逐字动画。 */
    @Composable
    private fun LyricsElement(modifier: Modifier) {
        val style = LocalHostElementStyle.current
        val density = LocalDensity.current
        val mode = LocalPlayerLayoutSpec.current.mode
        // 外层整块转屏时用外层登记的键，否则就是这里自己的。
        val turnKey = LocalHostLyricsTurnKey.current ?: LocalHostElementTurnKey.current
        val turn = LocalPhonePlayerTurn.current
        val motion = remember(turn, turnKey) { if (turn == null || turnKey == null) null else HostLyricsTurnMotion(turn, turnKey) }
        Box(modifier) {
            // 转屏时以正在唱的那句为轴飞行，列表内部仍按普通布局重排，不接入经典歌词的转向准备流程。
            HostTurnElement(null, scaleContent = false,
                pivotForSize = { hostLyricsPivot(it, density, mode, style.lyrics) }) {
                CompositionLocalProvider(LocalPhonePlayerTurn provides null,
                    LocalLyricStyleOverride provides style.lyrics,
                    LocalLyricDefaultWeight provides FontWeight.Medium,
                    LocalContentColor provides (style.color ?: LocalContentColor.current)) {
                    HostLyricsTurnFrame(pivot = { hostLyricsPivot(it, density, mode, style.lyrics) }, motion) {
                        context.Lyrics(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    /** 收藏：复用经典红心按钮与长按加入歌单入口，状态和切换仍走宿主 SDK。 */
    @Composable
    private fun FavoriteElement(modifier: Modifier) {
        val track = playback.collectPlaybackState { it.currentTrack }.value
        val favoriteState = remember(context) { derivedStateOf { context.favorite } }
        val favorite = favoriteState.value
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        if (track == null) {
            Box(modifier)
            return
        }
        HostButtonInk(style) {
            PlayerFavoriteButton(
                track = track,
                favorite = favorite,
                onClick = { if (interactive) context.actions.toggleFavorite() },
                modifier = modifier.hostButtonPlate(style),
                iconSize = style.icon(27.dp),
                activeColor = style.activeColor ?: PlayerFavoriteColor,
                icon = if (style.icons == null) null else ({ on, size ->
                    HostIcon(style, size, if (on) HostIconSlot.ACTIVE else HostIconSlot.NORMAL) {
                        Icon(if (on) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (on) "取消收藏" else "收藏", it,
                            tint = if (on) style.activeColor ?: PlayerFavoriteColor else LocalContentColor.current)
                    }
                }),
            )
        }
    }

    /** 队列入口：沿用宿主的经典队列图标样式，点击走现有 SDK 打开完整队列。 */
    @Composable
    private fun QueueElement(modifier: Modifier) {
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        HostButtonInk(style) {
            HostIconButton(
                onClick = { if (interactive) context.actions.openQueue() },
                modifier = modifier.hostButtonPlate(style),
            ) { HostIcon(style, Modifier.size(style.icon(28.dp))) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "播放列表", it) } }
        }
    }

    /** 关联菜单入口：复用经典更多图标，锚点换算到播放页坐标后交由现有 SDK 菜单动作打开。 */
    @Composable
    private fun MenuElement(modifier: Modifier) {
        val track = playback.collectPlaybackState { it.currentTrack }.value
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        // 独立包的组合树没有宿主菜单局部变量，最终可用性由桥接动作确认。
        val available = track != null && playerTrackMenuEnabled(track, false)
        var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
        val toPage = rememberPageRectMapper()
        HostButtonInk(style) { HostIconButton(
            onClick = {
                if (!interactive || !available) return@HostIconButton
                val current = coordinates?.takeIf { it.isAttached } ?: return@HostIconButton
                val rect = toPage(current)
                if (rect.width > 0f && rect.height > 0f) {
                    context.actions.trackMenuOrNull()?.openTrackMenu(
                        rect.left, rect.top, rect.right, rect.bottom, false,
                    )
                }
            },
            enabled = available,
            modifier = modifier.hostButtonPlate(style).onGloballyPositioned { coordinates = it },
        ) {
            HostIcon(style, Modifier.size(style.icon(24.dp))) { Icon(Icons.Default.MoreHoriz, "更多", it) }
        } }
    }

    /** 设置入口：当前播放器声明了设置页才可用，点击走宿主 SDK 的设置打开动作。 */
    @Composable
    private fun SettingsElement(modifier: Modifier) {
        val settings = context.settingsAccessOrNull()
        val interactive by rememberInteractive()
        val style = LocalHostElementStyle.current
        if (settings == null || !settings.hasSettings) {
            Box(modifier)
            return
        }
        HostButtonInk(style) {
            HostIconButton(
                onClick = { if (interactive) settings.openSettings() },
                modifier = modifier.hostButtonPlate(style),
            ) { HostIcon(style, Modifier.size(style.icon(24.dp))) { Icon(Icons.Default.Settings, "播放器设置", it) } }
        }
    }

    /** 独立播放暂停键：复用经典圆形播控与播放/暂停切换动画。 */
    @Composable
    private fun PlayPauseElement(modifier: Modifier) {
        HostButtonInk(LocalHostElementStyle.current) { PlayPauseButton(modifier) }
    }

    /** 播放键图标按槽位边长等比缩放，保持与经典播放键相同的图标/按钮比例。 */
    @Composable
    private fun PlayPauseButton(modifier: Modifier, iconSize: Dp = playerControlsMetrics().playIcon) {
        val isPlaying by playback.collectPlaybackState { it.isPlaying }
        val interactive by rememberInteractive()
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val side = if (constraints.hasFixedWidth && constraints.hasFixedHeight) {
                minOf(maxWidth, maxHeight).takeIf { it > 0.dp }
            } else null
            val resolvedIcon = side?.let { it * .78f } ?: iconSize
            PlaybackControlButton(
                onClick = { if (interactive) context.actions.togglePlay() },
                modifier = if (side != null) Modifier.size(side) else Modifier,
            ) {
                PlaybackStateIcon(isPlaying, Modifier.size(resolvedIcon))
            }
        }
    }

    /** 音质入口：复用经典 AudioQualityButton 与音质菜单状态机，菜单行沿用宿主的标签与说明文案。 */
    @Composable
    private fun QualityElement(modifier: Modifier) {
        QualityControl(modifier)
    }

    @Composable
    private fun QualityControl(modifier: Modifier) {
        val quality by playback.collectPlaybackState {
            HostQualityState(it.currentTrack, it.activeQuality, it.availableQualities, it.qualityLoading,
                it.qualityChanging, it.qualityTarget, it.qualityError)
        }
        val track = quality.track
        val interactive by rememberInteractive()
        val hosted = LocalSourcePlayerQualityMenu.current
        val menu = hosted ?: remember { PlayerQualityMenuState() }
        val style = LocalHostElementStyle.current
        Box(modifier.hostButtonPlate(style), contentAlignment = Alignment.Center) {
            if (track != null) {
                HostButtonInk(style) {
                CompositionLocalProvider(LocalPlayerQualityMenu provides menu.takeIf { interactive }) {
                    AudioQualityButton(
                        trackId = track.id,
                        source = track.source,
                        current = quality.activeQuality,
                        onSelect = { quality ->
                            context.actions.selectQuality(quality.qualityId)
                            menu.dismiss()
                        },
                        labelStyle = TextStyle(fontSize = (style.fontSize ?: 10f).sp, fontFamily = style.fontFamily,
                            fontWeight = style.fontWeight?.let(::FontWeight) ?: FontWeight.Medium, shadow = style.textShadow),
                    )
                }
                }
                if (hosted == null) QualityMenu(menu, quality, track, interactive)
            }
        }
    }

    @Composable
    private fun QualityMenu(menu: PlayerQualityMenuState, player: HostQualityState, track: MusicTrack, interactive: Boolean) {
        val actualAudio by PlaybackAudioInfo.current.collectAsState()
        val dolby = DolbyPlaybackPolicy.eligibility
        LaunchedEffect(menu.expanded, track.id, track.source, dolby.allowed) {
            if (menu.expanded && track.source != MusicSource.LOCAL) playback.ensureQualityOptions()
        }
        LaunchedEffect(track.id) {
            if (menu.expanded && menu.trackId != track.id) menu.dismiss()
        }
        val resolved = visiblePlayerQualities(player.availableQualities)
        var retained by remember(track.id) { mutableStateOf(listOfNotNull(player.activeQuality)) }
        if (resolved.isNotEmpty()) retained = resolved
        val qualities = resolved.ifEmpty {
            if (player.qualityLoading || player.qualityError != null) retained else emptyList()
        }
        val rows = (if (qualities.any { it.isCustom }) qualities else PLAYER_AUDIO_QUALITIES)
            .filter { it in qualities && track.source != MusicSource.LOCAL }
        DropdownMenu(
            expanded = menu.expanded,
            onDismissRequest = menu::dismiss,
            shape = RoundedCornerShape(24.dp),
            containerColor = Color(0xFF192321),
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, Color.White.copy(alpha = .18f)),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    if (track.source == MusicSource.LOCAL) "本地音频规格" else "选择音质",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
                player.qualityError?.let { error ->
                    Text(
                        "查询或切换失败：$error",
                        color = Color(0xFFFFB4AB),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 8.dp).clickable(enabled = interactive) {
                            if (interactive) context.actions.refreshQualities()
                        },
                    )
                }
                if (track.source == MusicSource.LOCAL) {
                    Text(
                        actualAudio?.takeIf { it.first == track.previewUrl }?.second
                            ?: "播放后显示解码器报告的实际参数",
                        color = Color.White.copy(alpha = .8f),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                rows.forEach { quality ->
                    val selected = quality == player.activeQuality
                    val status = when {
                        quality.capabilityQuality == AudioQuality.DOLBY && !dolby.allowed ->
                            dolby.unavailableReason.orEmpty()
                        player.qualityChanging && player.qualityTarget == quality -> "正在切换…"
                        selected -> {
                            val actual = actualAudio?.takeIf { it.first == track.previewUrl }?.second
                            if (!actual.isNullOrBlank()) actual
                            else if (quality.isCustom) quality.displayDescription()
                            else track.source.playerPresentation?.pendingAudioDescription ?: quality.displayDescription()
                        }
                        else -> quality.displayDescription()
                    }
                    HostQualityMenuRow(
                        quality = quality,
                        source = track.source,
                        selected = selected,
                        enabled = interactive && !player.qualityChanging && quality in resolved &&
                            DolbyPlaybackPolicy.permits(quality),
                        status = status,
                    ) { menu.select(quality) }
                }
            }
        }
    }

    @Composable
    private fun HostQualityMenuRow(quality: AudioQuality, source: MusicSource, selected: Boolean, enabled: Boolean,
        status: String, onClick: () -> Unit) {
        val alpha = if (enabled) 1f else .38f
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .background(if (selected) Color.White.copy(alpha = .14f) else Color.Transparent,
                    RoundedCornerShape(16.dp))
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    quality.displayLabel(source),
                    color = Color.White.copy(alpha = alpha),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status,
                    color = Color.White.copy(alpha = alpha * .6f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.size(24.dp).background(
                    if (selected) Color(0xFF31D6A0) else Color.White.copy(alpha = .08f),
                    CircleShape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Color(0xFF0E3026))
            }
        }
    }

    /** 音频信息：与宿主音质菜单同源的解码规格与实际输出链路描述，压成一行适配紧凑槽位。 */
    @Composable
    private fun AudioInfoElement(modifier: Modifier) {
        val access = context.audioInfoAccessOrNull()
        if (access == null) {
            Box(modifier)
            return
        }
        val info = access.audioInfo
        val style = LocalHostElementStyle.current
        val ink = style.color ?: LocalContentColor.current.copy(alpha = .66f)
        val text = when {
            info == null -> "音频规格待解码"
            info.summary.isNotBlank() && !info.output.isNullOrBlank() -> "${info.summary} · ${info.output}"
            info.summary.isNotBlank() -> info.summary
            else -> listOfNotNull(
                info.codec?.takeIf { it.isNotBlank() },
                info.sampleRate.takeIf { it > 0 }?.let { "${it}Hz" },
                info.bitDepth.takeIf { it > 0 }?.let { "${it}bit" },
                info.bitrate.takeIf { it > 0 }?.let { "${it}kbps" },
                info.output?.takeIf { it.isNotBlank() },
            ).joinToString(" · ").ifBlank { "音频规格未知" }
        }
        Box(modifier, contentAlignment = Alignment.CenterStart) {
            Text(
                text = text,
                color = ink,
                style = MaterialTheme.typography.labelSmall.styled(style),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    /**
     * 关联菜单锚点需要页面坐标（Player 根布局左上角原点、px）。
     * 隔离 ComposeView 里的音源包页面局部根即页面根，boundsInRoot 已是页面坐标；
     * MSCS 布局直接渲染在宿主组合中，根坐标包含状态栏避让和手机横屏旋转，需要换算回页面坐标。
     */
    @Composable
    internal fun rememberPageRectMapper(): (LayoutCoordinates) -> Rect {
        val rotation = LocalPhonePlayerRotation.current
        val motionRootOffset = LocalMotionRootOffset.current
        val barInsets = playerStableStatusBarInsets()
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val rootView = LocalView.current.rootView
        val left = barInsets.getLeft(density, layoutDirection).toFloat()
        val top = barInsets.getTop(density).toFloat()
        val right = barInsets.getRight(density, layoutDirection).toFloat()
        val bottom = barInsets.getBottom(density).toFloat()
        return remember(rotation, motionRootOffset, left, top, right, bottom, rootView) {
            { coordinates: LayoutCoordinates ->
                val root = coordinates.findRootCoordinates()
                val bounds = coordinates.boundsInRoot()
                val windowWidth = rootView.width
                val windowHeight = rootView.height
                val rootIsWindow = windowWidth <= 0 || windowHeight <= 0 ||
                    (root.size.width == windowWidth && root.size.height == windowHeight)
                val isolated = motionRootOffset != Offset.Zero || !rootIsWindow
                if (isolated) bounds
                else {
                    val width = root.size.width - left - right
                    val height = root.size.height - top - bottom
                    fun map(x: Float, y: Float): Offset {
                        val rx = x - left
                        val ry = y - top
                        return when {
                            rotation > 0 -> Offset(ry, width - rx)
                            rotation < 0 -> Offset(height - ry, rx)
                            else -> Offset(rx, ry)
                        }
                    }
                    val points = listOf(
                        map(bounds.left, bounds.top),
                        map(bounds.right, bounds.top),
                        map(bounds.left, bounds.bottom),
                        map(bounds.right, bounds.bottom),
                    )
                    Rect(points.minOf { it.x }, points.minOf { it.y },
                        points.maxOf { it.x }, points.maxOf { it.y })
                }
            }
        }
    }
}
