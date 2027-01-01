package com.onestopmedia.osm.player

import android.graphics.Color
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import org.junit.Assert.*
import org.junit.Test
import xyz.etkn.tv.BlurayMediaSourceFactory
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

    @Test
    fun blurayMediaSourceFactory_resolvesVideoDimensionsFromSpsOrFallbackAndNeverEmitsZero() {
        // Real H.264 1920x1080 Annex-B SPS (profile=66, 120x68 MBs, crop_bottom=4 -> 1920x1080)
        val h264Sps1080p = byteArrayOf(
            0x00, 0x00, 0x00, 0x01,
            0x67, 0x42, 0xC0.toByte(), 0x28, 0xF4.toByte(), 0x03, 0xC0.toByte(), 0x11, 0x3F, 0x2A,
        )
        // 1) Native returns 0x0, SPS provides 1920x1080 (takes priority over fallback)
        val fromAvcSps = BlurayMediaSourceFactory.buildTrackFormat(
            "osm-ts-4113-video/avc",
            C.TRACK_TYPE_VIDEO,
            MimeTypes.VIDEO_H264,
            null,
            0,
            0,
            0,
            0,
            Format.NO_VALUE,
            h264Sps1080p,
            2 * 1024 * 1024,
            1280,
            720,
        )
        assertEquals(1920, fromAvcSps.width)
        assertEquals(1080, fromAvcSps.height)

        // 3-byte start code Annex-B H.264 SPS also parses cleanly
        val h264Sps3Byte = h264Sps1080p.copyOfRange(1, h264Sps1080p.size)
        val dims3Byte = BlurayMediaSourceFactory.parseVideoDimensionsFromAnnexB(
            MimeTypes.VIDEO_H264,
            h264Sps3Byte,
            0,
            h264Sps3Byte.size,
        )
        assertNotNull(dims3Byte)
        assertEquals(1920, dims3Byte!![0])
        assertEquals(1080, dims3Byte[1])

        // 2) Native returns 0x0, HEVC SPS provides 3840x2160
        val hevcSps4k = buildAnnexBHevcSps(width = 3840, height = 2160)
        val fromHevcSps = BlurayMediaSourceFactory.buildTrackFormat(
            "osm-ts-4113-video/hevc",
            C.TRACK_TYPE_VIDEO,
            MimeTypes.VIDEO_H265,
            null,
            0,
            0,
            0,
            0,
            Format.NO_VALUE,
            hevcSps4k,
            2 * 1024 * 1024,
            0,
            0,
        )
        assertEquals(3840, fromHevcSps.width)
        assertEquals(2160, fromHevcSps.height)

        // 3) Native returns 0x0, initialization empty -> uses BlurayTag fallback 1920x1080
        val fromFallback = BlurayMediaSourceFactory.buildTrackFormat(
            "osm-ts-4113-video/avc",
            C.TRACK_TYPE_VIDEO,
            MimeTypes.VIDEO_H264,
            null,
            0,
            0,
            0,
            0,
            Format.NO_VALUE,
            ByteArray(0),
            2 * 1024 * 1024,
            1920,
            1080,
        )
        assertEquals(1920, fromFallback.width)
        assertEquals(1080, fromFallback.height)

        // 4) Native returns 0x0, initialization empty, no fallback -> MUST stay Format.NO_VALUE (-1), never 0
        val unresolved = BlurayMediaSourceFactory.buildTrackFormat(
            "osm-ts-4113-video/avc",
            C.TRACK_TYPE_VIDEO,
            MimeTypes.VIDEO_H264,
            null,
            0,
            0,
            0,
            0,
            Format.NO_VALUE,
            ByteArray(0),
            2 * 1024 * 1024,
            0,
            0,
        )
        assertEquals(Format.NO_VALUE, unresolved.width)
        assertEquals(Format.NO_VALUE, unresolved.height)
        assertNotEquals(0, unresolved.width)
        assertNotEquals(0, unresolved.height)
    }

    @Test
    fun blurayMediaSourceFactory_autoEnablesMainPlaylistForIsoUriWithoutTag() {
        val isoUri = org.mockito.Mockito.mock(Uri::class.java)
        org.mockito.Mockito.`when`(isoUri.path).thenReturn("/api/tv/Videos/item-1/stream.iso")
        val isoItem = MediaItem.Builder().setUri(isoUri).build()
        val resolvedTag = BlurayMediaSourceFactory.resolveBlurayTag(isoItem.localConfiguration)
        assertNotNull("URI ending with .iso must auto-enable Bluray source even without BlurayTag", resolvedTag)
        assertEquals(-1, resolvedTag!!.playlist)
        assertTrue(resolvedTag.sameOriginHeaders.isEmpty())

        // Explicit tag takes precedence
        val explicitTag = BlurayMediaSourceFactory.BlurayTag(6, mapOf("X-Emby-Token" to "tok"), 1920, 1080)
        val taggedItem = MediaItem.Builder().setUri(isoUri).setTag(explicitTag).build()
        val resolvedExplicit = BlurayMediaSourceFactory.resolveBlurayTag(taggedItem.localConfiguration)
        assertSame(explicitTag, resolvedExplicit)
        assertEquals(6, resolvedExplicit!!.playlist)
        assertEquals(1920, resolvedExplicit.fallbackVideoWidth)
        assertEquals(1080, resolvedExplicit.fallbackVideoHeight)

        // Non-ISO URI without tag must NOT trigger Bluray source
        val mkvUri = org.mockito.Mockito.mock(Uri::class.java)
        org.mockito.Mockito.`when`(mkvUri.path).thenReturn("/api/tv/Videos/item-2/stream.mkv")
        val mkvItem = MediaItem.Builder().setUri(mkvUri).build()
        assertNull(BlurayMediaSourceFactory.resolveBlurayTag(mkvItem.localConfiguration))
    }

    @Test
    fun softwareVideoFallback_triggersOnceForHardwareVideoDecoderErrorsOnly() {
        val avcFormat = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        val aacFormat = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()

        val initFailed = ExoPlaybackException.createForRenderer(
            RuntimeException("MediaCodec.configure failed"),
            "TvVideoRenderer",
            0,
            avcFormat,
            C.FORMAT_HANDLED,
            false,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )
        val queryFailed = ExoPlaybackException.createForRenderer(
            RuntimeException("Decoder query failed"),
            "TvVideoRenderer",
            0,
            avcFormat,
            C.FORMAT_HANDLED,
            false,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        )
        val decodeFailed = ExoPlaybackException.createForRenderer(
            RuntimeException("Decoding failed"),
            "TvVideoRenderer",
            0,
            avcFormat,
            C.FORMAT_HANDLED,
            false,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        val audioFailed = ExoPlaybackException.createForRenderer(
            RuntimeException("Audio init failed"),
            "FfmpegAudioRenderer",
            1,
            aacFormat,
            C.FORMAT_HANDLED,
            false,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )
        val sourceFailed = ExoPlaybackException.createForSource(
            IOException("Network error"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )

        // Eligible on first hardware video decode error in direct play
        assertTrue(OsmPlayerSession.shouldFallbackToSoftwareVideo(initFailed, isSoftwareVideoActive = false, hasAttemptedFallback = false, isServerTranscode = false))
        assertTrue(OsmPlayerSession.shouldFallbackToSoftwareVideo(queryFailed, isSoftwareVideoActive = false, hasAttemptedFallback = false, isServerTranscode = false))
        assertTrue(OsmPlayerSession.shouldFallbackToSoftwareVideo(decodeFailed, isSoftwareVideoActive = false, hasAttemptedFallback = false, isServerTranscode = false))

        // Must NOT loop once already attempted in this session
        assertFalse(OsmPlayerSession.shouldFallbackToSoftwareVideo(initFailed, isSoftwareVideoActive = false, hasAttemptedFallback = true, isServerTranscode = false))
        // Must NOT trigger if software video is already active
        assertFalse(OsmPlayerSession.shouldFallbackToSoftwareVideo(initFailed, isSoftwareVideoActive = true, hasAttemptedFallback = false, isServerTranscode = false))
        // Must NOT trigger during server transcode
        assertFalse(OsmPlayerSession.shouldFallbackToSoftwareVideo(initFailed, isSoftwareVideoActive = false, hasAttemptedFallback = false, isServerTranscode = true))
        // Must NOT trigger for audio renderer or source errors
        assertFalse(OsmPlayerSession.shouldFallbackToSoftwareVideo(audioFailed, isSoftwareVideoActive = false, hasAttemptedFallback = false, isServerTranscode = false))
        assertFalse(OsmPlayerSession.shouldFallbackToSoftwareVideo(sourceFailed, isSoftwareVideoActive = false, hasAttemptedFallback = false, isServerTranscode = false))
    }

    private fun buildAnnexBHevcSps(width: Int, height: Int): ByteArray {
        val bits = StringBuilder()
        fun writeBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bits.append(if (((value ushr i) and 1) != 0) '1' else '0')
            }
        }
        fun writeUe(value: Int) {
            val codeNum = value + 1
            val bitLen = 32 - Integer.numberOfLeadingZeros(codeNum)
            repeat(bitLen - 1) { bits.append('0') }
            writeBits(codeNum, bitLen)
        }

        // sps_video_parameter_set_id(4)=0, sps_max_sub_layers_minus1(3)=0, sps_temporal_id_nesting_flag(1)=1
        writeBits(0, 4)
        writeBits(0, 3)
        writeBits(1, 1)
        // profile_tier_level(1, 0): 12 bytes
        writeBits(0x01, 8) // profile_space=0, tier=0, profile_idc=1 (Main)
        writeBits(0x60000000, 32) // compatibility flags
        writeBits(0xB000, 16) // constraint flags hi
        writeBits(0x00000000, 32) // constraint flags lo
        writeBits(150, 8) // general_level_idc = Level 5.0
        writeUe(0) // sps_seq_parameter_set_id
        writeUe(1) // chroma_format_idc = 4:2:0
        writeUe(width) // pic_width_in_luma_samples
        writeUe(height) // pic_height_in_luma_samples
        writeBits(0, 1) // conformance_window_flag
        writeUe(0) // bit_depth_luma_minus8
        writeUe(0) // bit_depth_chroma_minus8
        writeUe(0) // log2_max_pic_order_cnt_lsb_minus4
        writeBits(0, 1) // sps_sub_layer_ordering_info_present_flag
        writeUe(1) // sps_max_dec_pic_buffering_minus1[0]
        writeUe(0) // sps_max_num_reorder_pics[0]
        writeUe(0) // sps_max_latency_increase_plus1[0]
        writeUe(0) // log2_min_luma_coding_block_size_minus3
        writeUe(0) // log2_diff_max_min_luma_coding_block_size
        writeUe(0) // log2_min_luma_transform_block_size_minus2
        writeUe(0) // log2_diff_max_min_luma_transform_block_size
        writeUe(0) // max_transform_hierarchy_depth_inter
        writeUe(0) // max_transform_hierarchy_depth_intra
        writeBits(0, 1) // scaling_list_enabled_flag
        writeBits(0, 1) // amp_enabled_flag
        writeBits(0, 1) // sample_adaptive_offset_enabled_flag
        writeBits(0, 1) // pcm_enabled_flag
        writeUe(0) // num_short_term_ref_pic_sets
        writeBits(0, 1) // long_term_ref_pics_present_flag
        writeBits(0, 1) // sps_temporal_mvp_enabled_flag
        writeBits(0, 1) // strong_intra_smoothing_enabled_flag
        writeBits(0, 1) // vui_parameters_present_flag
        writeBits(0, 1) // sps_extension_present_flag
        writeBits(1, 1) // rbsp_stop_one_bit
        while (bits.length % 8 != 0) bits.append('0')

        val rbsp = ByteArray(bits.length / 8) { i ->
            bits.substring(i * 8, i * 8 + 8).toInt(2).toByte()
        }
        // Prefix Annex-B start code + 2-byte HEVC SPS NAL header (type=33 -> 0x42, 0x01) + emulation prevention
        val out = mutableListOf<Byte>(0x00, 0x00, 0x00, 0x01, 0x42, 0x01)
        var zeroCount = 0
        for (b in rbsp) {
            val unsigned = b.toInt() and 0xFF
            if (zeroCount == 2 && unsigned <= 3) {
                out.add(0x03)
                zeroCount = 0
            }
            out.add(b)
            zeroCount = if (unsigned == 0) zeroCount + 1 else 0
        }
        return out.toByteArray()
    }
}
