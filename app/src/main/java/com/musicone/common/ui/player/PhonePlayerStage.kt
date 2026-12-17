package com.musicone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToInt

@Composable
internal fun PhonePlayerStage(state: MusicOneUiState, track: MusicTrack, visualTrack: MusicTrack, motion: PageMotion,
    lyrics: Boolean, controlsBottomInset: Dp, controlsHeightPx: () -> Float,
    controlsHiddenProgress: () -> Float, viewModel: MusicPlaybackRuntime,
    contentActivated: Boolean,
    onLyricsDismiss: () -> Unit, contentHorizontalPadding: Dp, modifier: Modifier,
    onLyricsMotion: (PhoneLyricsMotion) -> Unit = {}) {
    val favorites = LocalMusicFavorites.current
    val actionTrack = playerVisualActionTrack(track, visualTrack)
    val ink = LocalContentColor.current
    val spec = LocalPlayerLayoutSpec.current
    val playerVisible = LocalPlayerVisible.current
    val prewarming = LocalPlayerPrewarming.current
    val navigationExtension = playerButtonNavigationBottomExtension()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val topWindowInset = playerStableStatusBarInsets().getTop(density)
    val lyricHeader = phoneLyricsHeaderHeight(spec.lyricCoverSize.value).dp
    val lyricTopExtension = with(density) { (lyricHeader + PHONE_PLAYER_TOP_PADDING).roundToPx() } + topWindowInset
    val topGlass = with(density) { phoneLyricsTopGlass(lyricHeader.toPx(),
        lyricTopExtension.toFloat(), 10.dp.toPx() + spec.lyricCoverSize.toPx(),
        PHONE_LYRICS_TOP_GLASS_LIMIT.toPx(), 8.dp.toPx()) }
    val readingBounds = LyricReadingBounds(topGlass.clearStart,
        navigationExtension + controlsHeightPx() + with(density) { PLAYER_CONTROLS_WIDENED_BLUR_HEIGHT.toPx() })
    val residentLyrics = LocalPlayerResourcePreparationAllowed.current
    val phoneTurn = LocalPhonePlayerTurn.current
    val readingAnchor = LocalPhonePlayerPresentation.current?.lyricsAnchor
    val lyricsSurface = LocalPhoneLyricsSurface.current
    val lyricExitAlignment = remember(lyrics, residentLyrics) {
        if (lyrics || residentLyrics) null else CompletableDeferred<Unit>()
    }
    val residentStandby = LocalPlayerLyricsContent.current?.residentStandby
    val lyricsMotion = rememberPhoneLyricsMotion(lyrics, lyricExitAlignment, playerVisible,
        prepareOpening = !residentLyrics || phoneTurn != null,
        directOpening = {
            // 歌词还在加载时没有可对齐的窗口，不能空等准备超时。
            state.lyricLoadState == LyricLoadState.LOADING && track.lyrics.isEmpty() ||
                residentLyrics && phoneTurn != null && !phoneTurn.isTurning && !phoneTurn.preparing &&
                residentStandby?.ready(phoneTurn.generation) == true
        })
    val lyricsMoving by remember(motion, lyricsMotion) { derivedStateOf {
        val progress = lyricsMotion.lyricsProgress
        val header = lyricsMotion.headerProgress
        motion.moving || motion.phase == MotionPhase.PREPARING || lyricsMotion.dragging ||
            progress > 0f && progress < 1f || header > 0f && header < 1f
    } }
    val drawingAtRest = remember(lyricsMotion, playerVisible, lyrics, prewarming) {
        derivedStateOf { prewarming || phoneLyricsStandby(playerVisible, lyrics, lyricsMotion.lyricsProgress,
            lyricsMotion.headerProgress, lyricsMotion.dragging) }
    }
    val drawAtRest by drawingAtRest
    val residency = rememberLyricResidency(residentLyrics,
        playerVisible && motion.phase == MotionPhase.SHOWN && motion.wantsOpen && state.playerExpanded,
        drawAtRest || !playerVisible, continuousAllowed = phoneTurn?.isTurning != true)
    val latestDrawingAtRest by rememberUpdatedState(drawingAtRest)
    // 绘制阶段统一读取待命状态，保证歌词位置、遮罩和边界裁剪拿到同一份偏移。
    val boundaryWindow = remember(lyricsMotion, lyricTopExtension) {
        LyricBoundaryWindow(lyricTopExtension.toFloat(),
            offset = { if (latestDrawingAtRest.value) 0f else lyricsMotion.windowOffsetPx },
            velocity = { if (latestDrawingAtRest.value) 0f else lyricsMotion.windowVelocityPxPerSecond })
    }
    val recordWindowLayout = remember(lyricsMotion, density, spec.mode) {
        LyricSpatialLayoutRecorder(lyricsMotion.spatialTravel, density, spec.mode)::record
    }
    SideEffect { onLyricsMotion(lyricsMotion) }
    val touchRegion = remember { PhoneLyricsTouchRegion() }
    val textWindow = remember(lyricsMotion) { PhonePlayerTextWindow { lyricsMotion.headerProgress } }
    val playerTouchRegions = LocalPlayerTouchRegions.current
    DisposableEffect(playerTouchRegions) {
        onDispose { playerTouchRegions?.lyricsGestureBounds = Rect.Zero }
    }
    val textMarquee = playerTextMarqueeEnabled(motion.phase, motion.targetContentHandoff)
    val playingScale = rememberPlayerCoverScale(state.isPlaying, motion)
    val presentation = rememberPhonePlayerStagePresentation(lyricsMotion, lyrics, playerVisible, actionTrack.source)
    // 一旦开始展开/收起，清掉关闭态的直开标记，下次重新关上后再重新确认。
    SideEffect { if (presentation.intermediate || presentation.fullyOpen) residentStandby?.clearDrawn() }
    val headerFollow = remember(motion) { PlayerFlightHeaderFollow() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val ownedTargets = remember(motion) { mutableMapOf<String, MotionAnchor>() }
    DisposableEffect(motion) {
        onDispose { ownedTargets.forEach { (key, anchor) ->
            if (motion.targets[key] === anchor) motion.targets.remove(key)
        } }
    }
    fun shared(key: String, text: Boolean = false) = if (text) {
        Modifier.playerTextHandoffCapture(motion, key, visualTrack)
    } else Modifier.graphicsLayer {
        alpha = if (motion.moving && motion.sourceSnapshot[key] != null && motion.targetSnapshot[key] != null) 0f else 1f
    }
    val informationMenuEnabled = presentation.informationMenu
    fun lyricsPivot(size: Size): Offset {
        val inset = with(density) { contentHorizontalPadding.roundToPx() }
        val contentWidth = (size.width - inset * 2f).coerceAtLeast(1f)
        readingAnchor?.fraction(size,
            IntSize(contentWidth.roundToInt(), (size.height + lyricTopExtension + navigationExtension).roundToInt()),
            Offset(inset.toFloat(), -lyricTopExtension.toFloat()))?.let { return it }
        val row = lyricTypographyForWidth(spec.mode, contentWidth / density.density).estimatedRowHeightDp
        val focus = with(density) {
            (lyricReadingAnchorDp((size.height + lyricTopExtension + navigationExtension) / density.density,
                readingBounds, density, row) + row / 2f).dp.toPx() - lyricTopExtension
        }
        return Offset(0f, (focus / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f))
    }
    // 封面、标题、红心和歌词始终复用同一批节点，切换歌词页只在布局放置阶段改位置和缩放。
    Layout(modifier = modifier.onGloballyPositioned {
        origin = it.positionInRoot()
        playerTouchRegions?.lyricsGestureBounds = if (lyrics || lyricsMotion.lyricsProgress > .0005f)
            touchRegion.closing.translate(origin) else Rect.Zero
    }
        .phoneLyricsSurfaceStageGesture(lyricsSurface, lyricsMotion, touchRegion, contentActivated && motion.phase == MotionPhase.SHOWN,
            lyrics, { target -> if (target != lyrics) onLyricsDismiss() }), content = {
        PhoneTurnElement("cover", cornerRadius = {
            with(density) { phoneArtworkCorner(lyricsMotion.headerProgress).dp.toPx() }
        }) {
        PhoneStageArtwork(visualTrack, motion, lyricsMotion,
            shared("cover").clickable(enabled = lyrics, onClickLabel = "收起歌词", onClick = onLyricsDismiss),
        )
        }
        PhoneTurnElement("title", uniformScale = true) {
        TrackTitle(visualTrack, modifier = shared("title", text = true).phonePortraitInformationAnchor("title")
            .onlineLyricOffset(actionTrack, presentation.fullyOpen),
            style = MusicOneTextStyles.playerTitle.copy(fontSize = spec.titleSize),
            color = ink, marquee = true, marqueeRunning = textMarquee,
            badgeOnDark = ink.luminance() > .5f, showBadges = false, primaryTitleOnly = true, turnKey = "title",
            handWindow = textWindow.visible)
        }
        PhoneTurnElement("artist", uniformScale = true) {
        val artistText = playerPrimaryArtists(visualTrack.artists)
        val artistDirection = if (isRtlStrongText(artistText)) androidx.compose.ui.unit.LayoutDirection.Rtl
            else androidx.compose.ui.platform.LocalLayoutDirection.current
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides artistDirection) {
            Text(musicOneUiAnnotatedString(artistText),
                style = MusicOneTextStyles.playerArtist.copy(fontSize = spec.artistSize, textDirection = contentTextDirection(artistText)),
                color = ink.copy(alpha = .62f), maxLines = 1,
                modifier = shared("subtitle", text = true).phonePortraitInformationAnchor("artist")
                    .softMarquee(textMarquee, artistText, "artist", textWindow.visible))
        }
        }
        PhoneTurnElement("favorite") {
        PlayerFavoriteButton(actionTrack, visualTrack.id in favorites.state.ids, { favorites.toggle(actionTrack) },
            Modifier.playerDetailReveal(motion).phonePortraitInformationAnchor("favorite"))
        }
        if (contentActivated) {
            PhoneLyricsSlot(PhoneLyricsSlot(PhoneLyricsViewport(
                top = lyricTopExtension, bottom = navigationExtension, horizontalPadding = contentHorizontalPadding,
                controlsHeight = controlsHeightPx, controlsHidden = controlsHiddenProgress,
                reveal = { lyricsMotion.lyricsProgress }, windowOffset = boundaryWindow.offset,
                protection = { lyricsMotion.spatialTravel.blurProtection }, glass = topGlass, residency = residency),
                pivot = ::lyricsPivot, hidden = { !lyrics && lyricsMotion.lyricsProgress <= 0f },
                offset = { Offset(0f, boundaryWindow.offset()) },
                velocity = { Offset(0f, boundaryWindow.velocity()) })) {
            CompositionLocalProvider(LocalPlayerLyricsMoving provides lyricsMoving) {
            PlayerSyncedLyrics(
                track,
                state.lyricLoadState,
                viewModel,
                Modifier.then(if (lyrics) Modifier else Modifier.clearAndSetSemantics { }),
                active = presentation.lyricsActive,
                followPlayback = playerVisible && lyrics && !lyricsMotion.dragging,
                animateTrackChange = playerVisible && !lyricsMotion.dragging,
                // 手势正在拉开歌词时 lyrics 状态还没切过去，此时不要传入关闭对齐请求挡路。
                exitAlignment = if (lyricsMotion.dragging && !lyrics) null else lyricExitAlignment,
                openingAlignment = lyricsMotion.openingAlignment,
                prepareWhileHidden = drawAtRest && !residentLyrics,
                revealTopLineBeforeEntrance = !residentLyrics,
                limitTransitionHistory = !residentLyrics,
                residency = residency,
                topExtensionPx = lyricTopExtension,
                topBufferPx = lyricTopExtension,
                readingBounds = readingBounds,
                boundaryWindow = boundaryWindow,
                exitProgress = { 1f - lyricsMotion.lyricsProgress },
                entranceProgress = { lyricsMotion.entranceProgress },
                intermediateSeek = presentation.intermediate,
                lyricsGestureHeld = lyricsMotion.dragging,
                closingLyricsDrag = lyricsMotion.draggingTowardClose,
                heldTrackChange = presentation.heldTrackChange,
                trackTransitionDirection = state.trackTransitionDirection,
                onWindowLayout = recordWindowLayout,
            )
            }
            }
        } else {
            Box(Modifier.fillMaxSize())
        }
        // 封面页整个歌曲信息区都可以点开菜单；切到歌词页后取消整块点击，只保留点歌名调偏移。
        Box(Modifier.playerRelatedInformation(actionTrack, informationMenuEnabled))
    }) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val contentInset = contentHorizontalPadding.roundToPx().coerceAtLeast(0)
        val contentWidth = (width - contentInset * 2).coerceAtLeast(1)
        val coverContentHeight = (height - controlsBottomInset.roundToPx()).coerceAtLeast(1)
        val header = phoneLyricsHeaderHeight(spec.lyricCoverSize.value).dp.roundToPx()
        lyricsMotion.dragTravelPx = phoneLyricsWindowTravel(height, header, lyricTopExtension, lyricTopExtension)
        lyricsMotion.controlsSpacePx = controlsBottomInset.toPx().coerceAtLeast(0f) + PLAYER_CONTROLS_BLUR_FADE_HEIGHT.toPx()
        val infoHeight = 70.dp.roundToPx()
        val targetWidth = (contentWidth * spec.coverWidthFraction).roundToInt()
        val coverSide = minOf(targetWidth, (coverContentHeight - infoHeight - 24.dp.roundToPx()).coerceAtLeast(1), spec.coverMax.roundToPx())
        val compactSide = spec.lyricCoverSize.toPx()
        val textX = contentInset + spec.lyricCoverSize.toPx() + 14.dp.toPx()
        val heartSize = 48.dp.roundToPx()
        val textEndGap = 8.dp.roundToPx()
        // 红心图形右缘与封面右缘对齐，按钮自带的留白伸到页边距里。
        val heartShift = PLAYER_FAVORITE_EDGE_INSET.roundToPx()
        val headerTextWidth = (width - contentInset - textX.roundToInt() - heartSize - textEndGap).coerceAtLeast(1)
        val coverTextWidth = maxOf(contentWidth - heartSize + heartShift - textEndGap, headerTextWidth)
        val textWidth = textWindow.measure(coverTextWidth, headerTextWidth)
        val cover = children[0].measure(Constraints.fixed(coverSide, coverSide))
        val title = children[1].measure(Constraints(maxWidth = textWidth))
        val artist = children[2].measure(Constraints(maxWidth = textWidth))
        val information = children[5].measure(Constraints.fixed(
            (contentWidth - heartSize - textEndGap).coerceAtLeast(1),
            maxOf(infoHeight, title.height + artist.height)))
        val heart = children[3].measure(Constraints.fixed(heartSize, heartSize))
        val lines = children[4].measure(Constraints.fixed(width,
            (height - header + lyricTopExtension).coerceAtLeast(1)))
        layout(width, height) {
            val p = lyricsMotion.headerProgress
            val side = motionLerp(coverSide * playingScale.value, compactSide, p)
            val coverX = motionLerp(contentInset + (contentWidth - side) / 2f, contentInset.toFloat(), p)
            val coverY = motionLerp((coverContentHeight - infoHeight - side) / 2f, 10.dp.toPx(), p)
            val titleX = motionLerp(contentInset.toFloat(), textX, p)
            val titleY = motionLerp((coverContentHeight - infoHeight + 8.dp.roundToPx()).toFloat(), 15.dp.toPx(), p)
            val informationGeometry = phonePlayerInformationGeometry(title.height, p, density)
            val textScale = informationGeometry.textScale
            val artistY = titleY + informationGeometry.artistTop
            // 封面页的留白也可上滑；整个歌词页眉可下划收起，正文继续交给列表滚动。
            touchRegion.opening = Rect(0f, 0f, width.toFloat(), coverContentHeight.toFloat())
            touchRegion.closing = Rect(0f, 0f, width.toFloat(), header.toFloat())
            playerTouchRegions?.lyricsGestureBounds = if (lyrics || lyricsMotion.lyricsProgress > .0005f)
                touchRegion.closing.translate(origin) else Rect.Zero
            fun anchor(key: String, x: Float, y: Float, w: Float, h: Float, corner: Float = 0f, mark: Float = 0f,
                contentScale: Float = 1f, textSizeSp: Float = 0f) {
                val anchor = MotionAnchor(
                    Rect(origin + Offset(x, y), Size(w, h)), corner, mark, 1f, -1f,
                    contentScale = contentScale,
                    textSizeSp = textSizeSp,
                )
                ownedTargets[key] = anchor
                motion.targets[key] = anchor
            }
            anchor("cover", coverX, coverY, side, side, phoneArtworkCorner(p) * side / coverSide,
                110f * side / coverSide, side / coverSide)
            anchor("title", titleX, titleY, textWindow.shown(title.width) * textScale, title.height * textScale,
                contentScale = textScale, textSizeSp = spec.titleSize.value)
            anchor("subtitle", titleX, artistY, textWindow.shown(artist.width) * textScale, artist.height * textScale,
                contentScale = textScale, textSizeSp = spec.artistSize.value)
            // 如果整页拖动时歌词页眉也在动，实时刷新飞行目标锚点，防止松手回到播放页时瞬移。
            if (headerFollow.changed(motion.moving && phoneTurn?.orientationChanging != true, p))
                motion.refreshCapturedTargets(PLAYER_HEADER_FLIGHT_KEYS)
            // 先放歌词空槽（实际歌词由统一宿主绘制），再在上方叠加封面、标题、歌手和红心。
            lines.place(0, header - lyricTopExtension)
            cover.placeWithLayer(coverX.roundToInt(), coverY.roundToInt()) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = side / coverSide; scaleY = side / coverSide
            }
            title.placeWithLayer(titleX.roundToInt(), titleY.roundToInt()) {
                transformOrigin = TransformOrigin(0f, 0f); scaleX = textScale; scaleY = textScale
            }
            artist.placeWithLayer(titleX.roundToInt(), artistY.roundToInt()) {
                transformOrigin = TransformOrigin(0f, 0f); scaleX = textScale; scaleY = textScale
            }
            if (informationMenuEnabled) information.place(titleX.roundToInt(), titleY.roundToInt())
            heart.placeWithLayer(width - contentInset - heartSize + heartShift,
                (titleY + informationGeometry.favoriteTop).roundToInt())
        }
    }
}

internal fun phoneLyricsHeaderHeight(compactCoverDp: Float): Float = maxOf(86f, compactCoverDp + 20f)
