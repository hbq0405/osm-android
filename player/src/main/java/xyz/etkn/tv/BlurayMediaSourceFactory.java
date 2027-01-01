package xyz.etkn.tv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.NalUnitUtil;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.text.SubtitleParser;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import okhttp3.OkHttpClient;

/**
 * MediaSource.Factory supporting Blu-ray `.iso` playback via `libetkn_bluray.so`
 * when `MediaItem.localConfiguration.tag` is a `BlurayTag` or the URI path ends with `.iso`.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class BlurayMediaSourceFactory implements MediaSource.Factory {
    public static final class BlurayTag {
        public final int playlist;
        public final Map<String, String> sameOriginHeaders;
        public final int fallbackVideoWidth;
        public final int fallbackVideoHeight;

        public BlurayTag(int playlist, Map<String, String> sameOriginHeaders) {
            this(playlist, sameOriginHeaders, 0, 0);
        }

        public BlurayTag(
                int playlist,
                Map<String, String> sameOriginHeaders,
                int fallbackVideoWidth,
                int fallbackVideoHeight
        ) {
            this.playlist = playlist;
            this.sameOriginHeaders = sameOriginHeaders == null ? Collections.emptyMap() : sameOriginHeaders;
            this.fallbackVideoWidth = Math.max(0, fallbackVideoWidth);
            this.fallbackVideoHeight = Math.max(0, fallbackVideoHeight);
        }
    }

    private final DataSource.Factory upstream;
    private final OkHttpClient httpClient;
    private final String userAgent;
    private final ExtractorsFactory extractors;
    private final SubtitleParser.Factory subtitles;
    private final DefaultMediaSourceFactory ordinary;

    public BlurayMediaSourceFactory(
            DataSource.Factory upstream,
            OkHttpClient httpClient,
            String userAgent,
            ExtractorsFactory extractors,
            SubtitleParser.Factory subtitles
    ) {
        this.upstream = upstream;
        this.httpClient = httpClient;
        this.userAgent = userAgent;
        this.extractors = extractors;
        this.subtitles = subtitles;
        this.ordinary = new DefaultMediaSourceFactory(upstream, extractors)
                .setSubtitleParserFactory(subtitles);
    }

    public static boolean isIsoUri(Uri uri) {
        if (uri == null) return false;
        String path = uri.getPath();
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".iso");
    }

    public static BlurayTag resolveBlurayTag(MediaItem.LocalConfiguration local) {
        if (local == null) return null;
        if (local.tag instanceof BlurayTag) {
            return (BlurayTag) local.tag;
        }
        if (isIsoUri(local.uri)) {
            return new BlurayTag(-1, Collections.emptyMap(), 0, 0);
        }
        return null;
    }

    public static Format toBaseLayerIfDolbyVisionP7(Format format) {
        if (!MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType) ||
                format.codecs == null ||
                !format.codecs.toLowerCase(Locale.ROOT).matches("dv(?:he|h1)\\.0?7(?:\\..*)?")) {
            return format;
        }
        return format.buildUpon()
                .setSampleMimeType(MimeTypes.VIDEO_H265)
                .setCodecs(NalUnitUtil.getH265BaseLayerCodecsString(format.initializationData))
                .build();
    }

    public static Format buildTrackFormat(
            String identity,
            int trackType,
            String mime,
            String language,
            int width,
            int height,
            int channels,
            int sampleRate,
            int pcmEncoding,
            byte[] initialization,
            int maxInputSize,
            int fallbackVideoWidth,
            int fallbackVideoHeight
    ) {
        Format.Builder format = new Format.Builder()
                .setId(identity)
                .setSampleMimeType(mime)
                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                .setLanguage(language);
        if (trackType == C.TRACK_TYPE_VIDEO) {
            int resolvedWidth = width;
            int resolvedHeight = height;
            if (resolvedWidth <= 0 || resolvedHeight <= 0) {
                int[] parsed = parseVideoDimensionsFromAnnexB(
                        mime,
                        initialization,
                        0,
                        initialization == null ? 0 : initialization.length
                );
                if (parsed != null) {
                    if (resolvedWidth <= 0) resolvedWidth = parsed[0];
                    if (resolvedHeight <= 0) resolvedHeight = parsed[1];
                }
            }
            if (resolvedWidth <= 0 && fallbackVideoWidth > 0) {
                resolvedWidth = fallbackVideoWidth;
            }
            if (resolvedHeight <= 0 && fallbackVideoHeight > 0) {
                resolvedHeight = fallbackVideoHeight;
            }
            if (resolvedWidth > 0) {
                format.setWidth(resolvedWidth);
            }
            if (resolvedHeight > 0) {
                format.setHeight(resolvedHeight);
            }
            if (maxInputSize > 0) {
                format.setMaxInputSize(maxInputSize);
            }
        }
        if (trackType == C.TRACK_TYPE_AUDIO) {
            format.setChannelCount(channels).setSampleRate(sampleRate).setPcmEncoding(pcmEncoding);
        }
        if (initialization != null && initialization.length > 0) {
            byte[][] nals = MimeTypes.VIDEO_H264.equals(mime)
                    ? CodecSpecificDataUtil.splitNalUnits(initialization)
                    : null;
            format.setInitializationData(nals == null
                    ? Collections.singletonList(initialization)
                    : Arrays.asList(nals));
        }
        return toBaseLayerIfDolbyVisionP7(format.build());
    }

    public static int[] parseVideoDimensionsFromAnnexB(String mime, byte[] data, int offset, int length) {
        if (mime == null || data == null || offset < 0 || length <= 0 || offset + length > data.length) {
            return null;
        }
        boolean isAvc = MimeTypes.VIDEO_H264.equals(mime);
        boolean isHevc = MimeTypes.VIDEO_H265.equals(mime) || MimeTypes.VIDEO_DOLBY_VISION.equals(mime);
        if (!isAvc && !isHevc) {
            return null;
        }

        int end = offset + length;
        int cursor = findStartCode(data, offset, end);
        if (cursor < 0) {
            return parseSpsNalUnitDimensions(isAvc, data, offset, end, null);
        }

        NalUnitUtil.H265VpsData vpsData = null;
        while (cursor >= 0 && cursor < end) {
            int nalStart = skipStartCode(data, cursor, end);
            if (nalStart >= end) {
                break;
            }
            int nextStart = findStartCode(data, nalStart, end);
            int nalEnd = nextStart >= 0 ? nextStart : end;
            while (nalEnd > nalStart && data[nalEnd - 1] == 0) {
                nalEnd--;
            }
            if (nalEnd > nalStart) {
                if (!isAvc) {
                    int hevcType = (data[nalStart] >> 1) & 0x3F;
                    if (hevcType == NalUnitUtil.H265_NAL_UNIT_TYPE_VPS && nalEnd - nalStart >= 4) {
                        try {
                            vpsData = NalUnitUtil.parseH265VpsNalUnit(data, nalStart, nalEnd);
                        } catch (RuntimeException ignored) {
                            // Keep parsing subsequent NAL units for SPS.
                        }
                    }
                }
                int[] dims = parseSpsNalUnitDimensions(isAvc, data, nalStart, nalEnd, vpsData);
                if (dims != null) {
                    return dims;
                }
            }
            cursor = nextStart;
        }
        return null;
    }

    private static int[] parseSpsNalUnitDimensions(
            boolean isAvc,
            byte[] data,
            int nalStart,
            int nalEnd,
            NalUnitUtil.H265VpsData vpsData
    ) {
        if (nalEnd <= nalStart) return null;
        try {
            if (isAvc) {
                int nalType = data[nalStart] & 0x1F;
                if (nalType == NalUnitUtil.H264_NAL_UNIT_TYPE_SPS && nalEnd - nalStart >= 4) {
                    NalUnitUtil.SpsData sps = NalUnitUtil.parseSpsNalUnit(data, nalStart, nalEnd);
                    if (sps.width > 0 && sps.height > 0) {
                        return new int[]{sps.width, sps.height};
                    }
                }
            } else {
                int nalType = (data[nalStart] >> 1) & 0x3F;
                if (nalType == NalUnitUtil.H265_NAL_UNIT_TYPE_SPS && nalEnd - nalStart >= 5) {
                    NalUnitUtil.H265SpsData sps = NalUnitUtil.parseH265SpsNalUnit(data, nalStart, nalEnd, vpsData);
                    if (sps.width > 0 && sps.height > 0) {
                        return new int[]{sps.width, sps.height};
                    }
                }
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static int findStartCode(byte[] data, int from, int end) {
        for (int i = from; i <= end - 3; i++) {
            if (data[i] == 0 && data[i + 1] == 0) {
                if (data[i + 2] == 1) {
                    return i;
                }
                if (i <= end - 4 && data[i + 2] == 0 && data[i + 3] == 1) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int skipStartCode(byte[] data, int startCodePos, int end) {
        if (startCodePos + 3 <= end && data[startCodePos] == 0 && data[startCodePos + 1] == 0) {
            if (data[startCodePos + 2] == 1) {
                return startCodePos + 3;
            }
            if (startCodePos + 4 <= end && data[startCodePos + 2] == 0 && data[startCodePos + 3] == 1) {
                return startCodePos + 4;
            }
        }
        return end;
    }

    @Override
    public MediaSource createMediaSource(MediaItem item) {
        MediaItem.LocalConfiguration local = item.localConfiguration;
        BlurayTag tag = resolveBlurayTag(local);
        if (local == null || tag == null) {
            return ordinary.createMediaSource(item);
        }
        Uri uri = local.uri;
        Session session = new Session(
                new BlurayInput(upstream, httpClient, uri, userAgent, tag.sameOriginHeaders),
                tag.playlist,
                tag.fallbackVideoWidth,
                tag.fallbackVideoHeight
        );
        DataSource.Factory data = () -> new DiscDataSource(session, uri, upstream.createDataSource());
        ExtractorsFactory discExtractors = new ExtractorsFactory() {
            @Override
            public Extractor[] createExtractors() {
                return new Extractor[]{new DiscExtractor(session)};
            }

            @Override
            public Extractor[] createExtractors(Uri address, Map<String, List<String>> headers) {
                return uri.equals(address) ? createExtractors() : extractors.createExtractors(address, headers);
            }
        };
        return new DefaultMediaSourceFactory(data, discExtractors)
                .setSubtitleParserFactory(subtitles)
                .createMediaSource(item);
    }

    @Override
    public int[] getSupportedTypes() {
        return ordinary.getSupportedTypes();
    }

    @Override
    public MediaSource.Factory setDrmSessionManagerProvider(DrmSessionManagerProvider provider) {
        ordinary.setDrmSessionManagerProvider(provider);
        return this;
    }

    @Override
    public MediaSource.Factory setLoadErrorHandlingPolicy(LoadErrorHandlingPolicy policy) {
        ordinary.setLoadErrorHandlingPolicy(policy);
        return this;
    }

    private static final class Session {
        final BlurayInput input;
        final int playlist;
        final int fallbackVideoWidth;
        final int fallbackVideoHeight;
        long handle;

        Session(BlurayInput input, int playlist, int fallbackVideoWidth, int fallbackVideoHeight) {
            this.input = input;
            this.playlist = playlist;
            this.fallbackVideoWidth = fallbackVideoWidth;
            this.fallbackVideoHeight = fallbackVideoHeight;
        }

        synchronized long open() throws IOException {
            if (handle == 0) {
                try {
                    handle = BlurayNative.open(input, playlist);
                } catch (LinkageError error) {
                    throw new IOException("原盘组件加载失败", error);
                }
            }
            return handle;
        }

        synchronized void close() {
            if (handle != 0) {
                BlurayNative.close(handle);
                handle = 0;
            }
            try { input.close(); } catch (IOException ignored) {}
        }
    }

    private static final class DiscDataSource extends BaseDataSource {
        final Session session;
        final Uri iso;
        final DataSource fallback;
        boolean disc;
        boolean started;
        long remaining;

        DiscDataSource(Session session, Uri iso, DataSource fallback) {
            super(true);
            this.session = session;
            this.iso = iso;
            this.fallback = fallback;
        }

        @Override
        public long open(DataSpec spec) throws IOException {
            disc = iso.equals(spec.uri);
            if (!disc) return fallback.open(spec);
            transferInitializing(spec);
            try {
                long handle = session.open();
                long size = BlurayNative.size(handle);
                if (spec.position < 0 || spec.position > size) {
                    throw new IOException("原盘跳转超出正片范围");
                }
                if (BlurayNative.seek(handle, spec.position) != spec.position) {
                    throw new IOException("原盘无法跳转到指定位置");
                }
                remaining = size - spec.position;
                if (spec.length != C.LENGTH_UNSET) {
                    remaining = Math.min(remaining, spec.length);
                }
                transferStarted(spec);
                started = true;
                return remaining;
            } catch (IOException | RuntimeException error) {
                session.close();
                throw error;
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (!disc) return fallback.read(buffer, offset, length);
            if (length == 0) return 0;
            if (remaining == 0) return C.RESULT_END_OF_INPUT;
            int count = BlurayNative.read(session.handle, buffer, offset, (int) Math.min(remaining, length));
            if (count <= 0) throw new EOFException("原盘正片数据不完整");
            remaining -= count;
            bytesTransferred(count);
            return count;
        }

        @Override
        public Uri getUri() {
            return disc ? iso : fallback.getUri();
        }

        @Override
        public void close() throws IOException {
            if (!disc) {
                fallback.close();
                return;
            }
            if (started) {
                started = false;
                transferEnded();
            }
        }
    }

    private static final class DiscExtractor implements Extractor {
        private static final int MAX_VIDEO_DIMENSION_PROBE_PACKETS = 16;

        final Session session;
        ExtractorOutput output;
        final Map<String, TrackOutput> knownTracks = new LinkedHashMap<>();
        final Map<Integer, TrackOutput> tracks = new HashMap<>();
        final Map<Integer, DiscPgsSampleAssembler> pgs = new HashMap<>();
        final Map<Integer, Format> unresolvedVideoFormats = new HashMap<>();
        final Map<Integer, Integer> videoProbeAttempts = new HashMap<>();
        byte[] buffer = new byte[2 * 1024 * 1024];
        final long[] metadata = new long[3];
        boolean initialized;

        DiscExtractor(Session session) {
            this.session = session;
        }

        @Override
        public boolean sniff(ExtractorInput input) {
            return true;
        }

        @Override
        public void init(ExtractorOutput output) {
            this.output = output;
        }

        @Override
        public int read(ExtractorInput input, PositionHolder seek) throws IOException {
            if (!initialized) {
                BlurayNative.Track[] descriptions = BlurayNative.tracks(session.open(), input, input.getPosition());
                boolean first = knownTracks.isEmpty();
                tracks.clear();
                pgs.clear();
                unresolvedVideoFormats.clear();
                videoProbeAttempts.clear();
                for (BlurayNative.Track track : descriptions) {
                    String identity = "osm-ts-" + track.pid + "-" + track.mime;
                    TrackOutput target = knownTracks.get(identity);
                    Format builtFormat = null;
                    if (first) {
                        builtFormat = buildTrackFormat(
                                identity,
                                track.type,
                                track.mime,
                                track.language,
                                track.width,
                                track.height,
                                track.channels,
                                track.sampleRate,
                                track.pcmEncoding,
                                track.initialization,
                                buffer.length,
                                session.fallbackVideoWidth,
                                session.fallbackVideoHeight
                        );
                        target = output.track(knownTracks.size(), track.type);
                        target.format(builtFormat);
                        knownTracks.put(identity, target);
                    }
                    if (target != null) {
                        tracks.put(track.index, target);
                        if (first && builtFormat != null && track.type == C.TRACK_TYPE_VIDEO
                                && (builtFormat.width == Format.NO_VALUE || builtFormat.height == Format.NO_VALUE)) {
                            unresolvedVideoFormats.put(track.index, builtFormat);
                        }
                        if (MimeTypes.APPLICATION_PGS.equals(track.mime)) {
                            pgs.put(track.index, new DiscPgsSampleAssembler(target));
                        }
                    }
                }
                if (first) {
                    output.endTracks();
                    output.seekMap(new SeekMap() {
                        @Override public boolean isSeekable() { return true; }
                        @Override public long getDurationUs() { return BlurayNative.duration(session.handle); }
                        @Override public SeekPoints getSeekPoints(long timeUs) {
                            return new SeekPoints(new SeekPoint(timeUs, BlurayNative.seekPoint(session.handle, timeUs)));
                        }
                    });
                }
                initialized = true;
            }
            int count = BlurayNative.packet(session.handle, input, buffer, metadata);
            if (count < -1) {
                if (-count > 16 * 1024 * 1024) throw new IOException("原盘视频帧过大");
                buffer = new byte[-count];
                return RESULT_CONTINUE;
            }
            if (count == -1) return RESULT_END_OF_INPUT;
            if (count > 0) {
                int index = (int) metadata[0];
                TrackOutput track = tracks.get(index);
                DiscPgsSampleAssembler subtitles = pgs.get(index);
                if (subtitles != null) {
                    subtitles.sample(buffer, count, metadata[1], (int) metadata[2]);
                } else if (track != null) {
                    Format unresolved = unresolvedVideoFormats.get(index);
                    if (unresolved != null) {
                        int[] parsed = parseVideoDimensionsFromAnnexB(unresolved.sampleMimeType, buffer, 0, count);
                        if (parsed != null && parsed[0] > 0 && parsed[1] > 0) {
                            Format.Builder patched = unresolved.buildUpon();
                            if (unresolved.width == Format.NO_VALUE) patched.setWidth(parsed[0]);
                            if (unresolved.height == Format.NO_VALUE) patched.setHeight(parsed[1]);
                            track.format(patched.build());
                            unresolvedVideoFormats.remove(index);
                            videoProbeAttempts.remove(index);
                        } else {
                            int attempts = videoProbeAttempts.getOrDefault(index, 0) + 1;
                            if (attempts >= MAX_VIDEO_DIMENSION_PROBE_PACKETS) {
                                unresolvedVideoFormats.remove(index);
                                videoProbeAttempts.remove(index);
                            } else {
                                videoProbeAttempts.put(index, attempts);
                            }
                        }
                    }
                    track.sampleData(new ParsableByteArray(buffer, count), count);
                    track.sampleMetadata(metadata[1], (int) metadata[2], count, 0, null);
                }
            }
            return RESULT_CONTINUE;
        }

        @Override
        public void seek(long position, long timeUs) {
            pgs.clear();
            unresolvedVideoFormats.clear();
            videoProbeAttempts.clear();
            if (initialized) {
                BlurayNative.reset(session.handle);
                initialized = false;
            }
        }

        @Override
        public void release() {
            pgs.clear();
            unresolvedVideoFormats.clear();
            videoProbeAttempts.clear();
            session.close();
        }
    }
}
