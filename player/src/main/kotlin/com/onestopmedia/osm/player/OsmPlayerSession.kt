package com.onestopmedia.osm.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.SubtitleView
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.model.MediaSource as OsmMediaSource
import com.onestopmedia.osm.core.network.OsmApiClient
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.core.storage.PlaybackPreferencesStore
import io.github.peerless2012.ass.media.AssHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import xyz.etkn.tv.BlurayMediaSourceFactory

/**
 * Full-featured OSM video playback session controller matching `osm-ios`'s `OSMPlayerSession`
 * backed by `OSM-TV`'s Media3/NextLib/libass/Bluray/403-recovery stack.
 */
@OptIn(UnstableApi::class)
class OsmPlayerSession(
    private val context: Context,
    private val api: OsmApiClient,
    private val scope: OsmPreferenceScope,
    private val prefsStore: PlaybackPreferencesStore,
    private val coroutineScope: CoroutineScope,
    private val accountPrefs: () -> OsmClientPreferences?,
    private val onUnsentStop: (UnsentStop) -> Unit = {},
) {
    private val _state = MutableStateFlow(
        PlayerUiState(
            subtitleSizePercent = prefsStore.subtitleSizePercent(scope),
            libassEnabled = prefsStore.libassEnabled(scope),
            zoomMode = if (prefsStore.autoCropBlackBars(scope)) VideoZoomMode.AutoCropBlackBars else VideoZoomMode.Fit,
            showDiagnosticHud = prefsStore.diagnosticHudVisible(scope),
            danmakuEnabled = prefsStore.danmakuSwitch(scope).isOn,
        ),
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _danmakuTimeline = MutableStateFlow(DanmakuTimeline())
    val danmakuTimeline: StateFlow<DanmakuTimeline> = _danmakuTimeline.asStateFlow()

    private val directLinkRecovery = OsmDirectLinkRecovery()
    private var createdPlayer: CreatedOsmPlayer? = null
    private var subtitleViewRef: SubtitleView? = null
    private var danmakuEngine: OsmDanmakuEngine? = null
    private var translationController: SubtitleTranslationController? = null

    private var tickerJob: Job? = null
    private var heartbeatJob: Job? = null
    private var translationJob: Job? = null
    private var chaptersJob: Job? = null
    private var currentServerEndpoint: String = ""
    private var currentSeriesIdForQuality: String? = null
    private var nextEpisodeItem: MediaItem? = null
    private var prevEpisodeItem: MediaItem? = null
    private val autoSkippedKeys = mutableSetOf<String>()
    private var liveChaptersRevision: Long = 0L
    private var softwareVideoFallbackActive: Boolean = false
    private var softwareVideoFallbackAttempted: Boolean = false
    private var currentStreamSoftwareVideo: Boolean = false

    val exoPlayer: ExoPlayer? get() = createdPlayer?.exoPlayer
    val assHandler: AssHandler? get() = createdPlayer?.assHandler

    fun attachSubtitleView(view: SubtitleView?) {
        subtitleViewRef = view
        val ass = createdPlayer?.assHandler
        if (view != null && ass != null) {
            OsmSubtitleSizeHelper.bindAss(view, ass)
        }
        OsmSubtitleStyleHelper.applyTransparentStyle(view, _state.value.subtitleSizePercent)
    }

    fun loadItem(
        itemId: String,
        preferredSourceId: String? = null,
        startPositionMs: Long? = null,
        preselectedAudioIndex: Int? = null,
        preselectedSubtitleIndex: Int? = null,
        preselectedSubtitleSelection: SubtitleSelection? = null,
    ) {
        coroutineScope.launch {
            stopActiveTranscode()
            directLinkRecovery.reset()
            autoSkippedKeys.clear()
            liveChaptersRevision = 0L
            softwareVideoFallbackActive = false
            softwareVideoFallbackAttempted = false
            _state.update {
                it.copy(
                    isLoading = true,
                    errorMessage = null,
                    notice = null,
                    activeSkipSegment = null,
                    aiTranslatedCues = emptyList(),
                )
            }

            try {
                val endpoint = api.currentEndpoint()
                currentServerEndpoint = endpoint
                val detail = api.fetchItemDetail(itemId)

                // Quality resets to Auto whenever switching to a new movie or different series.
                val nextSeriesScope = detail.seriesId
                if (nextSeriesScope == null || nextSeriesScope != currentSeriesIdForQuality) {
                    _state.update { it.copy(quality = PlaybackQuality.Auto) }
                }
                currentSeriesIdForQuality = nextSeriesScope

                val info = api.fetchPlaybackInfo(itemId)
                val sources = info.mediaSources.ifEmpty { detail.mediaSources.orEmpty() }
                val activeSource = sources.firstOrNull { it.id == preferredSourceId }
                    ?: sources.firstOrNull()
                    ?: throw IllegalStateException("该条目没有可播放的媒体源")

                val seasonKey = detail.seasonId ?: detail.seriesId
                val lockedOrdinal = seasonKey?.let { prefsStore.seasonAudioLock(scope, it) }
                val acctPrefs = accountPrefs()
                val chosenAudio = preselectedAudioIndex ?: TrackPreselector.selectAudioStreamIndex(
                    source = activeSource,
                    lockedAudioOrdinal = lockedOrdinal,
                    audioLangPriority = acctPrefs?.playback?.effectiveAudioPriority.orEmpty(),
                    fallbackDefaultIndex = info.defaultAudioStreamIndex ?: activeSource.defaultAudioStreamIndex,
                )
                val titleId = detail.seriesId ?: detail.id
                val savedSubtitleChoice = prefsStore.subtitleChoice(scope, titleId)
                val resolvedSubtitleSelection: SubtitleSelection? = when {
                    preselectedSubtitleSelection != null -> preselectedSubtitleSelection
                    preselectedSubtitleIndex != null -> SubtitleSelection.Stream(preselectedSubtitleIndex)
                    else -> activeSource.initialSubtitle(
                        choice = savedSubtitleChoice,
                        subtitlePriority = acctPrefs?.playback?.effectiveSubtitlePriority.orEmpty(),
                        fallbackDefaultIndex = info.defaultSubtitleStreamIndex ?: activeSource.defaultSubtitleStreamIndex,
                    )
                }
                val chosenSubtitle: Int? = when (resolvedSubtitleSelection) {
                    is SubtitleSelection.Stream -> resolvedSubtitleSelection.index
                    SubtitleSelection.Off, SubtitleSelection.Translation, null -> null
                }
                val startWithAiTranslation = resolvedSubtitleSelection == SubtitleSelection.Translation &&
                    !activeSource.subtitleTranslation?.key.isNullOrBlank()

                val totalDurMs = ((activeSource.runTimeTicks ?: detail.runTimeTicks ?: 0L) / 10_000L).coerceAtLeast(0L)
                val chapters = activeSource.chapters ?: detail.chapters.orEmpty()
                val segments = SkipSegmentExtractor.extract(chapters, totalDurMs / 1000.0)
                val resumeMs = startPositionMs ?: (detail.resumePositionSeconds * 1000.0).toLong()

                // Fetch saved subtitle offsets & danmaku preference in background
                val offsets = runCatching { api.fetchSubtitleOffsets(itemId, activeSource.id) }.getOrDefault(emptyMap())
                val subStream = activeSource.subtitleStreams.firstOrNull { it.index == chosenSubtitle }
                val initialOffsetMs = subStream?.subtitleOffsetKey?.let { offsets[it] } ?: subStream?.subtitleOffsetMs ?: 0

                val danmakuPref = runCatching { api.fetchDanmakuPreference() }.getOrNull()
                val danmakuOn = danmakuPref?.enabled ?: prefsStore.danmakuSwitch(scope).isOn
                prefsStore.setDanmakuSwitch(scope, DanmakuSwitch(danmakuOn, isSynced = danmakuPref != null))

                // Neighboring episodes & parent series metadata (for title logo matching Web `Player.vue`)
                var parentSeries: MediaItem? = null
                nextEpisodeItem = if (detail.type.equals("Episode", ignoreCase = true)) {
                    runCatching { api.fetchNextEpisode(detail.id) }.getOrNull()
                } else null
                prevEpisodeItem = null
                if (detail.type.equals("Episode", ignoreCase = true) && !detail.seriesId.isNullOrBlank()) {
                    parentSeries = runCatching { api.fetchItemDetail(detail.seriesId!!) }.getOrNull()
                    val eps = runCatching { api.fetchEpisodes(detail.seriesId!!, detail.seasonId, 0, 200).items }.getOrDefault(emptyList())
                    val idx = eps.indexOfFirst { it.id == detail.id }
                    if (idx > 0) prevEpisodeItem = eps[idx - 1]
                }

                _state.update {
                    it.copy(
                        item = detail,
                        seriesItem = parentSeries,
                        mediaSources = sources,
                        activeSource = activeSource,
                        playSessionId = info.playSessionId,
                        audioStreams = activeSource.audioStreams,
                        subtitleStreams = activeSource.subtitleStreams,
                        selectedAudioIndex = chosenAudio,
                        selectedSubtitleIndex = chosenSubtitle,
                        lockedSeasonAudioOrdinal = lockedOrdinal,
                        subtitleOffsetMs = initialOffsetMs,
                        skipSegments = segments,
                        durationMs = totalDurMs,
                        danmakuEnabled = danmakuOn,
                        hasNextEpisode = nextEpisodeItem != null,
                        hasPreviousEpisode = prevEpisodeItem != null,
                    )
                }

                danmakuEngine = OsmDanmakuEngine(api, detail.id, info.playSessionId)
                coroutineScope.launch {
                    danmakuEngine?.timeline?.collect { tl -> _danmakuTimeline.value = tl }
                }

                val plan = activeSource.subtitleTranslation
                translationController = if (plan != null && plan.key.isNotBlank()) {
                    SubtitleTranslationController(api, detail.id, activeSource.id, info.playSessionId, plan.key)
                } else {
                    null
                }

                prepareStream(
                    item = detail,
                    source = activeSource,
                    playSessionId = info.playSessionId,
                    quality = _state.value.quality,
                    startPositionMs = resumeMs,
                    playWhenReady = true,
                )
                if (startWithAiTranslation) {
                    toggleAiSubtitleTranslation(true)
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "无法加载播放信息",
                    )
                }
            }
        }
    }

    private suspend fun prepareStream(
        item: MediaItem,
        source: OsmMediaSource,
        playSessionId: String,
        quality: PlaybackQuality,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        val endpoint = api.currentEndpoint()
        currentServerEndpoint = endpoint
        var transcodeUrl: String? = null
        var transcodeSessionId: String? = null
        var transcodeMethod: String? = null

        if (quality.isTranscoded) {
            val req = TranscodeRequest.build(
                mediaSourceId = source.id,
                playSessionId = playSessionId,
                quality = quality,
                positionSeconds = startPositionMs / 1000.0,
                audioStreamIndex = _state.value.selectedAudioIndex,
                embeddedSubtitleIndex = _state.value.selectedSubtitleIndex,
            )
            val resp = api.requestTranscode(item.id, req)
            if (resp.assistanceAllowed == false || resp.directStreamUrl.isNullOrBlank()) {
                _state.update { it.copy(notice = "服务器未开启转码，已回落原画播放", quality = PlaybackQuality.Original) }
            } else {
                transcodeUrl = resp.directStreamUrl
                transcodeSessionId = resp.sessionId
                transcodeMethod = resp.method
            }
        }

        val resolved = PlaybackAddressResolver.resolveVideoRequest(
            itemId = item.id,
            source = source,
            playSessionId = playSessionId,
            serverEndpoint = endpoint,
            accessToken = api.accessToken,
            identity = api.identity,
            transcodeDirectStreamUrl = transcodeUrl,
        )

        val sameOriginHeaders = api.identity.headers(api.accessToken)
        val effectiveSoftwareVideo = prefsStore.softwareVideoPreferred(scope) || softwareVideoFallbackActive
        currentStreamSoftwareVideo = effectiveSoftwareVideo
        releasePlayerOnly()
        val created = OsmExoPlayerFactory.create(
            context = context,
            subtitleView = subtitleViewRef,
            serverOrigin = endpoint,
            userAgent = api.identity.userAgent,
            sameOriginHeaders = sameOriginHeaders,
            softwareVideo = effectiveSoftwareVideo,
            softwareAudio = true,
            libassEnabled = _state.value.libassEnabled,
            durationMs = _state.value.durationMs,
        )
        created.subtitleOffsetClock.milliseconds = _state.value.subtitleOffsetMs
        createdPlayer = created

        val parsedUri = Uri.parse(resolved.url)
        val mediaItemBuilder = Media3Item.Builder().setUri(parsedUri)
        val isBlurayPlayback = transcodeUrl == null &&
            (source.isBlurayIso || OsmMediaSource.hasIsoExtension(resolved.url) || BlurayMediaSourceFactory.isIsoUri(parsedUri))
        if (isBlurayPlayback) {
            val blurayPlaylist = resolved.blurayPlaylist ?: -1
            val tagHeaders = if (resolved.isSameOriginServer) sameOriginHeaders else emptyMap()
            mediaItemBuilder.setTag(
                BlurayMediaSourceFactory.BlurayTag(
                    blurayPlaylist,
                    tagHeaders,
                    source.videoStream?.width ?: 0,
                    source.videoStream?.height ?: 0,
                ),
            )
        }

        // Attach external subtitle tracks
        val subConfigs = source.subtitleStreams
            .filter { it.isExternal }
            .mapNotNull { stream ->
                val url = PlaybackAddressResolver.resolveExternalSubtitleUrl(
                    stream = stream,
                    itemId = item.id,
                    mediaSourceId = source.id,
                    serverEndpoint = endpoint,
                    accessToken = api.accessToken,
                ) ?: return@mapNotNull null
                Media3Item.SubtitleConfiguration.Builder(Uri.parse(url))
                    .setId("ext-${stream.index}")
                    .setMimeType(subtitleMimeType(stream.codec))
                    .setLanguage(stream.language)
                    .setLabel(stream.formattedLabel)
                    .build()
            }
        if (subConfigs.isNotEmpty()) {
            mediaItemBuilder.setSubtitleConfigurations(subConfigs)
        }

        attachListeners(created.exoPlayer)

        created.exoPlayer.setMediaItem(mediaItemBuilder.build(), startPositionMs.coerceAtLeast(0L))
        created.exoPlayer.playWhenReady = playWhenReady
        created.exoPlayer.setPlaybackSpeed(_state.value.playbackSpeed)
        created.exoPlayer.prepare()

        _state.update {
            it.copy(
                isLoading = false,
                activeTranscodeSessionId = transcodeSessionId,
                transcodeMethod = transcodeMethod,
                diagnostic = it.diagnostic.copy(
                    deliveryMode = when {
                        transcodeUrl != null -> "转码 (${transcodeMethod ?: "Server"})"
                        isBlurayPlayback -> "蓝光 ISO 原盘"
                        resolved.isSameOriginServer -> "同源直链"
                        else -> "外链 302 直链"
                    },
                    bitrateMbps = (source.bitrate ?: 0L) / 1_000_000.0,
                ),
            )
        }

        reportStarted()
        startLoops()
    }

    private fun attachListeners(player: ExoPlayer) {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                _state.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = player.duration.takeIf { d -> d > 0 } ?: it.durationMs,
                    )
                }
                if (playbackState == Player.STATE_ENDED) {
                    coroutineScope.launch { reportStopped(playedToCompletion = true) }
                    if (nextEpisodeItem != null) {
                        playNextEpisode()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
                if (!isPlaying) {
                    directLinkRecovery.onPlaybackNotPlaying()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                applySelectedTracksToExo(player)
            }

            override fun onPlayerError(error: PlaybackException) {
                val isDirectPlay = _state.value.activeTranscodeSessionId == null
                if (shouldFallbackToSoftwareVideo(
                        error = error,
                        isSoftwareVideoActive = currentStreamSoftwareVideo,
                        hasAttemptedFallback = softwareVideoFallbackAttempted,
                        isServerTranscode = !isDirectPlay,
                    )
                ) {
                    val item = _state.value.item
                    val source = _state.value.activeSource
                    if (item != null && source != null) {
                        softwareVideoFallbackAttempted = true
                        softwareVideoFallbackActive = true
                        val resumePositionMs = player.currentPosition.takeIf { it > 0L }
                            ?: _state.value.positionMs.coerceAtLeast(0L)
                        val resumePlayWhenReady = player.playWhenReady
                        _state.update {
                            it.copy(
                                isBuffering = true,
                                errorMessage = null,
                                notice = SOFTWARE_FALLBACK_NOTICE,
                            )
                        }
                        coroutineScope.launch {
                            try {
                                prepareStream(
                                    item = item,
                                    source = source,
                                    playSessionId = _state.value.playSessionId,
                                    quality = _state.value.quality,
                                    startPositionMs = resumePositionMs,
                                    playWhenReady = resumePlayWhenReady,
                                )
                            } catch (e: Exception) {
                                _state.update {
                                    it.copy(
                                        isBuffering = false,
                                        errorMessage = "软解回退失败：${e.message ?: "请检查网络或切换转码"}",
                                    )
                                }
                            }
                        }
                        return
                    }
                }
                if (OsmDirectLinkRecovery.isEligibleDirectLinkError(error, currentServerEndpoint, isDirectPlay)) {
                    val now = System.currentTimeMillis()
                    val backoffMs = directLinkRecovery.recordRetry(now)
                    if (backoffMs != null) {
                        val resume = OsmDirectLinkRecovery.ResumeState(
                            positionMs = player.currentPosition.coerceAtLeast(0L),
                            playWhenReady = player.playWhenReady,
                            audioStreamIndex = _state.value.selectedAudioIndex,
                            subtitleStreamIndex = _state.value.selectedSubtitleIndex,
                            playbackSpeed = _state.value.playbackSpeed,
                        )
                        _state.update {
                            it.copy(
                                notice = OsmDirectLinkRecovery.RETRY_NOTICE,
                                diagnostic = it.diagnostic.copy(
                                    directLinkRetries = directLinkRecovery.retriesInWindow(now),
                                ),
                            )
                        }
                        coroutineScope.launch {
                            delay(backoffMs)
                            recoverDirectLink(resume)
                        }
                        return
                    }
                }
                _state.update {
                    it.copy(
                        isBuffering = false,
                        errorMessage = "播放出错：${error.errorCodeName} (${error.message ?: "请检查网络或切换转码"})",
                    )
                }
            }
        })

        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                val kind = classifyDecoder(decoderName)
                _state.update {
                    it.copy(diagnostic = it.diagnostic.copy(videoDecoderKind = kind, videoDecoderName = decoderName))
                }
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                _state.update {
                    it.copy(
                        diagnostic = it.diagnostic.copy(
                            videoCodec = format.sampleMimeType.orEmpty().removePrefix("video/").uppercase(),
                            width = format.width.coerceAtLeast(0),
                            height = format.height.coerceAtLeast(0),
                            fps = format.frameRate.takeIf { f -> f > 0f } ?: it.diagnostic.fps,
                        ),
                    )
                }
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                _state.update {
                    it.copy(diagnostic = it.diagnostic.copy(audioDecoderName = decoderName))
                }
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                _state.update {
                    it.copy(
                        diagnostic = it.diagnostic.copy(
                            audioCodec = format.sampleMimeType.orEmpty().removePrefix("audio/").uppercase(),
                            audioChannels = format.channelCount.coerceAtLeast(0),
                        ),
                    )
                }
            }

            override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) = Unit
        })
    }

    private suspend fun recoverDirectLink(resume: OsmDirectLinkRecovery.ResumeState) {
        val item = _state.value.item ?: return
        val sourceId = _state.value.activeSource?.id
        try {
            val freshInfo = api.fetchPlaybackInfo(item.id, _state.value.playSessionId.takeIf { it.isNotBlank() })
            val freshSource = freshInfo.mediaSources.firstOrNull { it.id == sourceId }
                ?: freshInfo.mediaSources.firstOrNull()
                ?: return
            _state.update {
                it.copy(
                    activeSource = freshSource,
                    playSessionId = freshInfo.playSessionId.ifBlank { it.playSessionId },
                    notice = null,
                )
            }
            prepareStream(
                item = item,
                source = freshSource,
                playSessionId = freshInfo.playSessionId.ifBlank { _state.value.playSessionId },
                quality = _state.value.quality,
                startPositionMs = resume.positionMs,
                playWhenReady = resume.playWhenReady,
            )
            exoPlayer?.setPlaybackSpeed(resume.playbackSpeed)
        } catch (e: Exception) {
            _state.update {
                it.copy(notice = null, errorMessage = "直链重拉失败：${e.message ?: "请重试"}")
            }
        }
    }

    private fun startLoops() {
        tickerJob?.cancel()
        tickerJob = coroutineScope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player != null) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it > 0 } ?: _state.value.durationMs
                    val buf = player.bufferedPosition.coerceAtLeast(0L)
                    if (player.isPlaying) {
                        directLinkRecovery.onPlaybackPlaying(System.currentTimeMillis())
                    }
                    val posSec = pos / 1000.0
                    val activeSeg = _state.value.skipSegments.firstOrNull { it.contains(posSec) }
                    val skipMode = accountPrefs()?.skipMode ?: prefsStore.localSkipMode(scope)
                    if (activeSeg != null && skipMode == SkipMode.AutoSkip) {
                        val key = "${activeSeg.kind}:${activeSeg.startSeconds}"
                        if (autoSkippedKeys.add(key)) {
                            skipSegment(activeSeg)
                        }
                    }
                    _state.update {
                        it.copy(
                            positionMs = pos,
                            durationMs = dur,
                            bufferedPositionMs = buf,
                            activeSkipSegment = if (skipMode == SkipMode.Disabled) null else activeSeg,
                        )
                    }
                    if (_state.value.danmakuEnabled) {
                        danmakuEngine?.ensureWindowLoaded(posSec)
                    }
                }
                delay(250L)
            }
        }

        heartbeatJob?.cancel()
        heartbeatJob = coroutineScope.launch {
            while (isActive) {
                delay(10_000L)
                reportProgress()
            }
        }

        chaptersJob?.cancel()
        chaptersJob = coroutineScope.launch {
            while (isActive) {
                delay(20_000L)
                val item = _state.value.item ?: continue
                val source = _state.value.activeSource ?: continue
                val live = runCatching { api.fetchLiveChapters(item.id, source.id, liveChaptersRevision) }.getOrNull()
                if (live != null && live.isChanged && live.chapters.isNotEmpty()) {
                    liveChaptersRevision = live.revision
                    val segments = SkipSegmentExtractor.extract(live.chapters, _state.value.durationMs / 1000.0)
                    _state.update { it.copy(skipSegments = segments) }
                }
            }
        }
    }

    // ==================== Controls ====================

    fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekTo(positionMs: Long) {
        exoPlayer?.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
    }

    fun seekBy(deltaMs: Long) {
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        seekTo((player.currentPosition + deltaMs).coerceIn(0L, dur))
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3.0f)
        exoPlayer?.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped, isLongPressBoost = false) }
    }

    fun setLongPressSpeedBoost(active: Boolean) {
        val target = if (active) 2.0f else _state.value.playbackSpeed
        exoPlayer?.setPlaybackSpeed(target)
        _state.update { it.copy(isLongPressBoost = active) }
    }

    fun skipSegment(segment: SkipSegment) {
        if (segment.kind == SkipSegmentKind.Outro && nextEpisodeItem != null) {
            playNextEpisode()
            return
        }
        seekTo((segment.endSeconds * 1000.0).toLong())
        _state.update { it.copy(notice = "已跳过${segment.title}", activeSkipSegment = null) }
    }

    fun selectQuality(quality: PlaybackQuality) {
        val item = _state.value.item ?: return
        val source = _state.value.activeSource ?: return
        val pos = exoPlayer?.currentPosition ?: _state.value.positionMs
        val playing = exoPlayer?.playWhenReady ?: true
        softwareVideoFallbackActive = false
        softwareVideoFallbackAttempted = false
        _state.update { it.copy(quality = quality, isLoading = true) }
        coroutineScope.launch {
            stopActiveTranscode()
            prepareStream(item, source, _state.value.playSessionId, quality, pos, playing)
        }
    }

    fun selectMediaSource(source: OsmMediaSource) {
        val item = _state.value.item ?: return
        val pos = exoPlayer?.currentPosition ?: _state.value.positionMs
        loadItem(item.id, preferredSourceId = source.id, startPositionMs = pos)
    }

    fun selectAudioStream(streamIndex: Int, lockForSeason: Boolean = false) {
        val source = _state.value.activeSource ?: return
        val item = _state.value.item
        val ordinal = TrackPreselector.audioOrdinalForIndex(source, streamIndex)
        if (lockForSeason && item != null) {
            val seasonKey = item.seasonId ?: item.seriesId
            if (!seasonKey.isNullOrBlank()) {
                prefsStore.setSeasonAudioLock(scope, seasonKey, ordinal)
                _state.update { it.copy(lockedSeasonAudioOrdinal = ordinal) }
            }
        }
        _state.update { it.copy(selectedAudioIndex = streamIndex) }
        exoPlayer?.let { applySelectedTracksToExo(it) }
    }

    fun clearSeasonAudioLock() {
        val item = _state.value.item ?: return
        val seasonKey = item.seasonId ?: item.seriesId ?: return
        prefsStore.setSeasonAudioLock(scope, seasonKey, null)
        _state.update { it.copy(lockedSeasonAudioOrdinal = null) }
    }

    fun selectSubtitleStream(streamIndex: Int?) {
        _state.update { it.copy(selectedSubtitleIndex = streamIndex, aiTranslationEnabled = false) }
        translationJob?.cancel()
        val item = _state.value.item
        val source = _state.value.activeSource
        if (item != null) {
            val titleId = item.seriesId ?: item.id
            val choice = if (streamIndex == null) {
                SubtitleChoice.Off
            } else {
                source?.subtitleStreams?.firstOrNull { it.index == streamIndex }?.let {
                    SubtitleChoice.Track(language = it.language, label = it.formattedLabel)
                }
            }
            prefsStore.setSubtitleChoice(scope, titleId, choice)
        }
        exoPlayer?.let { applySelectedTracksToExo(it) }
    }

    fun adjustSubtitleOffset(deltaMs: Int) {
        val next = (_state.value.subtitleOffsetMs + deltaMs).coerceIn(-30_000, 30_000)
        createdPlayer?.subtitleOffsetClock?.milliseconds = next
        _state.update { it.copy(subtitleOffsetMs = next) }
        val item = _state.value.item ?: return
        val source = _state.value.activeSource ?: return
        val sub = source.subtitleStreams.firstOrNull { it.index == _state.value.selectedSubtitleIndex }
        val key = sub?.subtitleOffsetKey ?: "sub-${sub?.index ?: 0}"
        coroutineScope.launch {
            runCatching { api.saveSubtitleOffset(item.id, source.id, key, next) }
        }
    }

    fun setSubtitleSizePercent(percent: Int) {
        val clamped = OsmSubtitleSizeHelper.clamp(percent)
        prefsStore.setSubtitleSizePercent(scope, clamped)
        OsmSubtitleSizeHelper.apply(subtitleViewRef, clamped)
        _state.update { it.copy(subtitleSizePercent = clamped) }
    }

    fun toggleLibass(enabled: Boolean) {
        prefsStore.setLibassEnabled(scope, enabled)
        _state.update { it.copy(libassEnabled = enabled) }
        val item = _state.value.item ?: return
        val source = _state.value.activeSource ?: return
        val pos = exoPlayer?.currentPosition ?: _state.value.positionMs
        val playing = exoPlayer?.playWhenReady ?: true
        coroutineScope.launch {
            prepareStream(item, source, _state.value.playSessionId, _state.value.quality, pos, playing)
        }
    }

    fun toggleAiSubtitleTranslation(enabled: Boolean) {
        _state.update { it.copy(aiTranslationEnabled = enabled) }
        translationJob?.cancel()
        val item = _state.value.item
        if (!enabled) {
            if (item != null && _state.value.selectedSubtitleIndex == null) {
                prefsStore.setSubtitleChoice(scope, item.seriesId ?: item.id, SubtitleChoice.Off)
            }
            return
        }
        val ctrl = translationController
        if (ctrl == null) {
            _state.update { it.copy(aiTranslationEnabled = false, notice = "当前片源未提供 AI 字幕翻译方案") }
            return
        }
        if (item != null) {
            prefsStore.setSubtitleChoice(scope, item.seriesId ?: item.id, SubtitleChoice.Translation)
        }
        _state.update { it.copy(selectedSubtitleIndex = null) }
        exoPlayer?.let { applySelectedTracksToExo(it) }
        translationJob = coroutineScope.launch {
            launch { ctrl.cues.collect { cues -> _state.update { it.copy(aiTranslatedCues = cues) } } }
            while (isActive && _state.value.aiTranslationEnabled && !ctrl.isComplete) {
                ctrl.poll(_state.value.positionMs)
                delay(4_000L)
            }
        }
    }

    fun toggleDanmaku(enabled: Boolean) {
        _state.update { it.copy(danmakuEnabled = enabled) }
        prefsStore.setDanmakuSwitch(scope, DanmakuSwitch(enabled, isSynced = false))
        coroutineScope.launch {
            val ok = runCatching { api.setDanmakuEnabled(enabled); true }.getOrDefault(false)
            prefsStore.setDanmakuSwitch(scope, DanmakuSwitch(enabled, isSynced = ok))
        }
    }

    fun setZoomMode(mode: VideoZoomMode) {
        prefsStore.setAutoCropBlackBars(scope, mode == VideoZoomMode.AutoCropBlackBars)
        _state.update { it.copy(zoomMode = mode) }
    }

    fun toggleDiagnosticHud(visible: Boolean) {
        prefsStore.setDiagnosticHudVisible(scope, visible)
        _state.update { it.copy(showDiagnosticHud = visible) }
    }

    fun playNextEpisode() {
        val next = nextEpisodeItem ?: return
        coroutineScope.launch { reportStopped(playedToCompletion = false) }
        loadItem(next.id)
    }

    fun playPreviousEpisode() {
        val prev = prevEpisodeItem ?: return
        coroutineScope.launch { reportStopped(playedToCompletion = false) }
        loadItem(prev.id)
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null) }
    }

    private fun applySelectedTracksToExo(player: ExoPlayer) {
        val audioIdx = _state.value.selectedAudioIndex
        val subIdx = _state.value.selectedSubtitleIndex
        val source = _state.value.activeSource ?: return
        val paramsBuilder = player.trackSelectionParameters.buildUpon()

        val groups = player.currentTracks.groups
        if (audioIdx != null) {
            val audioOrdinal = TrackPreselector.audioOrdinalForIndex(source, audioIdx) ?: 0
            val audioGroups = groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            audioGroups.getOrNull(audioOrdinal)?.let { group ->
                paramsBuilder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
            }
        }

        if (subIdx == null) {
            paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            val subOrdinal = source.subtitleStreams.indexOfFirst { it.index == subIdx }
            val textGroups = groups.filter { it.type == C.TRACK_TYPE_TEXT }
            val extId = "ext-$subIdx"
            val matchedGroup = textGroups.firstOrNull { g ->
                (0 until g.length).any { g.getTrackFormat(it).id == extId }
            } ?: textGroups.getOrNull(subOrdinal.coerceAtLeast(0))
            if (matchedGroup != null) {
                paramsBuilder.setOverrideForType(TrackSelectionOverride(matchedGroup.mediaTrackGroup, 0))
            }
        }
        player.trackSelectionParameters = paramsBuilder.build()
    }

    private fun buildReportPayload(playedToCompletion: Boolean? = null): PlaybackReportPayload? {
        val item = _state.value.item ?: return null
        val source = _state.value.activeSource ?: return null
        val posMs = exoPlayer?.currentPosition ?: _state.value.positionMs
        return PlaybackReportPayload(
            itemId = item.id,
            mediaSourceId = source.id,
            playSessionId = _state.value.playSessionId,
            positionTicks = posMs.coerceAtLeast(0L) * 10_000L,
            isPaused = exoPlayer?.isPlaying == false,
            audioStreamIndex = _state.value.selectedAudioIndex,
            subtitleStreamIndex = _state.value.selectedSubtitleIndex,
            playedToCompletion = playedToCompletion,
        )
    }

    private suspend fun reportStarted() {
        buildReportPayload()?.let { api.reportPlaybackStarted(it) }
    }

    private suspend fun reportProgress() {
        buildReportPayload()?.let { api.reportPlaybackProgress(it) }
    }

    suspend fun reportStopped(playedToCompletion: Boolean? = null) {
        val payload = buildReportPayload(playedToCompletion) ?: return
        val delivered = api.reportPlaybackStopped(payload)
        if (!delivered) {
            onUnsentStop(UnsentStop(payload.itemId, payload))
        }
    }

    private suspend fun stopActiveTranscode() {
        val sid = _state.value.activeTranscodeSessionId
        if (!sid.isNullOrBlank()) {
            _state.update { it.copy(activeTranscodeSessionId = null, transcodeMethod = null) }
            api.stopTranscode(sid)
        }
    }

    private fun releasePlayerOnly() {
        tickerJob?.cancel()
        heartbeatJob?.cancel()
        translationJob?.cancel()
        chaptersJob?.cancel()
        createdPlayer?.exoPlayer?.release()
        createdPlayer = null
    }

    fun release() {
        val sid = _state.value.activeTranscodeSessionId
        val payload = buildReportPayload()
        releasePlayerOnly()
        coroutineScope.launch {
            if (payload != null) {
                val ok = api.reportPlaybackStopped(payload)
                if (!ok) onUnsentStop(UnsentStop(payload.itemId, payload))
            }
            if (!sid.isNullOrBlank()) api.stopTranscode(sid)
        }
    }

    companion object {
        const val SOFTWARE_FALLBACK_NOTICE = "硬解异常，已切换软解播放"

        fun isVideoRendererDecodeError(error: PlaybackException): Boolean {
            val exoError = error as? ExoPlaybackException ?: return false
            if (exoError.type != ExoPlaybackException.TYPE_RENDERER) return false
            val isDecoderFailure = when (exoError.errorCode) {
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                -> true
                else -> false
            }
            if (!isDecoderFailure) return false
            val mime = exoError.rendererFormat?.sampleMimeType
            if (!mime.isNullOrBlank()) {
                return MimeTypes.isVideo(mime)
            }
            val rendererName = exoError.rendererName.orEmpty().lowercase()
            if (rendererName.contains("audio") || rendererName.contains("text") || rendererName.contains("subtitle")) {
                return false
            }
            return rendererName.contains("video")
        }

        fun shouldFallbackToSoftwareVideo(
            error: PlaybackException,
            isSoftwareVideoActive: Boolean,
            hasAttemptedFallback: Boolean,
            isServerTranscode: Boolean,
        ): Boolean {
            if (isSoftwareVideoActive || hasAttemptedFallback || isServerTranscode) return false
            return isVideoRendererDecodeError(error)
        }

        fun classifyDecoder(decoderName: String): DecoderKind {
            val lower = decoderName.lowercase()
            if (lower.isBlank()) return DecoderKind.Pending
            val isSoft = lower.contains("ffmpeg") ||
                lower.startsWith("c2.android.") ||
                lower.startsWith("omx.google.") ||
                lower.contains("sw") ||
                lower.contains("dav1d") ||
                lower.contains("libvpx")
            return if (isSoft) DecoderKind.Software else DecoderKind.Hardware
        }

        private fun subtitleMimeType(codec: String?): String = when ((codec ?: "").lowercase()) {
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            "pgs", "pgssub", "sup", "hdmv_pgs_subtitle" -> MimeTypes.APPLICATION_PGS
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }
}
