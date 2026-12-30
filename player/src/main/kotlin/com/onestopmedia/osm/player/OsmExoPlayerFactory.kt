package com.onestopmedia.osm.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.SubtitleView
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import io.github.peerless2012.ass.media.factory.AssRenderersFactory
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Timeout
import xyz.etkn.tv.BlurayMediaSourceFactory
import xyz.etkn.tv.TvSubtitleDecoderFactory
import xyz.etkn.tv.TvSubtitleParserFactory
import xyz.etkn.tv.TvVideoRenderer
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * RenderersFactory integrating:
 * - Hardware MediaCodec video (`TvVideoRenderer` with Dolby Vision P7/8 base-layer compat)
 * - NextLib FFmpeg software video & audio fallback (`libetkn_media3ext.so`)
 * - Raw PGS bitmap subtitle decoding (`TvSubtitleDecoderFactory`)
 */
@OptIn(UnstableApi::class)
class OsmRenderersFactory(
    context: Context,
    private val softwareVideo: Boolean = false,
    private val softwareAudio: Boolean = true,
) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(if (softwareVideo) EXTENSION_RENDERER_MODE_PREFER else EXTENSION_RENDERER_MODE_ON)
    }

    @Suppress("DEPRECATION")
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val renderer = TextRenderer(output, outputLooper, TvSubtitleDecoderFactory())
        renderer.experimentalSetLegacyDecodingEnabled(true)
        out.add(renderer)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val first = out.size
        super.buildAudioRenderers(
            context,
            EXTENSION_RENDERER_MODE_OFF,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        out.add(if (softwareAudio) first else out.size, FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val hardwareOnly = MediaCodecSelector { mime, secure, tunneling ->
            mediaCodecSelector.getDecoderInfos(mime, secure, tunneling).filter { it.hardwareAccelerated }
        }
        val hardware = TvVideoRenderer(
            context,
            if (softwareVideo) mediaCodecSelector else hardwareOnly,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
        )
        val software = FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, 50)
        if (softwareVideo) {
            out.add(software)
            out.add(hardware)
        } else {
            out.add(hardware)
            out.add(software)
        }
    }
}

data class CreatedOsmPlayer(
    val exoPlayer: ExoPlayer,
    val assHandler: AssHandler?,
    val subtitleOffsetClock: SubtitleOffsetClock,
)

/**
 * Factory assembling the full OSM Android Media3 playback engine:
 * - OkHttp media client with strict cross-origin token stripping + unified UA
 * - Final redirected URL capture (`ResolvedUrlCause`) for 403 direct-link recovery
 * - NextLib FFmpeg soft-decode (`libetkn_media3ext.so`)
 * - libass ASS/SSA renderer (`ass-media:0.5.1`) + bundled `NotoSansSC-Regular.otf` fallback font
 * - Blu-ray `.iso` playback (`BlurayMediaSourceFactory` + `libetkn_bluray.so`)
 * - PGS bitmap subtitles + `SubtitleOffsetClock`
 */
@OptIn(UnstableApi::class)
object OsmExoPlayerFactory {
    fun buildMediaHttpClient(
        serverOrigin: String,
        userAgent: String,
        sameOriginHeaders: Map<String, String>,
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                val timeout = if (path.startsWith("/api/tv/Transcodes/") && path.endsWith(".ts")) 65 else 15
                chain.withReadTimeout(timeout, TimeUnit.SECONDS).proceed(chain.request())
            }
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val sameOrigin = serverOrigin.isNotBlank() &&
                    OsmUrlNormalizer.sameOrigin(req.url.toString(), serverOrigin)
                val builder = req.newBuilder()
                    .header("User-Agent", userAgent)
                    .removeHeader("Authorization")
                    .removeHeader("X-Emby-Token")
                    .removeHeader("X-MediaBrowser-Token")
                    .removeHeader("X-Emby-Authorization")
                    .removeHeader("Cookie")
                if (sameOrigin) {
                    sameOriginHeaders.forEach { (k, v) -> builder.header(k, v) }
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    fun httpDataSourceFactory(callFactory: Call.Factory, userAgent: String): DataSource.Factory {
        return DataSource.Factory {
            val finalUrl = AtomicReference<String?>()
            val tracking = Call.Factory { request -> TrackingCall(callFactory.newCall(request), finalUrl) }
            val delegate = OkHttpDataSource.Factory(tracking).setUserAgent(userAgent).createDataSource()
            TrackingHttpDataSource(delegate, finalUrl)
        }
    }

    fun ensureFallbackCjkFont(context: Context): File? = runCatching {
        val fontDir = File(context.cacheDir, "osm_ass_fonts").apply { mkdirs() }
        val target = File(fontDir, "NotoSansSC-Regular.otf")
        if (!target.exists() || target.length() == 0L) {
            context.assets.open("fonts/NotoSansSC-Regular.otf").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        target
    }.getOrNull()

    fun create(
        context: Context,
        subtitleView: SubtitleView?,
        serverOrigin: String,
        userAgent: String,
        sameOriginHeaders: Map<String, String>,
        softwareVideo: Boolean = false,
        softwareAudio: Boolean = true,
        libassEnabled: Boolean = true,
        durationMs: Long = 0L,
    ): CreatedOsmPlayer {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val bufferMb = if (am?.isLowRamDevice == true) 128 else 256
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(50_000, 120_000, 2_000, 5_000)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(12_000, false)
            .setTargetBufferBytes(bufferMb * 1024 * 1024)
            .build()

        val offsetClock = SubtitleOffsetClock(durationMs)
        val baseRenderers: RenderersFactory = OsmRenderersFactory(context, softwareVideo, softwareAudio)
        val assHandler: AssHandler? = if (libassEnabled) {
            ensureFallbackCjkFont(context)
            AssHandler(AssRenderType.OVERLAY_CANVAS, AssHandlerConfig(10_000, 64, 1920 * 1080))
        } else {
            null
        }

        val combinedRenderers = RenderersFactory { handler, videoListener, audioListener, textOutput, metadataOutput ->
            val factory = if (assHandler != null) AssRenderersFactory(assHandler, baseRenderers) else baseRenderers
            factory.createRenderers(handler, videoListener, audioListener, textOutput, metadataOutput)
                .map { offsetClock.wrap(it) }
                .toTypedArray()
        }

        val delegateParser: SubtitleParser.Factory =
            if (assHandler == null) DefaultSubtitleParserFactory() else AssSubtitleParserFactory(assHandler)
        val subtitleParserFactory: SubtitleParser.Factory = TvSubtitleParserFactory(delegateParser, false)
        val defaultExtractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM)
            .setSubtitleParserFactory(subtitleParserFactory)

        val extractorsFactory: ExtractorsFactory = if (assHandler != null) {
            ExtractorsFactory {
                val list = defaultExtractors.createExtractors()
                for (i in list.indices) {
                    if (list[i] is MatroskaExtractor) {
                        list[i] = AssMatroskaExtractor(subtitleParserFactory, assHandler)
                    }
                }
                list
            }
        } else {
            defaultExtractors
        }

        val mediaHttp = buildMediaHttpClient(serverOrigin, userAgent, sameOriginHeaders)
        val upstreamDataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory(mediaHttp, userAgent))
        val blurayHttpClient = mediaHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val mediaSourceFactory = BlurayMediaSourceFactory(
            upstreamDataSourceFactory,
            blurayHttpClient,
            userAgent,
            extractorsFactory,
            TvSubtitleParserFactory(delegateParser, true),
        )

        val player = ExoPlayer.Builder(context, combinedRenderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()

        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages("zh", "chi", "zho", "en")
            .setPreferredTextLanguages("zh", "chi", "zho", "en")
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()

        if (subtitleView != null) {
            OsmSubtitleStyleHelper.applyTransparentStyle(
                subtitleView,
                (subtitleView.getTag(R.id.subtitle_size_percent) as? Int) ?: 100,
            )
        }

        if (assHandler != null) {
            assHandler.init(player)
            if (subtitleView != null) {
                OsmSubtitleSizeHelper.bindAss(subtitleView, assHandler)
                val assView = AssSubtitleView(subtitleView.context, assHandler)
                subtitleView.addView(assView)
            }
        }

        return CreatedOsmPlayer(player, assHandler, offsetClock)
    }

    private class TrackingCall(
        private val delegate: Call,
        private val finalUrl: AtomicReference<String?>,
    ) : Call {
        override fun request(): Request = delegate.request()

        @Throws(IOException::class)
        override fun execute(): Response {
            val response = delegate.execute()
            finalUrl.set(response.request.url.toString())
            return response
        }

        override fun enqueue(responseCallback: Callback) {
            delegate.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = responseCallback.onFailure(call, e)
                override fun onResponse(call: Call, response: Response) {
                    finalUrl.set(response.request.url.toString())
                    responseCallback.onResponse(call, response)
                }
            })
        }

        override fun cancel() = delegate.cancel()
        override fun isExecuted(): Boolean = delegate.isExecuted()
        override fun isCanceled(): Boolean = delegate.isCanceled()
        override fun timeout(): Timeout = delegate.timeout()
        override fun clone(): Call = TrackingCall(delegate.clone(), finalUrl)
    }

    private class TrackingHttpDataSource(
        private val delegate: HttpDataSource,
        private val finalUrl: AtomicReference<String?>,
    ) : HttpDataSource {
        override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)

        @Throws(HttpDataSource.HttpDataSourceException::class)
        override fun open(dataSpec: DataSpec): Long {
            finalUrl.set(null)
            return try {
                delegate.open(dataSpec)
            } catch (error: HttpDataSource.InvalidResponseCodeException) {
                val resolved = finalUrl.get()
                if (!resolved.isNullOrBlank()) {
                    throw HttpDataSource.InvalidResponseCodeException(
                        error.responseCode,
                        error.responseMessage,
                        OsmDirectLinkRecovery.ResolvedUrlCause(resolved, error.cause),
                        error.headerFields,
                        error.dataSpec,
                        error.responseBody,
                    )
                }
                throw error
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = delegate.read(buffer, offset, length)
        override fun getUri(): Uri? = delegate.uri
        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
        override fun getResponseCode(): Int = delegate.responseCode
        override fun close() = delegate.close()
        override fun setRequestProperty(name: String, value: String) = delegate.setRequestProperty(name, value)
        override fun clearRequestProperty(name: String) = delegate.clearRequestProperty(name)
        override fun clearAllRequestProperties() = delegate.clearAllRequestProperties()
    }
}
