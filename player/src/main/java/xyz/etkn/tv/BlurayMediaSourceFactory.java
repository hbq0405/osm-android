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
 * when `MediaItem.localConfiguration.tag` is a `BlurayTag(playlist)`.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class BlurayMediaSourceFactory implements MediaSource.Factory {
    public static final class BlurayTag {
        public final int playlist;
        public final Map<String, String> sameOriginHeaders;

        public BlurayTag(int playlist, Map<String, String> sameOriginHeaders) {
            this.playlist = playlist;
            this.sameOriginHeaders = sameOriginHeaders;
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

    @Override
    public MediaSource createMediaSource(MediaItem item) {
        MediaItem.LocalConfiguration local = item.localConfiguration;
        if (local == null || !(local.tag instanceof BlurayTag)) {
            return ordinary.createMediaSource(item);
        }
        BlurayTag tag = (BlurayTag) local.tag;
        Uri uri = local.uri;
        Session session = new Session(
                new BlurayInput(upstream, httpClient, uri, userAgent, tag.sameOriginHeaders),
                tag.playlist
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
        long handle;

        Session(BlurayInput input, int playlist) {
            this.input = input;
            this.playlist = playlist;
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
        final Session session;
        ExtractorOutput output;
        final Map<String, TrackOutput> knownTracks = new LinkedHashMap<>();
        final Map<Integer, TrackOutput> tracks = new HashMap<>();
        final Map<Integer, DiscPgsSampleAssembler> pgs = new HashMap<>();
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
                for (BlurayNative.Track track : descriptions) {
                    String identity = "osm-ts-" + track.pid + "-" + track.mime;
                    TrackOutput target = knownTracks.get(identity);
                    if (first) {
                        Format.Builder format = new Format.Builder()
                                .setId(identity)
                                .setSampleMimeType(track.mime)
                                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                                .setLanguage(track.language);
                        if (track.type == C.TRACK_TYPE_VIDEO) {
                            format.setWidth(track.width).setHeight(track.height).setMaxInputSize(buffer.length);
                        }
                        if (track.type == C.TRACK_TYPE_AUDIO) {
                            format.setChannelCount(track.channels).setSampleRate(track.sampleRate).setPcmEncoding(track.pcmEncoding);
                        }
                        if (track.initialization.length > 0) {
                            byte[][] nals = MimeTypes.VIDEO_H264.equals(track.mime)
                                    ? CodecSpecificDataUtil.splitNalUnits(track.initialization)
                                    : null;
                            format.setInitializationData(nals == null
                                    ? Collections.singletonList(track.initialization)
                                    : Arrays.asList(nals));
                        }
                        target = output.track(knownTracks.size(), track.type);
                        target.format(toBaseLayerIfDolbyVisionP7(format.build()));
                        knownTracks.put(identity, target);
                    }
                    if (target != null) {
                        tracks.put(track.index, target);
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
                    track.sampleData(new ParsableByteArray(buffer, count), count);
                    track.sampleMetadata(metadata[1], (int) metadata[2], count, 0, null);
                }
            }
            return RESULT_CONTINUE;
        }

        @Override
        public void seek(long position, long timeUs) {
            pgs.clear();
            if (initialized) {
                BlurayNative.reset(session.handle);
                initialized = false;
            }
        }

        @Override
        public void release() {
            pgs.clear();
            session.close();
        }
    }
}
