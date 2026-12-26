package com.musicone

import android.app.Application
import com.musicone.sourceintegration.*
import com.musicone.source.sdk.SourcePlaybackSessionEndReason
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MusicPlaybackRuntime(private val application: Application) : PlayerPlayback() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val playlistLibrary = PlaylistLibrary(application)
    private val playbackResolver = PlatformPlaybackResolver(application)
    private val nextAudioPreloader = PlaybackPreloader(application, scope)
    private val qualityPreferences = PlaybackQualityPreferences(application)
    private val qualityCache = PlaybackQualityCache(application)
    internal var serviceConnectionRequester: (() -> Unit)? = null
    internal fun ensureServiceConnection() { serviceConnectionRequester?.invoke() }
    private val playbackSession = PlaybackSessionCoordinator(application, ::ensureServiceConnection)
    private val playbackHistory = PlaybackHistory()
    private val cachedLyrics = CachedLyricsStore(application)
    private val _state = MutableStateFlow(MusicOneUiState())
    override val state: StateFlow<MusicOneUiState> = _state.asStateFlow()
    private val _progressMs = MutableStateFlow(0L)
    private val _playbackProgress = MutableStateFlow(PlaybackProgressSnapshot())
    internal override val playbackProgress: StateFlow<PlaybackProgressSnapshot> = _playbackProgress.asStateFlow()
    private val _playbackActivity = MutableStateFlow(PlaybackActivity())
    internal override val playbackActivity: StateFlow<PlaybackActivity> = _playbackActivity.asStateFlow()
    internal override val seekPreview = PlayerSeekPreview()
    /** 自定义播放器音量条统一走的媒体音量入口。 */
    internal override val mediaVolume = MediaVolumeController(AndroidMediaVolumePlatform(application))
    internal override val rapidTrackSwitch = RapidTrackSwitch(
        scope = scope,
        cachedLyrics = { track ->
            playbackResolver.cachedOrLibraryLyrics(track)
        },
        neighbor = { anchor, next, first ->
            if (first) miniPlayerNeighbor(_state.value, playbackHistory, next)
                ?: _state.value.currentTrack?.takeIf { _state.value.queue.size == 1 }
            else rapidQueueNeighbor(_state.value, anchor, next)
        },
        commit = { track, direction ->
            playbackTrace("MusicOne:manual-commit") { commitRapidTrackSwitch(track, direction) }
        },
        direct = { forward ->
            playbackTrace("MusicOne:manual-direct") { if (forward) next() else previous() }
        },
        beginBrowsing = ::beginRapidTrackBrowsing,
        waitForSingleLyrics = { true },
    )
    internal val favoritePreparation = MusicFavoritePreparationTargets()
    private var playbackRequestGeneration = 0L
    private var playWhenReadyRequested = false
    private val failureRecovery = PlaybackFailureRecovery()
    private val stuckRecovery = PlaybackStuckRecovery()
    private val currentTicket = PlaybackTicketTracker()
    private val ticketRefresher = PlaybackTicketRefresher(
        scope = scope,
        recover = playbackResolver::recover,
        resolve = playbackResolver::resolve,
        isCurrent = ::isCurrentRequest,
        onRenewed = ::onTicketRenewed,
    )
    private val playbackPresentation = PlaybackPresentationDelay(
        scope = scope,
        stillStopped = { key ->
            isCurrentRequest(key.generation, key.trackId) && playbackSession.player?.isPlaying != true
        },
        publish = { key, playing ->
            if (isCurrentRequest(key.generation, key.trackId)) {
                _state.update { it.copy(isPlaying = playing) }
            }
        },
    )

    private val trackLoader = PlaybackTrackLoader(scope, nextAudioPreloader::take,
        playbackResolver::resolve, playbackResolver::enrichMetadata, ::isCurrentRequest,
        { playbackSession.player?.isPlaying == true }, ::onTrackEvent, PlaybackResolutionWakeGuard(application), playbackResolver::recover,
        sourceStatus = { queueSourceStatus(it.source) }, selectQuality = { track ->
            val preferred = qualityPreferences.read(track.source)
            preferred to PlaybackOptions.effective(application, preferred, track.source).playbackEquivalent()
        })
    private val lyricsLoader = PlaybackLyricsLoader(scope, playbackResolver::lyrics,
        ::isCurrentRequest, ::onLyricsUpdate)
    private val qualityController = PlaybackQualityController(
        scope, playbackResolver::availableQualities, playbackResolver::resolveExact,
        playbackResolver::resolvePreferred, qualityPreferences::save,
        { source -> PlaybackOptions.effective(application, qualityPreferences.read(source), source).playbackEquivalent() },
        ::isCurrentRequest, { playWhenReadyRequested && playbackSession.player?.isPlaying != true },
        ::onQualityEvent,
    )
    private var radioSource = MusicSource.QQ
    private val radioRepository = SourceRadioRepository(application) { radioSource }
    private val radioController = SourceRadioController(scope, radioRepository::load,
        { SourceRadioQueueSnapshot(_state.value.queue, _state.value.currentTrack) }, ::onRadioEvent)
    private val recentPlayReporter = SourceRecentPlayReporter(application, scope)
    private val playedDuration = PlaybackPlayedDuration()
    private val sourcePlaybackSessions = PlaybackSessionTimers(application) { _state.value.activeQuality }
    private val autoMix = AutoMixController(application, scope, object : AutoMixHost {
        private val cachedNext = AutoMixCachedNext(application)
        override val state get() = _state.value
        override val generation get() = playbackRequestGeneration
        override val player get() = playbackSession.player
        override fun naturalNext(): MusicTrack? = autoMixNaturalNext(_state.value)
        override suspend fun preparedNext(track: MusicTrack): ResolvedPlayback? =
            if (track.source == MusicSource.LOCAL) playbackResolver.resolve(track, qualityPreferences.read(track.source))
            else qualityPreferences.read(track.source).let { preferred ->
                nextAudioPreloader.peekDownloaded(track, preferred) ?: cachedNext.resolve(track, preferred)
            }
        override fun mayTransition(): Boolean = playWhenReadyRequested && playerMatchesCurrentTrack() &&
            rapidTrackSwitch.presentation.value == null && !trackLoader.isResolving && !ticketRefresher.isRenewing &&
            !_state.value.qualityChanging && !PlaybackSleepTimer.afterTrack && !PlaybackSleepTimer.expired()
        override fun commitHandoff(to: ResolvedPlayback) = commitAutoMixHandoff(to)
    })
    private val queueRemoval = PlaybackQueueRemoval(_state,
        startNext = { track, remaining ->
            failureRecovery.reset()
            startTrack(track, remaining.queue, playWhenReady = playWhenReadyRequested,
                preserveRadio = remaining.radioActive)
            if (remaining.radioActive) prefetchRadioIfNeeded()
        },
        clearPlayback = ::clearRemovedQueue,
        save = { playbackSession.save(_state.value, currentPlaybackPosition()) })

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (!playerMatchesCurrentTrack()) return
            val track = _state.value.currentTrack ?: return
            sourcePlaybackSessions.pause(currentPlaybackPosition())
            if (isUsbOutputFailure(error, PlaybackOptions.usbLosslessOutput)) {
                pauseForUsbOutputLoss()
                return
            }
            if (_state.value.activeQuality?.capabilityQuality == AudioQuality.DOLBY || resolvedPlaybackRequiresDolby(track.previewUrl.orEmpty())) {
                restartWithoutDolby()
                return
            }
            val causeType = generateSequence<Throwable>(error) { it.cause }.last()::class.java.simpleName
            Log.w("MusicPlayback", "Media3 播放失败：errorCode=${error.errorCode}，cause=$causeType")
            val previous = SupplementalPlaybackRequests.resource(track.previewUrl)
            if (playWhenReadyRequested && failureRecovery.mayRenew(track)) {
                // 间隔两秒后从断点重新取源续播；期间切歌、暂停都会让这次续播失效。
                val generation = playbackRequestGeneration
                val position = currentPlaybackPosition()
                scope.launch {
                    delay(PLAYER_ERROR_RENEW_DELAY_MS)
                    if (generation != playbackRequestGeneration || !playWhenReadyRequested ||
                        _state.value.currentTrack?.id != track.id) return@launch
                    startTrack(track.copy(previewUrl = ""), _state.value.queue, position,
                        preserveRadio = _state.value.radioActive, recoverFrom = previous?.takeIf { it.sourceResource != null })
                }
                return
            }
            sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.ERROR, currentPlaybackPosition())
            // 重试次数用完后统一跳过，不再停留在播不了的这首歌上。
            if (recoverUnavailableTrack("播放失败")) return
            if (track.source.playbackBehavior?.pauseOnFailure == true) {
                playWhenReadyRequested = false
                playbackSession.whenReady(Player::pause)
            }
            _playbackActivity.value = PlaybackActivity(track.id, false)
            playbackPresentation.transportStopped(playbackPresentationKey(track))
            _state.update { it.copy(playbackMessage = "播放失败，请稍后重试") }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            val affectsPresentation = events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
                events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED) ||
                events.contains(Player.EVENT_PLAYER_ERROR)
            if (!affectsPresentation || !playerMatchesCurrentTrack()) return
            val track = _state.value.currentTrack ?: return
            // 同一批事件里，旧歌的停止回调可能比新歌加载还晚到，这里直接读播放器最终的真实状态。
            _playbackActivity.value = PlaybackActivity(track.id, player.isPlaying)
            playedDuration.record(playbackRequestGeneration, player.isPlaying)
            val position = currentPlaybackPosition()
            updateProgress(position, track.id)
            sourcePlaybackSessions.observe(track, player.isPlaying, position,
                completed = player.playbackState == Player.STATE_ENDED)
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                PlaybackPipelineDiagnostics.stage(if (player.isPlaying) "开始播放" else "停止推进", playbackRequestGeneration)
                if (player.isPlaying) {
                    failureRecovery.reset()
                    stuckRecovery.playing(track.id)
                    reportRecentPlay(track, playbackRequestGeneration)
                }
                else playbackSession.save(_state.value, position)
            }
            val key = playbackPresentationKey(track)
            playWhenReadyRequested = player.playWhenReady
            when {
                player.isPlaying -> {
                    lyricsLoader.onPlaybackStarted(PlaybackRequestKey(track.id, playbackRequestGeneration))
                    playbackPresentation.present(key, true)
                }
                !player.playWhenReady -> playbackPresentation.present(key, false)
                else -> playbackPresentation.transportStopped(key)
            }
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                player.playbackState == Player.STATE_ENDED && playWhenReadyRequested && !PlaybackSleepTimer.consumeTrackEnd()) {
                PlaybackPipelineDiagnostics.stage("曲末切歌", playbackRequestGeneration)
                advance(automatic = true)
            }
        }
    }

    init {
        scope.observeDolbyPlaybackRestrictions { allowed ->
            val snapshot = _state.value
            if (!allowed && (snapshot.activeQuality?.capabilityQuality == AudioQuality.DOLBY ||
                    snapshot.qualityTarget?.capabilityQuality == AudioQuality.DOLBY ||
                    resolvedPlaybackRequiresDolby(snapshot.currentTrack?.previewUrl.orEmpty()))) {
                restartWithoutDolby()
            }
            refreshQualityOptions()
        }
        scope.observeVerbatimLyricsPreference(
            currentTrack = { _state.value.currentTrack?.takeIf {
                playerMatchesCurrentTrack() && rapidTrackSwitch.presentation.value == null
            } },
            refresh = { loadLyrics(it, playbackRequestGeneration) },
        )
        scope.launch {
            PlaybackAudioInfo.validation.collect { result ->
                if (result != null) _state.update { current ->
                    if (current.currentTrack?.previewUrl != result.first) current else {
                        val quality = if (result.second) resolvedPlaybackQuality(result.first) ?: current.activeQuality else null
                        current.copy(activeQuality = quality,
                            availableQualities = if (result.second) verifiedPlayerQualities(quality, current.availableQualities) else emptyList(),
                            playbackMessage = if (result.second) null else "当前音源为试听片段")
                    }
                }
            }
        }

        scope.launch {
            state.collect { current ->
                if (playerMatchesCurrentTrack()) playbackSession.remember(
                    current, playbackSession.player?.currentMediaItem?.mediaId,
                )
            }
        }
        scope.prefetchPlayerArtwork(state)
        autoMix.start()
        nextAudioPreloader.observe({ _state.value }, { rapidTrackSwitch.presentation.value != null },
            { playbackSession.player }, qualityQueryWaiting = { qualityController.waitingForUser })
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (!_playbackActivity.value.advancing || !playerMatchesCurrentTrack()) continue
                val position = currentPlaybackPosition()
                updateProgress(position)
                playbackSession.saveProgressIfNeeded(_state.value, position)
                _state.value.currentTrack?.let {
                    reportRecentPlay(it, playbackRequestGeneration)
                    sourcePlaybackSessions.observe(it, true, position, progress = true)
                }
                prefetchRadioIfNeeded()
            }
        }
    }

    fun configureSource(source: MusicSource) {
        // 仅仅切换浏览页面时，不要动当前正在播（或正在解析）的队列。
        if (_state.value.currentTrack != null) return
        // 页面重建时直接复用服务里现有的播放状态，别取消后台正在解析的歌曲。
        if (_state.value.currentTrack?.source == source &&
            (playerMatchesCurrentTrack() || trackLoader.isResolving || rapidTrackSwitch.presentation.value != null)) return
        stopRadio()
        val restore = playbackSession.restoreStored(source, _state.value)
        if (restore == null && _state.value.currentTrack != null) return
        val generation = ++playbackRequestGeneration
        cancelPendingTrackWork()
        if (restore != null) {
            _state.value = restoreRadioQueue(restore.state)
            playWhenReadyRequested = _state.value.isPlaying
            updateProgress(restore.positionMs)
            _playbackActivity.value = PlaybackActivity(_state.value.currentTrack?.id, false)
        }
        playbackSession.whenReady { player ->
            if (generation != playbackRequestGeneration) return@whenReady
            val live = playbackSession.restoreLive(source, _state.value, generation, player)
            if (live != null) {
                _state.value = restoreRadioQueue(live.state)
                playWhenReadyRequested = live.playWhenReady
                updateProgress(live.positionMs, live.state.currentTrack?.id)
                _playbackActivity.value = PlaybackActivity(live.state.currentTrack?.id, live.playing)
                live.state.currentTrack?.let { restored ->
                    // 接上的是早已在跑的播放器，地址可能是很久以前换的票；查不到真实到期时间就按已到期处理
                    currentTicket.record(generation, restored, SupplementalPlaybackRequests.resource(restored.previewUrl), ageUnknown = true)
                }
            }
            val track = _state.value.currentTrack
            if (resolvedPlaybackRequiresDolby(track?.previewUrl.orEmpty()) && !DolbyPlaybackPolicy.eligibility.allowed) {
                restartWithoutDolby()
            } else track?.let { loadLyrics(it, generation) }
        }
    }

    private fun restoreRadioQueue(state: MusicOneUiState): MusicOneUiState {
        if (!state.radioActive) return state
        radioSource = state.currentTrack?.source ?: radioSource
        return state.copy(queue = radioController.restore(state.queue, state.currentTrack?.id),
            shuffle = false, repeatMode = RepeatMode.ALL)
    }

    fun setPage(page: MusicOnePage) {
        _state.update { it.copy(page = page) }
    }

    override fun playTrack(track: MusicTrack) {
        if (rejectUnavailableQueueTrack(track)) return
        if (!track.playable && track.source == MusicSource.LOCAL) {
            _state.update { it.copy(playbackMessage = track.unavailableReason ?: "文件已失联，请重新关联") }
            return
        }
        failureRecovery.reset()
        val snapshot = _state.value
        if (snapshot.currentTrack?.id == track.id) {
            if (trackLoader.isResolving) return
            togglePlay()
            return
        }
        if (snapshot.radioActive && snapshot.queue.any { it.id == track.id }) {
            playbackHistory.remember(snapshot.currentTrack?.id, track.id)
            startTrackFromQueue(track)
            prefetchRadioIfNeeded()
            return
        }
        val existingQueue = snapshot.queue
        val queue = appendPlaybackTrack(existingQueue, track)
        playbackHistory.remember(snapshot.currentTrack?.id, track.id)
        startTrack(track, queue)
    }

    fun removeTrackFromQueue(track: MusicTrack) = queueRemoval.remove(track)
    fun removeTracksFromQueue(tracks: List<MusicTrack>) = queueRemoval.removeAll(tracks)

    private fun rejectUnavailableQueueTrack(track: MusicTrack): Boolean {
        val status = queueSourceStatus(track.source)
        if (status == QueueSourceStatus.AVAILABLE || status == QueueSourceStatus.INITIALIZING) return false
        _state.update { it.copy(playbackMessage = status.message(track.source)) }
        return true
    }

    private fun stopQueueWithoutSource(current: MusicTrack) {
        stopForSourceRemoval(current.source.id)
        _state.update { it.withUnavailableQueueStopped() }
    }

    fun enqueueTracks(tracks: List<MusicTrack>, playNext: Boolean) {
        val selected = tracks.distinctBy { it.source.id to it.id }
        if (selected.isEmpty()) return
        if (playNext) {
            val wasRadio = _state.value.radioActive
            _state.update { snapshot -> selected.asReversed().fold(snapshot) { value, track -> value.withTrackInsertedNext(track) } }
            if (wasRadio && !_state.value.radioActive) stopRadio()
            playbackSession.save(_state.value, currentPlaybackPosition())
        }
        else {
            _state.update { snapshot ->
                val queue = selected.fold(snapshot.queue, ::appendPlaybackTrack)
                snapshot.copy(queue = queue, queueOrder = snapshot.queueOrder.reconcile(queue))
            }
            playbackSession.save(_state.value, currentPlaybackPosition())
        }
    }

    fun stopForSourceRemoval(sourceId: String) {
        nextAudioPreloader.stopForSource(sourceId)
        if (_state.value.currentTrack?.source?.id != sourceId) return
        val position = currentPlaybackPosition()
        sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.STOPPED, position)
        ++playbackRequestGeneration
        playWhenReadyRequested = false
        failureRecovery.reset()
        rapidTrackSwitch.cancel()
        cancelPendingTrackWork()
        playbackPresentation.cancel()
        stopRadio()
        seekPreview.clear()
        playbackSession.clearPendingSeek()
        playbackSession.player?.let { it.stop(); it.clearMediaItems() }
        _playbackActivity.value = PlaybackActivity()
        _state.update { it.copy(isPlaying = false, qualityLoading = false, qualityChanging = false) }
        playbackSession.save(_state.value, position)
    }

    private fun clearRemovedQueue() {
        sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.STOPPED)
        val generation = ++playbackRequestGeneration
        playWhenReadyRequested = false
        failureRecovery.reset()
        rapidTrackSwitch.cancel()
        nextAudioPreloader.stop()
        cancelPendingTrackWork()
        playbackPresentation.cancel()
        playbackHistory.clear()
        seekPreview.clear()
        stopRadio()
        _playbackActivity.value = PlaybackActivity()
        updateProgress(0L)
        playbackSession.clearQueue { playbackRequestGeneration == generation && _state.value.currentTrack == null }
    }

    fun insertTrackNext(track: MusicTrack) {
        if (_state.value.currentTrack == null) { playTrack(track); return }
        val wasRadio = _state.value.radioActive
        _state.update { it.withTrackInsertedNext(track) }
        if (wasRadio && !_state.value.radioActive) stopRadio()
        playbackSession.save(_state.value, currentPlaybackPosition())
    }

    fun playTrackNext(track: MusicTrack) {
        if (rejectUnavailableQueueTrack(track)) return
        failureRecovery.reset()
        val snapshot = _state.value
        if (snapshot.currentTrack?.let { it.source == track.source && it.id == track.id } == true) {
            playTrack(track)
            return
        }
        if (snapshot.radioActive && track.source == radioSource) {
            val queue = radioController.insert(snapshot.queue, snapshot.currentTrack, track)
            playbackHistory.remember(snapshot.currentTrack?.id, track.id)
            startTrack(track, queue, preserveRadio = true)
            prefetchRadioIfNeeded()
            return
        }
        val existingQueue = snapshot.queue
        val queue = insertTrackAfterCurrent(existingQueue, snapshot.currentTrack, track)
        _state.update { it.copy(queueOrder = it.queueOrder.insert(existingQueue, snapshot.currentTrack, track)) }
        playbackHistory.remember(snapshot.currentTrack?.id, track.id)
        startTrack(track, queue)
    }

    fun playRecommendationTrack(track: MusicTrack) = playRecommendationTracks(listOf(track), 0)

    /** 首页货架点歌：开启或已在猜你喜欢时，本页从点击处起依次入队；保持队列时只插入点击的一首。 */
    fun playRecommendationTracks(tracks: List<MusicTrack>, index: Int) {
        val track = tracks.getOrNull(index) ?: return
        if (rejectUnavailableQueueTrack(track)) return
        val batch = homeRecommendationBatch(tracks, index, ::queueTrackSourceAvailable)
        PlaybackOptions.initialize(application)
        val snapshot = _state.value
        when (homeRecommendationAction(
            trackSource = track.source,
            radioActive = snapshot.radioActive,
            radioSource = radioSource,
            hasQueue = snapshot.currentTrack != null || snapshot.queue.isNotEmpty(),
            keepQueue = PlaybackOptions.keepQueueOnHomeRecommendation,
            radioAvailable = radioRepository.available(track.source),
        )) {
            HomeRecommendationAction.JOIN_RADIO ->
                if (batch.size > 1) joinRadioWithTracks(batch, snapshot) else joinRadioWithTrack(track, snapshot)
            HomeRecommendationAction.INSERT_IN_QUEUE -> playTrackNext(track)
            HomeRecommendationAction.START_RADIO -> {
                radioSource = track.source
                stopRadio()
                playbackHistory.clear()
                radioController.startWithSeeds(batch)
            }
        }
    }

    private fun joinRadioWithTracks(batch: List<MusicTrack>, snapshot: MusicOneUiState) {
        val current = snapshot.currentTrack
        val first = batch.first()
        if (current != null && current.source == first.source && current.id == first.id) {
            togglePlay()
            return
        }
        val queue = radioController.insertAll(snapshot.queue, current?.takeIf { it.source == radioSource }, batch)
        playbackHistory.remember(current?.id, first.id)
        startTrack(first, queue, preserveRadio = true)
        prefetchRadioIfNeeded()
    }

    private fun joinRadioWithTrack(track: MusicTrack, snapshot: MusicOneUiState) {
        val current = snapshot.currentTrack
        if (current != null && current.source == track.source && current.id == track.id) {
            togglePlay()
            return
        }
        val existingTrack = snapshot.queue.firstOrNull { it.source == track.source && it.id == track.id }
        if (existingTrack != null) {
            playbackHistory.remember(current?.id, existingTrack.id)
            startTrackFromQueue(existingTrack)
            return
        }
        val queue = radioController.insert(snapshot.queue, current?.takeIf { it.source == radioSource }, track)
        playbackHistory.remember(current?.id, track.id)
        startTrack(track, queue, preserveRadio = true)
        prefetchRadioIfNeeded()
    }

    fun playFeedTrack(track: MusicTrack) = playRecommendationTrack(track)

    fun playPlaylist(playlist: MusicPlaylist, shuffle: Boolean = false) {
        if (playlist.tracks.isNotEmpty() && playlist.tracks.none(::queueTrackSourceAvailable)) {
            rejectUnavailableQueueTrack(playlist.tracks.first())
            return
        }
        failureRecovery.reset()
        _state.update { it.withPlaylistQueue(playlist.tracks, shuffle = shuffle, resetRepeatMode = true) }
        val queue = _state.value.queue
        playbackHistory.clear()
        val track = queue.firstOrNull(::queueTrackSourceAvailable)
        if (track == null) {
            stopRadio()
            _state.update { it.copy(queue = queue) }
        }
        else startTrack(track, queue)
    }

    fun togglePlay() = setPlaying(!_state.value.isPlaying)

    fun playPlaylistTrack(playlist: MusicPlaylist, track: MusicTrack) {
        if (rejectUnavailableQueueTrack(track)) return
        _state.update { it.withPlaylistQueue(playlist.tracks, it.shuffle, selectedTrack = track) }
        playbackHistory.clear()
        playTrack(track)
    }

    fun refreshLibraryMetadata(saved: Map<String, MusicTrack>) {
        _state.update { it.withLibraryMetadata(saved) }
        _state.value.currentTrack?.let { playbackSession.refreshMetadata(it, PlaybackRequestKey(it.id, playbackRequestGeneration), ::isCurrentRequest) }
    }

    fun refreshManualLyrics() {
        val track = _state.value.currentTrack?.takeIf { it.source.supportsManualLyrics } ?: return
        loadLyrics(track.copy(lyrics = emptyList()), playbackRequestGeneration)
    }

    /** AI 歌词层变化可能涉及任何音源的歌曲，不受手动歌词权限限制。 */
    fun refreshLyrics() {
        val track = _state.value.currentTrack ?: return
        loadLyrics(track.copy(lyrics = emptyList()), playbackRequestGeneration)
    }

    override fun retryLyrics() {
        val current = _state.value
        val track = current.currentTrack ?: return
        if (current.lyricLoadState != LyricLoadState.RETRYABLE) return
        _state.update { it.copy(lyricLoadState = LyricLoadState.LOADING) }
        lyricsLoader.load(track, PlaybackRequestKey(track.id, playbackRequestGeneration), retryAfterPlayback = false)
    }

    /**
     * 卡住检测上报的升级恢复（主线程）：停掉播放器、丢弃这首边播边存的缓存（可能已写坏，否则切回来还会卡），
     * 再从断点重新取源续播；同一首次数用完按播放失败处理。
     */
    internal fun recoverStuckPlayback(mediaId: String, reason: String) {
        val track = _state.value.currentTrack ?: return
        if (track.id != mediaId || !playWhenReadyRequested || !playerMatchesCurrentTrack() ||
            trackLoader.isResolving || rapidTrackSwitch.presentation.value != null) return
        val position = currentPlaybackPosition()
        sourcePlaybackSessions.pause(position)
        if (!stuckRecovery.mayRecover(track.id)) {
            PlaybackDiagnosticsFile.append(STUCK_RECOVERY_TAG,
                "《${track.title}》重新取源 $STUCK_RECOVERY_LIMIT 次后仍卡住（$reason），按播放失败处理", Log.WARN)
            sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.ERROR, position)
            recoverUnavailableTrack("播放卡住")
            return
        }
        val cacheKey = stuckRecoveryCacheKey(track, playbackSession.player?.currentMediaItem)
        PlaybackDiagnosticsFile.append(STUCK_RECOVERY_TAG, "《${track.title}》$reason：停播" +
            (if (cacheKey != null) "、丢弃本首缓存" else "") + "后从 ${position}ms 重新取源", Log.WARN)
        val previous = SupplementalPlaybackRequests.resource(track.previewUrl)
        val generation = playbackRequestGeneration
        autoMix.interrupt("播放卡住恢复")
        // 停播让读取方关流，缓存才能删；播放意图保持不变
        playbackSession.whenReady(Player::stop)
        scope.launch {
            if (cacheKey != null) withContext(Dispatchers.IO) { MusicDiskCache.available()?.discardForRecovery(cacheKey) }
            if (generation != playbackRequestGeneration || !playWhenReadyRequested ||
                _state.value.currentTrack?.id != track.id) return@launch
            startTrack(track.copy(previewUrl = ""), _state.value.queue, position,
                preserveRadio = _state.value.radioActive, recoverFrom = previous?.takeIf { it.sourceResource != null })
        }
    }

    internal fun pauseForUsbOutputLoss() {
        playWhenReadyRequested = false
        setPlaying(false)
        _state.value.currentTrack?.let { track ->
            _playbackActivity.value = PlaybackActivity(track.id, false)
            playbackPresentation.present(playbackPresentationKey(track), false)
        }
    }

    internal fun setPlaying(shouldPlay: Boolean) {
        if (shouldPlay) failureRecovery.reset()
        val snapshot = _state.value
        val current = snapshot.currentTrack ?: return
        if (shouldPlay && rejectUnavailableQueueTrack(current)) return
        if (shouldPlay && !current.playable && current.source == MusicSource.LOCAL) {
            _state.update { it.copy(playbackMessage = current.unavailableReason ?: "文件已失联，请重新关联") }
            return
        }
        // 快速切歌还没落定，或者正在加载/刷新地址时，只记下用户的播放/暂停意图，别去重新加载旧歌。
        if (rapidTrackSwitch.presentation.value != null || trackLoader.isResolving || ticketRefresher.isRenewing) {
            playWhenReadyRequested = shouldPlay
            playbackPresentation.present(playbackPresentationKey(current), shouldPlay)
            return
        }
        val staleTicket = shouldPlay && currentTicketNeedsRenewal(current)
        if (staleTicket) Log.i("MusicPlayback", "点播放时票据已到期，重新取源")
        if (shouldPlay &&
            (current.previewUrl.isBlank() || !playerMatchesCurrentTrack() || playbackSession.player?.playerError != null || staleTicket)
        ) {
            val previous = if (staleTicket) SupplementalPlaybackRequests.resource(current.previewUrl)?.takeIf { it.sourceResource != null } else null
            startTrack(
                if (staleTicket) current.copy(previewUrl = "") else current,
                snapshot.queue,
                initialPositionMs = if (playerMatchesCurrentTrack()) currentPlaybackPosition() else _progressMs.value,
                preserveRadio = snapshot.radioActive,
                recoverFrom = previous,
            )
            return
        }
        playWhenReadyRequested = shouldPlay
        playbackPresentation.present(playbackPresentationKey(current), shouldPlay)
        val key = PlaybackRequestKey(current.id, playbackRequestGeneration)
        playbackSession.whenReady { player ->
            if (isCurrentRequest(key) && playerMatchesCurrentTrack()) {
                if (playWhenReadyRequested) player.play() else player.pause()
            }
        }
        if (!shouldPlay) {
            val position = currentPlaybackPosition()
            updateProgress(position)
            playbackSession.save(_state.value, position)
        }
    }

    fun next() {
        failureRecovery.reset()
        rapidTrackSwitch.cancel()
        advance(automatic = false)
    }

    fun requestNext() { failureRecovery.reset(); rapidTrackSwitch.request(next = true) }

    fun requestPrevious() { failureRecovery.reset(); rapidTrackSwitch.request(next = false) }

    internal fun previewMiniSwipe(next: Boolean): MusicTrack? = miniPlayerNeighbor(_state.value, playbackHistory, next)

    internal override fun previewSwipeFrom(anchor: MusicTrack, next: Boolean): MusicTrack? =
        if (_state.value.currentTrack?.id == anchor.id) previewMiniSwipe(next)
        else rapidQueueNeighbor(_state.value, anchor, next)

    /** 滑动封面松手切歌：先进入宿主视觉交接，等封面与可见歌词动画停稳后再真正换轨。 */
    internal override fun requestSwipeTrack(track: MusicTrack, next: Boolean) {
        if (_state.value.queue.none { it.id == track.id }) return
        failureRecovery.reset()
        rapidTrackSwitch.requestTrack(track, if (next) TrackTransitionDirection.NEXT else TrackTransitionDirection.PREVIOUS)
    }

    internal fun commitMiniSwipe(track: MusicTrack, next: Boolean) {
        val snapshot = _state.value
        if (snapshot.queue.none { it.id == track.id }) return
        if (next) playbackHistory.remember(snapshot.currentTrack?.id, track.id)
        else if (snapshot.shuffle) playbackHistory.takePrevious(snapshot.queue.mapTo(hashSetOf(), MusicTrack::id))
        startTrackFromQueue(
            track,
            if (next) TrackTransitionDirection.NEXT else TrackTransitionDirection.PREVIOUS,
        )
        if (snapshot.radioActive) prefetchRadioIfNeeded()
    }

    private fun advance(automatic: Boolean) {
        val snapshot = _state.value
        val current = snapshot.currentTrack ?: return
        val queue = snapshot.queue
        if (queue.isEmpty()) return
        val nextIndex = nextQueuePlaybackIndex(snapshot, automatic)
        if (queue.none(::queueTrackSourceAvailable)) {
            stopQueueWithoutSource(current)
            return
        }
        if (snapshot.radioActive) {
            val nextTrack = nextIndex?.let(queue::get)
            if (nextTrack == null) {
                radioController.advance()
            } else {
                if (automatic && rapidTrackSwitch.handoff(nextTrack, TrackTransitionDirection.NEXT)) return
                playbackHistory.remember(current.id, nextTrack.id)
                startTrackFromQueue(nextTrack)
                prefetchRadioIfNeeded()
            }
            return
        }
        if (nextIndex == null) {
            playWhenReadyRequested = false
            playbackSession.whenReady(Player::pause)
            updateProgress(current.durationMs, current.id)
            _playbackActivity.value = PlaybackActivity(current.id, false)
            playbackPresentation.transportStopped(playbackPresentationKey(current))
        } else {
            val nextTrack = queue[nextIndex]
            if (automatic && nextTrack.id != current.id &&
                rapidTrackSwitch.handoff(nextTrack, TrackTransitionDirection.NEXT)) return
            playbackHistory.remember(current.id, nextTrack.id)
            startTrackFromQueue(nextTrack)
        }
    }

    fun previous() {
        failureRecovery.reset()
        rapidTrackSwitch.cancel()
        val current = _state.value.currentTrack ?: return
        val queue = _state.value.queue
        if (queue.isEmpty()) return
        if (_state.value.radioActive) {
            previousSourceRadioTrack(queue, current.id)?.let {
                startTrackFromQueue(it, TrackTransitionDirection.PREVIOUS)
            }
            return
        }
        val index = queue.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
        if (_state.value.shuffle) {
            val previousId = playbackHistory.takePrevious(queue.mapTo(hashSetOf(), MusicTrack::id))
            queue.firstOrNull { it.id == previousId }?.let {
                startTrackFromQueue(it, TrackTransitionDirection.PREVIOUS)
                return
            }
        }
        startTrackFromQueue(
            queue[(index - 1 + queue.size) % queue.size],
            TrackTransitionDirection.PREVIOUS,
        )
    }

    override fun seekTo(fraction: Float) {
        val current = _state.value.currentTrack ?: return
        seekToPosition((current.durationMs * fraction.coerceIn(0f, 1f)).toLong())
    }

    internal fun seekFromSystem(trackId: String, positionMs: Long) {
        if (_state.value.currentTrack?.id != trackId || !playerMatchesCurrentTrack()) return
        val duration = playbackSession.player?.duration?.takeIf { it > 0L }
        seekToPosition(if (duration != null) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L))
    }

    private fun seekToPosition(positionMs: Long) {
        val current = _state.value.currentTrack ?: return
        val progress = positionMs.coerceAtLeast(0L)
        updateProgress(progress, current.id, seek = true)
        seekPreview.completeProgressCommit(_playbackProgress.value)
        playbackSession.seek(PlaybackRequestKey(current.id, playbackRequestGeneration), progress, ::isCurrentRequest)
        playbackSession.save(_state.value, progress)
    }

    internal override fun autoMixHeldLyricPlan() = autoMixHeldLyricPlan(android.os.SystemClock.elapsedRealtime())

    internal override fun seekToForTrack(trackId: String, fraction: Float, commitRevision: Long?): Boolean {
        if (commitRevision != null && seekPreview.progressCommit.value?.revision != commitRevision) return false
        if (_state.value.currentTrack?.id != trackId) return false
        seekTo(fraction)
        return true
    }

    fun setPlayerExpanded(expanded: Boolean) {
        _state.update { it.copy(playerExpanded = expanded) }
    }

    fun startSourceRadio(sourceId: String) {
        val target = MusicSource.fromId(sourceId)
        val snapshot = _state.value
        // 正在听其他音源的电台时不能只展开播放页，否则后续补歌会混入新音源。
        if (radioSource == target) {
            if (snapshot.radioActive && snapshot.currentTrack != null) {
                setPlayerExpanded(true)
                if (!snapshot.isPlaying) togglePlay()
                return
            }
            if (snapshot.radioLoading) return
        }
        radioSource = target
        radioController.start()
    }

    fun cyclePlaybackMode() {
        if (_state.value.radioActive) return
        _state.update {
            val next = playerPlaybackMode(it.shuffle, it.repeatMode).next()
            it.withPlaybackMode(next)
        }
        playbackSession.save(_state.value, _progressMs.value)
    }

    fun selectQuality(quality: AudioQuality) {
        val snapshot = _state.value
        val track = snapshot.currentTrack ?: return
        qualityController.select(track, PlaybackRequestKey(track.id, playbackRequestGeneration),
            quality, snapshot.activeQuality, snapshot.availableQualities)
    }

    private fun onQualityEvent(event: PlaybackQualityEvent) {
        if (!isCurrentRequest(event.key)) return
        val quality = when (event) {
            is PlaybackQualityEvent.Selected -> event.quality
            is PlaybackQualityEvent.Upgraded -> event.source.actualQuality
            else -> null
        }
        if (quality != null && !DolbyPlaybackPolicy.permits(quality)) {
            restartWithoutDolby()
            return
        }
        val replaceSource = (event is PlaybackQualityEvent.Selected && event.url != null) ||
            event is PlaybackQualityEvent.Upgraded
        val position = if (replaceSource) currentPlaybackPosition() else 0L
        _state.update { it.withQualityEvent(event) }
        if (replaceSource) _state.value.currentTrack?.let { updated ->
            val source = when (event) {
                is PlaybackQualityEvent.Upgraded -> event.source
                is PlaybackQualityEvent.Selected -> event.url?.let(SupplementalPlaybackRequests::resource)
                is PlaybackQualityEvent.Loading,
                is PlaybackQualityEvent.Options,
                is PlaybackQualityEvent.OptionsFailed,
                is PlaybackQualityEvent.Changing,
                is PlaybackQualityEvent.ChangeFailed -> null
            }
            currentTicket.record(event.key.generation, updated, source)
            startPlayback(updated, position, event.key.generation)
        }
    }

    private fun onLyricsUpdate(update: PlaybackLyricsUpdate) {
        if (isCurrentRequest(update.key)) _state.update { it.withLyricsUpdate(update) }
    }

    fun refreshQualityOptions(interactive: Boolean = false) {
        _state.value.currentTrack?.let {
            qualityController.loadOptions(it, PlaybackRequestKey(it.id, playbackRequestGeneration), interactive = interactive)
        }
    }

    /** 打开音质菜单时调用，沿用进行中或已完成的查询，避免每次展开都从头探测。 */
    override fun ensureQualityOptions() {
        _state.value.currentTrack?.let {
            qualityController.ensureOptions(it, PlaybackRequestKey(it.id, playbackRequestGeneration))
        }
    }

    private fun startTrackFromQueue(
        track: MusicTrack,
        direction: TrackTransitionDirection = TrackTransitionDirection.NEXT,
        preserveRapidSwitch: Boolean = false,
        playWhenReady: Boolean = true,
    ) {
        val snapshot = _state.value
        val queue = if (snapshot.radioActive) {
            radioController.center(snapshot.queue, track.id)
        } else {
            snapshot.queue
        }
        startTrack(track, queue, preserveRadio = snapshot.radioActive, direction = direction,
            preserveRapidSwitch = preserveRapidSwitch, playWhenReady = playWhenReady)
    }

    private fun beginRapidTrackBrowsing() {
        nextAudioPreloader.stop()
        sourcePlaybackSessions.pause(currentPlaybackPosition())
        // 第一次点切歌的请求可能还在跑，进入连续切歌浏览后先取消它，防止旧歌突然播出来。
        ++playbackRequestGeneration
        cancelPendingTrackWork()
        playbackSession.clearPendingSeek()
        seekPreview.clear()
        _playbackActivity.value = PlaybackActivity(_state.value.currentTrack?.id, false)
        playbackSession.whenReady(Player::pause)
    }

    /** 手动切下一首的歌词预建目标：迷你条所示的下一首及其缓存／本地歌词；没有可用歌词时为 null。 */
    internal override suspend fun upcomingTrackWithCachedLyrics(): MusicTrack? {
        val next = miniPlayerNeighbor(_state.value, playbackHistory, true) ?: return null
        if (next.lyrics.isNotEmpty()) return next
        val lyrics = try { playbackResolver.cachedOrLibraryLyrics(next) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
        return next.copy(lyrics = lyrics).takeIf { lyrics.isNotEmpty() }
    }

    private fun commitRapidTrackSwitch(track: MusicTrack, direction: TrackTransitionDirection) {
        val snapshot = _state.value
        if (snapshot.queue.none { it.id == track.id }) return
        // 连续切歌期间已经把之前的请求停掉取消了，哪怕最后滑回同一首也要重新起播。
        if (direction == TrackTransitionDirection.NEXT) {
            playbackHistory.remember(snapshot.currentTrack?.id, track.id)
        } else if (snapshot.shuffle) {
            playbackHistory.takePrevious(snapshot.queue.mapTo(hashSetOf(), MusicTrack::id))
        }
        startTrackFromQueue(track, direction, preserveRapidSwitch = true,
            playWhenReady = playWhenReadyRequested)
        if (snapshot.radioActive) prefetchRadioIfNeeded()
    }

    private fun startTrack(
        track: MusicTrack,
        queue: List<MusicTrack>,
        initialPositionMs: Long = 0L,
        playWhenReady: Boolean = true,
        preserveRadio: Boolean = false,
        direction: TrackTransitionDirection = TrackTransitionDirection.NEXT,
        preserveRapidSwitch: Boolean = false,
        recoverFrom: PlaybackSource? = null,
    ) {
        if (rejectUnavailableQueueTrack(track)) return
        val previous = _state.value.currentTrack
        sourcePlaybackSessions.prepare(track, currentPlaybackPosition(), continuing = recoverFrom != null ||
            (previous?.id == track.id && previous.source == track.source && initialPositionMs > 0))
        autoMix.interrupt("重新装载歌曲")
        if (!preserveRapidSwitch) rapidTrackSwitch.cancel()
        nextAudioPreloader.stop()
        if (!preserveRadio) stopRadio()
        val requestGeneration = ++playbackRequestGeneration
        favoritePreparation.prepare(track, requestGeneration)
        playbackSession.clearPendingSeek()
        playWhenReadyRequested = playWhenReady
        cancelPendingTrackWork()
        seekPreview.clear()
        _playbackActivity.value = PlaybackActivity(track.id, false)
        playbackSession.whenReady(Player::pause)
        val startingPosition = initialPositionMs.coerceIn(0L, track.durationMs.coerceAtLeast(0L))
        _state.update {
            // 歌词窗口等本地缓存解析完再切换，快速滑过未缓存的歌时先保留当前歌词不闪。
            val presentedTrack = track.forPendingPlaybackPresentation()
            it.forTrackTransition(presentedTrack, queue, playWhenReady, direction)
                .copy(queueOrder = (when {
                    preserveRadio -> PlaybackQueueOrder()
                    queue === it.queue -> it.queueOrder
                    else -> it.queueOrder.reconcile(queue)
                }).afterTrackChange(track.id))
        }
        updateProgress(startingPosition, track.id)
        playbackPresentation.present(PlaybackPresentationKey(track.id, requestGeneration), playWhenReady)
        playbackSession.resetProgressBucket(startingPosition)
        playbackSession.save(_state.value, _progressMs.value)
        // 支持手动歌词的音源先加载本地保存的歌词，没有再走在线拉取。
        if (track.source.supportsManualLyrics) loadLyrics(track, requestGeneration)
        resolveAndStart(track, requestGeneration, _progressMs.value, playWhenReady,
            lyricsHandedOff = preserveRapidSwitch, recoverFrom = recoverFrom)
    }

    private fun prefetchRadioIfNeeded() = radioController.prefetch()

    private fun onRadioEvent(event: SourceRadioEvent) {
        _state.update { it.withSourceRadioEvent(event) }
        when (event) {
            // 开新电台前都会先关掉旧会话，这里顺手清掉旧的分页状态。
            is SourceRadioEvent.Mode -> if (!event.active) radioRepository.resetSession()
            is SourceRadioEvent.Started -> {
                playbackHistory.clear()
                startTrack(event.queue.first(), event.queue, preserveRadio = true)
            }
            is SourceRadioEvent.Appended -> if (event.advance) {
                val currentId = _state.value.currentTrack?.id
                nextSourceRadioTrack(event.queue, currentId)?.let {
                    currentId?.let { previous -> playbackHistory.remember(previous, it.id) }
                    startTrackFromQueue(it)
                }
            }
            is SourceRadioEvent.Failed -> if (event.pause) playbackSession.whenReady(Player::pause)
            else -> Unit
        }
    }

    private fun cancelPendingTrackWork() {
        trackLoader.cancel()
        ticketRefresher.cancel()
        currentTicket.clear()
        lyricsLoader.cancel()
        qualityController.cancel()
    }

    private fun stopRadio() = radioController.stop()

    private fun resolveAndStart(track: MusicTrack, requestGeneration: Long, initialPositionMs: Long = 0L,
                                playWhenReady: Boolean = true, lyricsHandedOff: Boolean = false,
                                recoverFrom: PlaybackSource? = null) {
        val preferred = qualityPreferences.read(track.source)
        val effective = PlaybackOptions.effective(application, preferred, track.source).playbackEquivalent()
        trackLoader.start(track, PlaybackRequestKey(track.id, requestGeneration), preferred, effective,
            initialPositionMs, playWhenReady, lyricsHandedOff, previousSource = recoverFrom)
    }

    private fun onTrackEvent(event: PlaybackTrackEvent) {
        if (!isCurrentRequest(event.key)) return
        val generation = event.key.generation
        when (event) {
            is PlaybackTrackEvent.Ready -> {
                val resolved = event.playback
                if (!DolbyPlaybackPolicy.permits(resolved.source.actualQuality)) {
                    restartWithoutDolby()
                    return
                }
                if (!resolved.source.trial) qualityCache.write(resolved.track, resolved.source.actualQuality)
                currentTicket.record(generation, resolved.track, resolved.source)
                _state.update { it.withResolvedPlayback(event) }
                startPlayback(resolved.track, event.positionMs, generation)
                qualityController.followCachedPlayback(resolved, event.key, event.effective, event.preferred)
                if (!resolved.track.source.supportsManualLyrics || !lyricsLoader.hasRequest(event.key)) {
                    loadLyrics(resolved.track, generation, PLAYBACK_LYRICS_DELAY_MS)
                }
                loadQualityOptions(resolved.track, generation, PLAYBACK_QUALITY_DELAY_MS)
            }
            is PlaybackTrackEvent.Metadata -> {
                _state.update { it.withPlaybackMetadata(event) }
                val updated = _state.value.currentTrack ?: return
                playbackSession.refreshMetadata(updated, event.key, ::isCurrentRequest)
                // 歌曲详情补全后再重新查一次可选音质并上报播放记录，不影响当前播放和歌词。
                if (event.original.durationMs <= 0L || updated.qualityIds.isEmpty()) loadQualityOptions(updated, generation)
                if (playbackSession.player?.isPlaying == true) reportRecentPlay(updated, generation)
            }
            is PlaybackTrackEvent.Failed -> {
                sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.ERROR, currentPlaybackPosition())
                if (recoverUnavailableTrack(event.message)) return
                playWhenReadyRequested = false
                if (_state.value.currentTrack?.source?.playbackBehavior?.pauseOnFailure == true) {
                    _playbackActivity.value = PlaybackActivity(event.key.trackId, false)
                    playbackSession.whenReady(Player::pause)
                }
                playbackPresentation.transportStopped(PlaybackPresentationKey(event.key.trackId, generation))
                _state.update { it.copy(isPlaying = if (it.currentTrack?.source?.playbackBehavior?.pauseOnFailure == true) false else it.isPlaying,
                    qualityLoading = false, lyricLoadState = LyricLoadState.UNAVAILABLE,
                    qualityChanging = false, playbackMessage = event.message) }
            }
        }
    }

    private fun recoverUnavailableTrack(message: String): Boolean {
        val snapshot = _state.value
        val track = snapshot.currentTrack ?: return false
        if (!playWhenReadyRequested) return false
        Log.w("MusicPlayback", "歌曲无法播放：$message")
        when (val outcome = failureRecovery.fail(track, snapshot.queue, ::queueTrackSourceAvailable)) {
            is PlaybackFailureOutcome.Skip -> {
                startTrack(outcome.next, snapshot.queue, preserveRadio = snapshot.radioActive)
                PlaybackFailureNotices.show("《${track.title}》无法播放，已跳过")
            }
            PlaybackFailureOutcome.LimitReached, PlaybackFailureOutcome.Exhausted -> {
                val notice = if (outcome == PlaybackFailureOutcome.LimitReached)
                    "连续 $PLAYBACK_CONSECUTIVE_FAILURE_LIMIT 首无法播放，已暂停" else "队列中暂无可用歌曲，已暂停"
                playWhenReadyRequested = false
                playbackSession.whenReady(Player::pause)
                playbackPresentation.transportStopped(playbackPresentationKey(track))
                _state.update { it.withExhaustedPlaybackQueue(notice) }
                PlaybackFailureNotices.show(notice)
            }
        }
        return true
    }

    private fun loadQualityOptions(track: MusicTrack, requestGeneration: Long, startDelayMs: Long = 0L) =
        qualityController.loadOptions(track, PlaybackRequestKey(track.id, requestGeneration), startDelayMs)

    private fun loadLyrics(track: MusicTrack, requestGeneration: Long, startDelayMs: Long = 0L) =
        lyricsLoader.load(track, PlaybackRequestKey(track.id, requestGeneration), startDelayMs)

    private fun isCurrentRequest(key: PlaybackRequestKey) = isCurrentRequest(key.generation, key.trackId)

    private fun isCurrentRequest(requestGeneration: Long, trackId: String): Boolean =
        isCurrentPlaybackRequest(
            requestGeneration,
            playbackRequestGeneration,
            trackId,
            _state.value.currentTrack?.id,
        )

    private fun playerMatchesCurrentTrack(): Boolean =
        playbackSession.matches(playbackRequestGeneration, _state.value.currentTrack?.id)

    private fun currentPlaybackPosition(): Long =
        playbackSession.position(playbackRequestGeneration, _state.value.currentTrack?.id, _progressMs.value)

    private fun startPlayback(track: MusicTrack, positionMs: Long = 0L,
                              requestGeneration: Long = playbackRequestGeneration) {
        if ((_state.value.activeQuality?.capabilityQuality == AudioQuality.DOLBY || resolvedPlaybackRequiresDolby(track.previewUrl.orEmpty())) && !DolbyPlaybackPolicy.eligibility.allowed) {
            restartWithoutDolby()
            return
        }
        autoMix.interrupt("重新装载播放源")
        playbackSession.start(track, PlaybackRequestKey(track.id, requestGeneration), positionMs, { playWhenReadyRequested },
            ::isCurrentRequest, started = { player, startingPosition ->
                playbackSession.remember(_state.value, track.id)
                updateProgress(startingPosition, track.id)
                _playbackActivity.value = PlaybackActivity(track.id, player.isPlaying)
            }, failed = {
                playWhenReadyRequested = false
                playbackPresentation.transportStopped(PlaybackPresentationKey(track.id, requestGeneration))
            })
    }

    private fun restartWithoutDolby() {
        val snapshot = _state.value
        val track = snapshot.currentTrack ?: return
        val position = currentPlaybackPosition()
        sourcePlaybackSessions.pause(position)
        autoMix.interrupt("切换兼容音质")
        val shouldPlay = playWhenReadyRequested
        val current = snapshot.qualityTarget ?: SupplementalPlaybackRequests.resource(track.previewUrl)?.actualQuality
            ?: snapshot.activeQuality
        val compatible = compatibleNonDolbyQuality(track.source, current)
        val generation = ++playbackRequestGeneration
        cancelPendingTrackWork()
        nextAudioPreloader.stop()
        playbackSession.whenReady(Player::pause)
        if (compatible == null) {
            playWhenReadyRequested = false
            _state.update { it.copy(qualityChanging = false, qualityTarget = null,
                qualityError = "音源未声明可用的兼容回退音质", isPlaying = false) }
            return
        }
        _state.update { it.copy(qualityChanging = true, qualityTarget = compatible,
            qualityError = null, playbackMessage = "正在切换至兼容音质") }
        val effective = PlaybackOptions.effective(application, compatible, track.source).playbackEquivalent()
        trackLoader.start(track, PlaybackRequestKey(track.id, generation), qualityPreferences.read(track.source),
            effective, position, shouldPlay, lyricsHandedOff = true)
    }

    private fun updateProgress(positionMs: Long, trackId: String? = _state.value.currentTrack?.id, seek: Boolean = false) {
        val position = positionMs.coerceAtLeast(0L)
        _progressMs.value = position
        val revision = _playbackProgress.value.seekRevision
        _playbackProgress.value = PlaybackProgressSnapshot(trackId, position, playbackRequestGeneration,
            android.os.SystemClock.elapsedRealtime(), if (seek) revision + 1 else revision)
    }

    /** 自然过渡交接点：播放器其实已经在播下一首了，这里只把界面状态、队列位置和播放记录切过去，不重新加载音频。 */
    private fun commitAutoMixHandoff(prepared: ResolvedPlayback) {
        val snapshot = _state.value
        val from = snapshot.currentTrack ?: return
        sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.COMPLETED, currentPlaybackPosition())
        sourcePlaybackSessions.markAutoMix()
        val preferred = qualityPreferences.read(prepared.track.source)
        val effective = PlaybackOptions.effective(application, preferred, prepared.track.source).playbackEquivalent()
        val resolved = nextAudioPreloader.take(prepared.track, preferred)?.takeIf { it.source.url == prepared.source.url } ?: prepared
        nextAudioPreloader.stop()
        playbackHistory.remember(from.id, resolved.track.id)
        val generation = ++playbackRequestGeneration
        favoritePreparation.prepare(resolved.track, generation)
        playbackSession.clearPendingSeek()
        cancelPendingTrackWork()
        seekPreview.clear()
        val key = PlaybackRequestKey(resolved.track.id, generation)
        _state.update {
            it.forTrackTransition(resolved.track.forPendingPlaybackPresentation(), it.queue, true)
                .withResolvedPlayback(PlaybackTrackEvent.Ready(key, resolved, preferred, effective, 0L, true))
        }
        if (!resolved.source.trial) qualityCache.write(resolved.track, resolved.source.actualQuality)
        currentTicket.record(generation, resolved.track, resolved.source)
        playbackSession.adoptAutoMixHandoff(generation, resolved.track.id, _state.value)
        val position = currentPlaybackPosition()
        updateProgress(position, resolved.track.id)
        playbackSession.resetProgressBucket(position)
        playbackSession.save(_state.value, position)
        _playbackActivity.value = PlaybackActivity(resolved.track.id, playbackSession.player?.isPlaying == true)
        playbackPresentation.present(PlaybackPresentationKey(resolved.track.id, generation), true)
        loadLyrics(resolved.track, generation)
        loadQualityOptions(resolved.track, generation, PLAYBACK_QUALITY_DELAY_MS)
        reportRecentPlay(resolved.track, generation)
        if (snapshot.radioActive) prefetchRadioIfNeeded()
    }

    private fun reportRecentPlay(track: MusicTrack, generation: Long) = recentPlayReporter.report(track, generation,
        playedDuration.record(generation, playbackSession.player?.isPlaying == true && playerMatchesCurrentTrack()))

    private fun playbackPresentationKey(track: MusicTrack): PlaybackPresentationKey =
        PlaybackPresentationKey(track.id, playbackRequestGeneration)

    internal fun onForegroundChanged(visible: Boolean) {
        nextAudioPreloader.foregroundChanged(visible)
        if (visible) refreshExpiredCurrentTicketIfNeeded()
    }

    internal fun preloadForegroundChanged(visible: Boolean) { nextAudioPreloader.foregroundChanged(visible) }

    private fun currentTicketNeedsRenewal(track: MusicTrack): Boolean =
        application.hasMusicNetwork() &&
            currentTicket.needsRenewal(playbackRequestGeneration, track) &&
            !isTrackAudioFullyCached(application, track)

    private fun refreshExpiredCurrentTicketIfNeeded() {
        val snapshot = _state.value
        val track = snapshot.currentTrack ?: return
        if (playWhenReadyRequested || playbackSession.player?.isPlaying == true) return
        if (snapshot.qualityChanging || rapidTrackSwitch.presentation.value != null || trackLoader.isResolving) return
        if (!playerMatchesCurrentTrack() || playbackSession.player?.playerError != null) {
            // 诊断：回前台时播放器还没接上或已出错，这次不静默换票，点播放时再重新取源
            Log.i("MusicPlayback", "回前台票据检查：跳过，播放器=${if (playbackSession.player == null) "未连接" else "不匹配或出错"}")
            return
        }
        if (!currentTicketNeedsRenewal(track)) return
        Log.i("MusicPlayback", "回前台票据检查：已到期，静默换票")
        val previous = SupplementalPlaybackRequests.resource(track.previewUrl)
        val fallbackQuality = PlaybackOptions.effective(application, qualityPreferences.read(track.source), track.source)
            .playbackEquivalent()
        val recoverQuality = previous?.actualQuality ?: snapshot.activeQuality ?: fallbackQuality
        ticketRefresher.renewIfIdle(
            track = track,
            key = PlaybackRequestKey(track.id, playbackRequestGeneration),
            recoverQuality = recoverQuality,
            fallbackQuality = fallbackQuality,
            previous = previous,
        )
    }

    private fun onTicketRenewed(key: PlaybackRequestKey, resolved: ResolvedPlayback) {
        val snapshot = _state.value
        if (!isCurrentRequest(key) || snapshot.qualityChanging || rapidTrackSwitch.presentation.value != null) return
        if (!DolbyPlaybackPolicy.permits(resolved.source.actualQuality)) return
        val position = currentPlaybackPosition()
        currentTicket.record(key.generation, resolved.track, resolved.source)
        _state.update { it.withRenewedPlayback(resolved) }
        val updated = _state.value.currentTrack ?: return
        startPlayback(updated, position, key.generation)
    }

    internal fun attachPlayer(player: Player, bandwidth: PlaybackPreloadBandwidth) {
        nextAudioPreloader.attachPlayer(player, bandwidth)
        player.addListener(playerListener)
        playbackSession.attach(player)
    }

    internal fun detachPlayer(player: Player) {
        if (playbackSession.player !== player) return
        val position = currentPlaybackPosition()
        sourcePlaybackSessions.finish(SourcePlaybackSessionEndReason.STOPPED, position)
        playbackSession.save(_state.value, position)
        autoMix.interrupt("播放器断开")
        ++playbackRequestGeneration
        cancelPendingTrackWork()
        rapidTrackSwitch.cancel()
        nextAudioPreloader.stop()
        playWhenReadyRequested = false
        playbackPresentation.cancel()
        _playbackActivity.value = PlaybackActivity(_state.value.currentTrack?.id, false)
        _state.update { it.copy(isPlaying = false, qualityLoading = false, qualityChanging = false) }
        updateProgress(position)
        player.removeListener(playerListener)
        nextAudioPreloader.detachPlayer()
        playbackSession.detach(player)
    }

    internal fun release() {
        autoMix.stop()
        nextAudioPreloader.stop()
        playbackPresentation.cancel()
        val position = currentPlaybackPosition()
        val snapshot = _state.value
        sourcePlaybackSessions.close(position)
        cancelPendingTrackWork()
        radioController.stop()
        playbackSession.close(snapshot, position, playerListener)
        scope.cancel()
    }

}
