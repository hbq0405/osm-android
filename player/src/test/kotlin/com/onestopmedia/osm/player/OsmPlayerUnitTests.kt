package com.onestopmedia.osm.player

import android.graphics.Color
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(UnstableApi::class)
class OsmPlayerUnitTests {

    @Test
    fun directLinkRecovery_retriesOnCrossOrigin403AndResetsAfterStablePlayback() {
        val recovery = OsmDirectLinkRecovery()

        assertEquals(300L, recovery.recordRetry(1_000L))
        assertEquals(800L, recovery.recordRetry(5_000L))
        assertNull("3rd retry within 30s window must be rejected", recovery.recordRetry(10_000L))

        // After 10s of stable playback, retry budget resets
        recovery.onPlaybackPlaying(11_000L)
        recovery.onPlaybackPlaying(21_500L)
        assertEquals(0, recovery.retriesInWindow(21_500L))
        assertEquals(300L, recovery.recordRetry(22_000L))
    }

    @Test
    fun directLinkRecovery_eligibilityMatches115CrossOrigin403Only() {
        val server = "https://media.example.com"
        val reqUrl = "https://media.example.com/api/tv/Videos/1/stream?Static=true"
        val cdnUrl = "https://cdn115.example.net/dl/video.mkv?t=expired"

        assertTrue(OsmDirectLinkRecovery.isEligibleDirectLinkError(403, reqUrl, cdnUrl, server, directPlay = true))
        assertTrue(OsmDirectLinkRecovery.isEligibleDirectLinkError(401, reqUrl, cdnUrl, server, directPlay = true))
        assertTrue(OsmDirectLinkRecovery.isEligibleDirectLinkError(410, reqUrl, cdnUrl, server, directPlay = true))
        assertFalse(OsmDirectLinkRecovery.isEligibleDirectLinkError(404, reqUrl, cdnUrl, server, directPlay = true))
        assertFalse("Transcode mode must not trigger direct-link recovery", OsmDirectLinkRecovery.isEligibleDirectLinkError(403, reqUrl, cdnUrl, server, directPlay = false))
        assertFalse("Subtitle paths must not trigger recovery", OsmDirectLinkRecovery.isEligibleDirectLinkError(403, reqUrl, "https://cdn115.example.net/sub.ass", server, directPlay = true))
        assertFalse("HLS manifest must not trigger recovery", OsmDirectLinkRecovery.isEligibleDirectLinkError(403, reqUrl, "https://cdn115.example.net/index.m3u8", server, directPlay = true))
        assertFalse("Same-origin 403 must not trigger recovery", OsmDirectLinkRecovery.isEligibleDirectLinkError(403, reqUrl, reqUrl, server, directPlay = true))

        // Verify ResolvedUrlCause extraction from nested InvalidResponseCodeException
        val mockUri = org.mockito.Mockito.mock(Uri::class.java)
        org.mockito.Mockito.`when`(mockUri.toString()).thenReturn(reqUrl)
        val spec = DataSpec(mockUri)
        val crossOriginCause = OsmDirectLinkRecovery.ResolvedUrlCause(cdnUrl, IOException("403"))
        val cross403 = HttpDataSource.InvalidResponseCodeException(403, "Forbidden", crossOriginCause, emptyMap(), spec, ByteArray(0))
        assertEquals(cdnUrl, OsmDirectLinkRecovery.failedUrl(cross403))
        assertTrue(OsmDirectLinkRecovery.isEligibleDirectLinkError(cross403, server, directPlay = true))
    }

    @Test
    fun decoderClassification_accuratelyDistinguishesHardwareAndSoftware() {
        assertEquals(DecoderKind.Pending, OsmPlayerSession.classifyDecoder(""))
        assertEquals(DecoderKind.Hardware, OsmPlayerSession.classifyDecoder("c2.qti.hevc.decoder"))
        assertEquals(DecoderKind.Hardware, OsmPlayerSession.classifyDecoder("c2.mtk.avc.decoder"))
        assertEquals(DecoderKind.Software, OsmPlayerSession.classifyDecoder("c2.android.hevc.decoder"))
        assertEquals(DecoderKind.Software, OsmPlayerSession.classifyDecoder("OMX.google.h264.decoder"))
        assertEquals(DecoderKind.Software, OsmPlayerSession.classifyDecoder("ffmpeg-hevc"))
    }

    @Test
    fun subtitleOffsetAndAudioFallbackResolver() {
        val clock = SubtitleOffsetClock(120_000L)
        clock.milliseconds = 500
        assertEquals(9_500_000L, clock.positionUs(10_000_000L))
        assertEquals(50, OsmSubtitleSizeHelper.clamp(10))
        assertEquals(200, OsmSubtitleSizeHelper.clamp(400))

        assertTrue(OsmAudioTrackResolver.needsServerFlacFallback("ape", "ape"))
        assertTrue(OsmAudioTrackResolver.needsServerFlacFallback("dsf", "dsd_lsbf"))
        assertFalse(OsmAudioTrackResolver.needsServerFlacFallback("flac", "flac"))
        assertFalse(OsmAudioTrackResolver.needsServerFlacFallback("mp3", "mp3"))
    }

    @Test
    fun subtitleStyleHelper_createsTransparentOutlinedCaptionStyleAndConfiguresSubtitleView() {
        val style = OsmSubtitleStyleHelper.createTransparentCaptionStyle()
        assertEquals(Color.WHITE, style.foregroundColor)
        assertEquals(Color.TRANSPARENT, style.backgroundColor)
        assertEquals(Color.TRANSPARENT, style.windowColor)
        assertEquals(CaptionStyleCompat.EDGE_TYPE_OUTLINE, style.edgeType)
        assertEquals(OsmSubtitleStyleHelper.EDGE_OUTLINE_COLOR, style.edgeColor)

        val mockView = org.mockito.Mockito.mock(SubtitleView::class.java)
        OsmSubtitleStyleHelper.applyTransparentStyle(mockView, sizePercent = 120)
        org.mockito.Mockito.verify(mockView).setStyle(org.mockito.ArgumentMatchers.any(CaptionStyleCompat::class.java))
        org.mockito.Mockito.verify(mockView, org.mockito.Mockito.atLeastOnce()).setApplyEmbeddedStyles(false)
        org.mockito.Mockito.verify(mockView, org.mockito.Mockito.atLeastOnce()).setApplyEmbeddedFontSizes(false)
    }
}
