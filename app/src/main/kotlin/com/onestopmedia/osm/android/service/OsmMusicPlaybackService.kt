package com.onestopmedia.osm.android.service

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MusicLyricLine
import com.onestopmedia.osm.core.model.MusicQueueState
import com.onestopmedia.osm.core.model.MusicRepeatMode
import com.onestopmedia.osm.core.network.OsmApiClient
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.player.OsmAudioTrackResolver
import com.onestopmedia.osm.player.OsmExoPlayerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Background Media3 `MediaSessionService` providing Android lock-screen, notification shade,
 * and Bluetooth/headset media controls for OSM Music playback.
 */
class OsmMusicPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = SharedMusicPlayerHolder.getOrCreatePlayer(this)
        mediaSession = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }
}

@OptIn(UnstableApi::class)
object SharedMusicPlayerHolder {
    @Volatile
    private var player: ExoPlayer? = null

    fun getOrCreatePlayer(context: Context): ExoPlayer {
        return player ?: synchronized(this) {
            player ?: ExoPlayer.Builder(context.applicationContext)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .build()
                .also { player = it }
        }
    }
}

data class MusicPlayerUiState(
    val queueState: MusicQueueState = MusicQueueState(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val lyrics: List<MusicLyricLine> = emptyList(),
    val usingFlacFallback: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Manages OSM Music queue, lyrics sync, and automatic FLAC transcode fallback for unsupported formats.
 */
@OptIn(UnstableApi::class)
class MusicPlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val apiProvider: () -> OsmApiClient?,
) {
    private val _state = MutableStateFlow(MusicPlayerUiState())
    val state: StateFlow<MusicPlayerUiState> = _state.asStateFlow()

    private var activePlayer: ExoPlayer? = null
    private var progressJob: Job? = null
    private var triedFallbackForCurrent = false

    fun playTracks(tracks: List<MediaItem>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        _state.update {
            it.copy(
                queueState = it.queueState.copy(queue = tracks, currentIndex = safeIdx),
                errorMessage = null,
            )
        }
        startCurrentTrack(forceFlacFallback = false)
    }

    fun playNext(userInitiated: Boolean = true) {
        val next = _state.value.queueState.nextIndex(userInitiated) ?: return
        _state.update { it.copy(queueState = it.queueState.copy(currentIndex = next)) }
        startCurrentTrack(forceFlacFallback = false)
    }

    fun playPrevious() {
        val prev = _state.value.queueState.previousIndex() ?: return
        _state.update { it.copy(queueState = it.queueState.copy(currentIndex = prev)) }
        startCurrentTrack(forceFlacFallback = false)
    }

    fun selectQueueIndex(index: Int) {
        val q = _state.value.queueState.queue
        if (index !in q.indices) return
        _state.update { it.copy(queueState = it.queueState.copy(currentIndex = index)) }
        startCurrentTrack(forceFlacFallback = false)
    }

    fun togglePlayPause() {
        val p = activePlayer ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    fun seekTo(positionMs: Long) {
        activePlayer?.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
    }

    fun cycleRepeatMode() {
        val modes = MusicRepeatMode.entries
        val next = modes[(modes.indexOf(_state.value.queueState.repeatMode) + 1) % modes.size]
        _state.update { it.copy(queueState = it.queueState.copy(repeatMode = next)) }
    }

    fun stopAndClear() {
        progressJob?.cancel()
        activePlayer?.stop()
        activePlayer?.clearMediaItems()
        _state.value = MusicPlayerUiState()
    }

    private fun startCurrentTrack(forceFlacFallback: Boolean) {
        val track = _state.value.queueState.currentTrack ?: return
        val api = apiProvider() ?: return
        triedFallbackForCurrent = forceFlacFallback

        scope.launch {
            _state.update {
                it.copy(
                    isBuffering = true,
                    lyrics = emptyList(),
                    usingFlacFallback = forceFlacFallback,
                    errorMessage = null,
                )
            }
            try {
                val endpoint = api.currentEndpoint()
                val info = runCatching { api.fetchPlaybackInfo(track.id) }.getOrNull()
                val source = info?.mediaSources?.firstOrNull() ?: track.mediaSources?.firstOrNull()
                val needsFlac = forceFlacFallback || OsmAudioTrackResolver.needsServerFlacFallback(
                    source?.container,
                    source?.audioStreams?.firstOrNull()?.codec,
                )
                val resolved = PlaybackAddressResolver.resolveAudioRequest(
                    itemId = track.id,
                    source = source,
                    serverEndpoint = endpoint,
                    accessToken = api.accessToken,
                    identity = api.identity,
                    fallbackFlacTranscode = needsFlac,
                )
                val artUrl = PlaybackAddressResolver.itemImageUrl(track, endpoint, api.accessToken, maxWidth = 512)
                val player = ensurePlayer(endpoint, api)
                val media3Item = Media3Item.Builder()
                    .setMediaId(track.id)
                    .setUri(Uri.parse(resolved.url))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(track.name)
                            .setArtist(track.artists?.joinToString(" / ") ?: track.albumArtist.orEmpty())
                            .setAlbumTitle(track.album.orEmpty())
                            .apply { artUrl?.let { setArtworkUri(Uri.parse(it)) } }
                            .build(),
                    )
                    .build()

                val mediaHttp = OsmExoPlayerFactory.buildMediaHttpClient(
                    serverOrigin = endpoint,
                    userAgent = api.identity.userAgent,
                    sameOriginHeaders = api.identity.headers(api.accessToken),
                )
                val dsFactory = DefaultDataSource.Factory(
                    context,
                    OsmExoPlayerFactory.httpDataSourceFactory(mediaHttp, api.identity.userAgent),
                )
                val mediaSource = DefaultMediaSourceFactory(dsFactory).createMediaSource(media3Item)
                player.setMediaSource(mediaSource)
                player.prepare()
                player.playWhenReady = true
                _state.update { it.copy(usingFlacFallback = needsFlac) }

                // Fetch lyrics concurrently
                val lyricsResp = runCatching { api.fetchMusicLyrics(track.id, source?.id) }.getOrNull()
                _state.update { it.copy(lyrics = lyricsResp?.parsedLines().orEmpty()) }
                startProgressLoop()
            } catch (e: Exception) {
                _state.update {
                    it.copy(isBuffering = false, errorMessage = e.message ?: "无法播放歌曲")
                }
            }
        }
    }

    private fun ensurePlayer(endpoint: String, api: OsmApiClient): ExoPlayer {
        val existing = activePlayer
        if (existing != null) return existing
        val player = SharedMusicPlayerHolder.getOrCreatePlayer(context)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _state.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = player.duration.takeIf { d -> d > 0 } ?: it.durationMs,
                    )
                }
                if (playbackState == Player.STATE_ENDED) {
                    playNext(userInitiated = false)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!triedFallbackForCurrent) {
                    triedFallbackForCurrent = true
                    startCurrentTrack(forceFlacFallback = true)
                } else {
                    _state.update { it.copy(isBuffering = false, errorMessage = "音频解码失败：${error.errorCodeName}") }
                }
            }
        })
        activePlayer = player
        return player
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val p = activePlayer
                if (p != null) {
                    _state.update {
                        it.copy(
                            positionMs = p.currentPosition.coerceAtLeast(0L),
                            durationMs = p.duration.takeIf { d -> d > 0 } ?: it.durationMs,
                        )
                    }
                }
                delay(300L)
            }
        }
    }
}
