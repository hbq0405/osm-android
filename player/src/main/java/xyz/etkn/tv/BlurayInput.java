package xyz.etkn.tv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import com.onestopmedia.osm.core.model.OsmUrlNormalizer;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Bounded random access to Blu-ray `.iso` images for `libetkn_bluray.so`.
 * - Keeps 8 x 1 MiB LRU block cache for libbluray 2048-byte sector reads.
 * - Cross-origin 302 redirect targets NEVER receive OSM tokens/auth headers (only unified User-Agent).
 * - Automatically retries against the original OSM endpoint on 401/403/410 from expired CDN direct links.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class BlurayInput implements AutoCloseable {
    private static final int CHUNK = 1024 * 1024;
    private static final int CACHE_CHUNKS = 8;
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

    private final DataSource.Factory factory;
    private final OkHttpClient httpClient;
    private final Uri uri;
    private final String userAgent;
    private final Map<String, String> sameOriginHeaders;

    private final Map<Long, byte[]> cache = new LinkedHashMap<Long, byte[]>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, byte[]> entry) {
            return size() > CACHE_CHUNKS;
        }
    };

    private DataSource upstream;
    private Response response;
    private InputStream network;
    private HttpUrl resolved;
    private long upstreamPosition = -1L;
    private long size = C.LENGTH_UNSET;

    public BlurayInput(
            DataSource.Factory factory,
            OkHttpClient httpClient,
            Uri uri,
            String userAgent,
            Map<String, String> sameOriginHeaders
    ) {
        this.factory = factory;
        this.httpClient = httpClient;
        this.uri = uri;
        this.userAgent = userAgent;
        this.sameOriginHeaders = sameOriginHeaders;
    }

    /** Called by libbluray native loader thread via JNI `(JI)[B`. */
    public byte[] read(long position, int length) throws IOException {
        if (position < 0 || length <= 0 || length > 8 * CHUNK) {
            throw new IOException("原盘读取范围无效");
        }
        byte[] result = new byte[length];
        int copied = 0;
        while (copied < length) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            long at = position + copied;
            long base = (at / CHUNK) * CHUNK;
            byte[] block = cache.get(base);
            if (block == null) {
                block = load(base);
                cache.put(base, block);
            }
            int offset = (int) (at - base);
            int count = Math.min(length - copied, block.length - offset);
            if (count <= 0) throw new EOFException("原盘数据不完整");
            System.arraycopy(block, offset, result, copied, count);
            copied += count;
        }
        return result;
    }

    private byte[] load(long position) throws IOException {
        if ((upstream == null && network == null) || upstreamPosition != position) {
            closeUpstream();
            try {
                if ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) {
                    HttpUrl initialUrl = HttpUrl.get(uri.toString());
                    openHttp(position, resolved == null ? initialUrl : resolved);
                    int code = response.code();
                    if ((code == 401 || code == 403 || code == 410) &&
                            resolved != null &&
                            !OsmUrlNormalizer.INSTANCE.sameOrigin(resolved.toString(), uri.toString())) {
                        closeUpstream();
                        resolved = null;
                        openHttp(position, initialUrl);
                    }
                    String range = response.header("Content-Range", "");
                    Matcher match = CONTENT_RANGE.matcher(range == null ? "" : range);
                    if (response.code() != 206 || !match.matches() || Long.parseLong(match.group(1)) != position) {
                        throw new IOException("原盘 HTTP Range 响应异常 (" + response.code() + ")");
                    }
                    size = Long.parseLong(match.group(3));
                    network = response.body().byteStream();
                } else {
                    upstream = factory.createDataSource();
                    long length = upstream.open(new DataSpec.Builder().setUri(uri).setPosition(position).build());
                    if (length != C.LENGTH_UNSET) size = position + length;
                }
                upstreamPosition = position;
            } catch (IOException | RuntimeException error) {
                closeUpstream();
                throw error;
            }
        }
        int target = size == C.LENGTH_UNSET ? CHUNK : (int) Math.min(CHUNK, Math.max(0L, size - position));
        if (target <= 0) throw new EOFException("已到达原盘末尾");
        byte[] block = new byte[target];
        int filled = 0;
        while (filled < target) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = network != null
                    ? network.read(block, filled, target - filled)
                    : upstream.read(block, filled, target - filled);
            if (n <= 0) break;
            filled += n;
            upstreamPosition += n;
        }
        if (filled <= 0) throw new EOFException("原盘读取提前结束");
        if (filled < target) {
            byte[] trimmed = new byte[filled];
            System.arraycopy(block, 0, trimmed, 0, filled);
            return trimmed;
        }
        return block;
    }

    private void openHttp(long position, HttpUrl url) throws IOException {
        HttpUrl current = url;
        for (int hops = 0; hops < 6; hops++) {
            Request.Builder builder = new Request.Builder()
                    .url(current)
                    .header("User-Agent", userAgent)
                    .header("Range", "bytes=" + position + "-");
            if (OsmUrlNormalizer.INSTANCE.sameOrigin(current.toString(), uri.toString())) {
                for (Map.Entry<String, String> entry : sameOriginHeaders.entrySet()) {
                    builder.header(entry.getKey(), entry.getValue());
                }
            }
            Response resp = httpClient.newCall(builder.build()).execute();
            int code = resp.code();
            if (code >= 300 && code < 400) {
                String location = resp.header("Location");
                resp.close();
                if (location == null || location.isEmpty()) {
                    throw new IOException("原盘直链跳转地址为空");
                }
                HttpUrl next = current.resolve(location);
                if (next == null) throw new IOException("原盘直链跳转地址无效");
                current = next;
                resolved = next;
                continue;
            }
            response = resp;
            return;
        }
        throw new IOException("原盘直链重定向次数过多");
    }

    private void closeUpstream() {
        if (network != null) {
            try { network.close(); } catch (IOException ignored) {}
            network = null;
        }
        if (response != null) {
            response.close();
            response = null;
        }
        if (upstream != null) {
            try { upstream.close(); } catch (IOException ignored) {}
            upstream = null;
        }
        upstreamPosition = -1L;
    }

    @Override
    public void close() throws IOException {
        closeUpstream();
        cache.clear();
    }
}
