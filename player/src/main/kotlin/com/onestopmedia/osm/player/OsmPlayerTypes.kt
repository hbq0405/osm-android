package com.onestopmedia.osm.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MediaSource as OsmMediaSource
import com.onestopmedia.osm.core.model.MediaStream
import com.onestopmedia.osm.core.model.PlaybackQuality
import com.onestopmedia.osm.core.model.SkipSegment
import com.onestopmedia.osm.core.model.SubtitleTranslatedCue
import io.github.peerless2012.ass.media.AssHandler
import kotlin.math.abs

enum class DecoderKind(val label: String) {
    Pending("待检测"),
    Hardware("硬解"),
    Software("软解"),
}

enum class VideoZoomMode(val label: String) {
    Fit("自适应"),
    Fill("铺满屏幕"),
    AutoCropBlackBars("自动裁黑边"),
}

data class DiagnosticHudState(
    val videoDecoderKind: DecoderKind = DecoderKind.Pending,
    val videoDecoderName: String = "",
    val videoCodec: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val audioDecoderName: String = "",
    val audioCodec: String = "",
    val audioChannels: Int = 0,
    val deliveryMode: String = "直链播放",
    val bitrateMbps: Double = 0.0,
    val directLinkRetries: Int = 0,
)

data class PlayerUiState(
    val item: MediaItem? = null,
    val seriesItem: MediaItem? = null,
    val mediaSources: List<OsmMediaSource> = emptyList(),
    val activeSource: OsmMediaSource? = null,
    val playSessionId: String = "",
    val isLoading: Boolean = true,
    val isBuffering: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val isLongPressBoost: Boolean = false,
    val quality: PlaybackQuality = PlaybackQuality.Auto,
    val activeTranscodeSessionId: String? = null,
    val transcodeMethod: String? = null,
    val audioStreams: List<MediaStream> = emptyList(),
    val subtitleStreams: List<MediaStream> = emptyList(),
    val selectedAudioIndex: Int? = null,
    val selectedSubtitleIndex: Int? = null,
    val lockedSeasonAudioOrdinal: Int? = null,
    val subtitleOffsetMs: Int = 0,
    val subtitleSizePercent: Int = 100,
    val libassEnabled: Boolean = true,
    val aiTranslationEnabled: Boolean = false,
    val aiTranslatedCues: List<SubtitleTranslatedCue> = emptyList(),
    val skipSegments: List<SkipSegment> = emptyList(),
    val activeSkipSegment: SkipSegment? = null,
    val danmakuEnabled: Boolean = false,
    val zoomMode: VideoZoomMode = VideoZoomMode.AutoCropBlackBars,
    val blackBarCropScale: Float = 1f,
    val showDiagnosticHud: Boolean = false,
    val diagnostic: DiagnosticHudState = DiagnosticHudState(),
    val hasNextEpisode: Boolean = false,
    val hasPreviousEpisode: Boolean = false,
    val notice: String? = null,
    val errorMessage: String? = null,
)

/**
 * Subtitle time offset clock ported from `OSM-TV`'s `SubtitleOffsetClock.java`.
 * Shifts both Media3 `TextRenderer` and `AssRenderer` timestamps by `milliseconds`.
 */
@OptIn(UnstableApi::class)
class SubtitleOffsetClock(durationMs: Long = 0L) {
    @Volatile
    var milliseconds: Int = 0
    private val durationUs: Long = durationMs * 1000L

    fun positionUs(value: Long): Long = value - milliseconds * 1000L

    fun wrap(renderer: Renderer): Renderer {
        if (renderer.trackType != C.TRACK_TYPE_TEXT && renderer.name != "AssRenderer") return renderer
        return object : ForwardingRenderer(renderer) {
            private var streamOffsetUs = 0L

            override fun enable(
                configuration: RendererConfiguration,
                formats: Array<Format>,
                stream: SampleStream,
                positionUs: Long,
                joining: Boolean,
                mayRenderStartOfStream: Boolean,
                startPositionUs: Long,
                offsetUs: Long,
                mediaPeriodId: MediaSource.MediaPeriodId,
            ) {
                streamOffsetUs = offsetUs
                super.enable(
                    configuration,
                    formats,
                    stream,
                    positionUs(positionUs),
                    joining,
                    mayRenderStartOfStream,
                    startPositionUs,
                    offsetUs,
                    mediaPeriodId,
                )
            }

            override fun replaceStream(
                formats: Array<Format>,
                stream: SampleStream,
                startPositionUs: Long,
                offsetUs: Long,
                mediaPeriodId: MediaSource.MediaPeriodId,
            ) {
                streamOffsetUs = offsetUs
                super.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
            }

            override fun resetPosition(positionUs: Long) {
                super.resetPosition(positionUs(positionUs))
            }

            @Throws(ExoPlaybackException::class)
            override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                if (renderer is TextRenderer && renderer.isCurrentStreamFinal && durationUs > 0) {
                    renderer.setFinalStreamEndPositionUs(positionUs(streamOffsetUs + durationUs))
                }
                super.render(positionUs(positionUs), elapsedRealtimeUs)
            }
        }
    }
}

/**
 * Transparent outlined caption style helper (matching `OSM-TV`'s `TvPlayerFactory.java`)
 * so text subtitles (SRT/VTT/etc.) never display Media3's default opaque black box,
 * without interfering with `ass-media` libass rendering or PGS bitmap subtitles.
 */
@OptIn(UnstableApi::class)
object OsmSubtitleStyleHelper {
    val EDGE_OUTLINE_COLOR: Int = Color.argb(230, 0, 0, 0)

    fun createTransparentCaptionStyle(): CaptionStyleCompat = CaptionStyleCompat(
        Color.WHITE,
        Color.TRANSPARENT,
        Color.TRANSPARENT,
        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
        EDGE_OUTLINE_COLOR,
        Typeface.DEFAULT_BOLD,
    )

    fun applyTransparentStyle(view: SubtitleView?, sizePercent: Int = 100) {
        if (view == null) return
        view.setStyle(createTransparentCaptionStyle())
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        OsmSubtitleSizeHelper.apply(view, sizePercent)
    }
}

/**
 * Subtitle font-size & PGS bitmap scaling helper ported from `OSM-TV`'s `SubtitleSize.java`.
 */
@OptIn(UnstableApi::class)
object OsmSubtitleSizeHelper {
    fun clamp(percent: Int): Int = percent.coerceIn(50, 200)

    fun bindAss(view: SubtitleView, handler: AssHandler) {
        view.setTag(R.id.subtitle_ass_handler, handler)
        val original = handler.renderCallback
        handler.renderCallback = { render ->
            val pct = view.getTag(R.id.subtitle_size_percent) as? Int ?: 100
            render?.setFontScale(clamp(pct) / 100f)
            original?.invoke(render)
        }
    }

    fun apply(view: SubtitleView?, percent: Int) {
        if (view == null) return
        val clamped = clamp(percent)
        view.setTag(R.id.subtitle_size_percent, clamped)
        val scale = clamped / 100f
        view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        val handler = view.getTag(R.id.subtitle_ass_handler) as? AssHandler
        handler?.render?.setFontScale(scale)
    }

    fun scaleBitmapCues(cues: List<Cue>, percent: Int): List<Cue> {
        val clamped = clamp(percent)
        if (clamped == 100) return cues
        var left = 1f
        var top = 1f
        var right = 0f
        var bottom = 0f
        for (cue in cues) {
            if (isBitmapCue(cue)) {
                val x = cue.position - anchor(cue.positionAnchor) * cue.size
                val y = cue.line - anchor(cue.lineAnchor) * cue.bitmapHeight
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x + cue.size)
                bottom = maxOf(bottom, y + cue.bitmapHeight)
            }
        }
        if (right <= left || bottom <= top) return cues
        val scale = minOf(clamped / 100f, minOf(1f / (right - left), 1f / (bottom - top)))
        val center = (left + right) / 2f
        val half = (right - left) * scale / 2f
        val shift = center.coerceIn(half, 1f - half) - center
        val base = bottom.coerceIn((bottom - top) * scale, 1f)
        return cues.map { cue ->
            if (!isBitmapCue(cue)) {
                cue
            } else {
                cue.buildUpon()
                    .setPosition(center + (cue.position - center) * scale + shift)
                    .setLine(base + (cue.line - bottom) * scale, Cue.LINE_TYPE_FRACTION)
                    .setSize(cue.size * scale)
                    .setBitmapHeight(cue.bitmapHeight * scale)
                    .build()
            }
        }
    }

    private fun isBitmapCue(cue: Cue): Boolean =
        cue.bitmap != null && cue.lineType == Cue.LINE_TYPE_FRACTION &&
            cue.position != Cue.DIMEN_UNSET && cue.size > 0f && cue.bitmapHeight > 0f

    private fun anchor(anchor: Int): Float = when (anchor) {
        Cue.ANCHOR_TYPE_END -> 1f
        Cue.ANCHOR_TYPE_MIDDLE -> 0.5f
        else -> 0f
    }
}

/**
 * Detects horizontal letterbox black bars on preview frames or widescreen streams so landscape
 * playback smoothly crops top/bottom bars (aligned with `osm-ios`'s `OSMPlayerSession+BlackBars.swift`).
 */
object OsmBlackBarDetector {
    fun detectVerticalCropScale(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return 1f
        val maxScan = (h * 0.24f).toInt()
        var topBar = 0
        for (y in 0 until maxScan) {
            if (isBlackRow(bitmap, y, w)) topBar++ else break
        }
        var bottomBar = 0
        for (y in (h - 1) downTo (h - maxScan)) {
            if (isBlackRow(bitmap, y, w)) bottomBar++ else break
        }
        val symBar = minOf(topBar, bottomBar)
        val barFraction = (symBar * 2f) / h.toFloat()
        if (barFraction < 0.08f || barFraction > 0.36f) return 1f
        return (1f / (1f - barFraction)).coerceIn(1f, 1.42f)
    }

    private fun isBlackRow(bitmap: Bitmap, y: Int, w: Int): Boolean {
        val step = maxOf(1, w / 24)
        var x = step
        while (x < w - step) {
            val px = bitmap.getPixel(x, y)
            val luma = (0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px))
            if (luma > 20.0) return false
            x += step
        }
        return true
    }

    fun aspectCropScale(videoWidth: Int, videoHeight: Int, containerWidth: Int, containerHeight: Int): Float {
        if (videoWidth <= 0 || videoHeight <= 0 || containerWidth <= 0 || containerHeight <= 0) return 1f
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val screenAspect = containerWidth.toFloat() / containerHeight.toFloat()
        if (screenAspect <= videoAspect) return 1f
        // For ultra-wide phones playing 2.39:1 encoded inside 16:9 or 16:9 content, cap gentle crop.
        return (screenAspect / videoAspect).coerceIn(1f, 1.38f)
    }
}

/**
 * Android Picture-in-Picture params builder with auto-enter and play/pause/next RemoteActions.
 */
object OsmPipController {
    const val ACTION_PIP_CONTROL = "com.onestopmedia.osm.android.PIP_CONTROL"
    const val EXTRA_CONTROL_TYPE = "control_type"
    const val CONTROL_TOGGLE_PLAY = 1
    const val CONTROL_NEXT = 2

    fun buildParams(
        activity: Activity,
        videoWidth: Int,
        videoHeight: Int,
        isPlaying: Boolean,
        hasNextEpisode: Boolean,
        autoEnter: Boolean = true,
    ): PictureInPictureParams {
        val aspect = if (videoWidth > 0 && videoHeight > 0) {
            val ratio = (videoWidth.toFloat() / videoHeight.toFloat()).coerceIn(0.42f, 2.38f)
            Rational((ratio * 1000).toInt(), 1000)
        } else {
            Rational(16, 9)
        }

        val actions = mutableListOf<RemoteAction>()
        val toggleIntent = PendingIntent.getBroadcast(
            activity,
            CONTROL_TOGGLE_PLAY,
            Intent(ACTION_PIP_CONTROL).setPackage(activity.packageName).putExtra(EXTRA_CONTROL_TYPE, CONTROL_TOGGLE_PLAY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        actions += RemoteAction(
            Icon.createWithResource(
                activity,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            ),
            if (isPlaying) "暂停" else "播放",
            if (isPlaying) "暂停播放" else "继续播放",
            toggleIntent,
        )
        if (hasNextEpisode) {
            val nextIntent = PendingIntent.getBroadcast(
                activity,
                CONTROL_NEXT,
                Intent(ACTION_PIP_CONTROL).setPackage(activity.packageName).putExtra(EXTRA_CONTROL_TYPE, CONTROL_NEXT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            actions += RemoteAction(
                Icon.createWithResource(activity, android.R.drawable.ic_media_next),
                "下一集",
                "播放下一集",
                nextIntent,
            )
        }

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(actions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }
}

/**
 * Keeps a lossless music track ExoPlayer synced to an MV video player timeline (`offsetMs`).
 */
class OsmMusicVideoAudioSync(
    private val videoPlayer: ExoPlayer,
    private val audioPlayer: ExoPlayer,
    private val offsetMs: Long = 0L,
) {
    fun sync(toleranceMs: Long = 120L) {
        val targetAudioMs = (videoPlayer.currentPosition + offsetMs).coerceAtLeast(0L)
        if (abs(audioPlayer.currentPosition - targetAudioMs) > toleranceMs) {
            audioPlayer.seekTo(targetAudioMs)
        }
        val shouldPlay = videoPlayer.isPlaying
        if (audioPlayer.playWhenReady != shouldPlay) {
            audioPlayer.playWhenReady = shouldPlay
        }
    }

    fun release() {
        audioPlayer.release()
    }
}

/**
 * Decides whether a music container/codec is natively supported by Media3 or needs OSM FLAC fallback.
 */
object OsmAudioTrackResolver {
    private val unsupportedContainers = setOf("ape", "dsf", "dff", "dsd", "wv", "tak", "tta")

    fun needsServerFlacFallback(container: String?, codec: String?): Boolean {
        val c = (container ?: "").lowercase()
        val k = (codec ?: "").lowercase()
        return c in unsupportedContainers || k.contains("dsd") || k.contains("ape") || k.contains("tak")
    }
}
