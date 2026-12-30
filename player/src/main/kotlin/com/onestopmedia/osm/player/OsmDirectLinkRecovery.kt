package com.onestopmedia.osm.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Bounded in-place direct-link recovery ported 1:1 from `OSM-TV`'s `DirectLinkRecovery.java`.
 * When a 115 / CDN 302-redirected link expires mid-playback or on seek (HTTP 401/403/410),
 * automatically re-fetches a fresh direct link from OSM and resumes seamlessly.
 */
@OptIn(UnstableApi::class)
class OsmDirectLinkRecovery {
    class ResolvedUrlCause(val url: String, cause: Throwable?) : IOException(cause)

    data class ResumeState(
        val positionMs: Long,
        val playWhenReady: Boolean,
        val audioStreamIndex: Int?,
        val subtitleStreamIndex: Int?,
        val playbackSpeed: Float,
    )

    private val retryTimestamps = ArrayDeque<Long>()
    private var stableSinceMs: Long = -1L

    fun recordRetry(nowMs: Long): Long? {
        pruneWindow(nowMs)
        if (retryTimestamps.size >= MAX_RETRIES) return null
        val attemptIndex = retryTimestamps.size
        retryTimestamps.addLast(nowMs)
        stableSinceMs = -1L
        return BACKOFF_MS[attemptIndex.coerceAtMost(BACKOFF_MS.lastIndex)]
    }

    fun onPlaybackPlaying(nowMs: Long) {
        if (stableSinceMs < 0L) {
            stableSinceMs = nowMs
        } else if (nowMs - stableSinceMs >= STABLE_PLAYBACK_RESET_MS) {
            retryTimestamps.clear()
        }
    }

    fun onPlaybackNotPlaying() {
        stableSinceMs = -1L
    }

    fun reset() {
        retryTimestamps.clear()
        stableSinceMs = -1L
    }

    fun retriesInWindow(nowMs: Long): Int {
        pruneWindow(nowMs)
        return retryTimestamps.size
    }

    private fun pruneWindow(nowMs: Long) {
        while (retryTimestamps.isNotEmpty() && nowMs - retryTimestamps.first() > WINDOW_MS) {
            retryTimestamps.removeFirst()
        }
    }

    companion object {
        const val WINDOW_MS = 30_000L
        const val MAX_RETRIES = 2
        val BACKOFF_MS = longArrayOf(300L, 800L)
        const val STABLE_PLAYBACK_RESET_MS = 10_000L
        const val RETRY_NOTICE = "直链已失效，正在重新解析…"

        fun isRetryableStatus(statusCode: Int): Boolean =
            statusCode == 401 || statusCode == 403 || statusCode == 410

        fun findInvalidResponse(error: Throwable?): HttpDataSource.InvalidResponseCodeException? {
            var current = error
            var depth = 0
            while (current != null && depth < 16) {
                if (current is HttpDataSource.InvalidResponseCodeException) return current
                current = current.cause
                depth++
            }
            return null
        }

        fun responseCode(error: Throwable?): Int = findInvalidResponse(error)?.responseCode ?: -1

        fun failedUrl(error: HttpDataSource.InvalidResponseCodeException?): String {
            if (error == null) return ""
            var current: Throwable? = error.cause
            var depth = 0
            while (current != null && depth < 8) {
                if (current is ResolvedUrlCause && current.url.isNotEmpty()) return current.url
                current = current.cause
                depth++
            }
            return error.dataSpec.uri?.toString().orEmpty()
        }

        fun isNonMediaPath(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val path = runCatching { URI(url).rawPath }.getOrNull() ?: url.substringBefore('?')
            val lower = path.lowercase(Locale.ROOT)
            return lower.endsWith(".m3u8") ||
                lower.endsWith(".mpd") ||
                lower.endsWith(".vtt") ||
                lower.endsWith(".srt") ||
                lower.endsWith(".ass") ||
                lower.endsWith(".ssa") ||
                lower.endsWith(".sup")
        }

        fun isCrossOriginUrl(url: String?, serverEndpoint: String?): Boolean {
            if (url.isNullOrBlank() || serverEndpoint.isNullOrBlank()) return false
            val parsed = OsmUrlNormalizer.parseUri(url) ?: return false
            val scheme = parsed.scheme?.lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") return false
            if (OsmUrlNormalizer.parseUri(serverEndpoint) == null) return false
            return !OsmUrlNormalizer.sameOrigin(url, serverEndpoint)
        }

        fun isEligibleDirectLinkError(
            statusCode: Int,
            requestUrl: String,
            resolvedUrl: String,
            serverEndpoint: String?,
            directPlay: Boolean,
        ): Boolean {
            if (!directPlay || !isRetryableStatus(statusCode)) return false
            if (requestUrl.isNotEmpty() && isNonMediaPath(requestUrl)) return false
            val finalUrl = resolvedUrl.ifEmpty { requestUrl }
            if (finalUrl.isEmpty() || isNonMediaPath(finalUrl)) return false
            return isCrossOriginUrl(finalUrl, serverEndpoint)
        }

        fun isEligibleDirectLinkError(
            error: Throwable?,
            serverEndpoint: String?,
            directPlay: Boolean,
        ): Boolean {
            if (!directPlay) return false
            val invalid = findInvalidResponse(error) ?: return false
            val requestUrl = invalid.dataSpec.uri?.toString().orEmpty()
            val finalUrl = failedUrl(invalid)
            return isEligibleDirectLinkError(invalid.responseCode, requestUrl, finalUrl, serverEndpoint, directPlay)
        }
    }
}
