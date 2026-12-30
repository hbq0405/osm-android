package com.onestopmedia.osm.core.network

import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MediaSource
import com.onestopmedia.osm.core.model.MediaStream
import com.onestopmedia.osm.core.model.MusicGroup
import com.onestopmedia.osm.core.model.OsmClientIdentity
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

data class ResolvedPlaybackRequest(
    val url: String,
    val headers: Map<String, String>,
    val isSameOriginServer: Boolean,
    val isDirectPlay: Boolean,
    val blurayPlaylist: Int? = null,
)

/**
 * Resolves media, subtitle, and image URLs with strict credential isolation:
 * - Same-origin server URLs receive `X-Emby-Token` + fixed `User-Agent`.
 * - External third-party URLs / external `.iso` / redirected CDN URLs NEVER receive `X-Emby-Token`
 *   or `Authorization` or `Cookie`, only the unified `User-Agent`.
 */
object PlaybackAddressResolver {
    private val sensitiveHeaders = setOf(
        "authorization",
        "x-emby-token",
        "x-mediabrowser-token",
        "x-emby-authorization",
        "cookie",
    )

    fun resolveVideoRequest(
        itemId: String,
        source: MediaSource,
        playSessionId: String,
        serverEndpoint: String,
        accessToken: String,
        identity: OsmClientIdentity,
        transcodeDirectStreamUrl: String? = null,
    ): ResolvedPlaybackRequest {
        val rawCandidate = when {
            !transcodeDirectStreamUrl.isNullOrBlank() -> transcodeDirectStreamUrl
            !source.directStreamUrl.isNullOrBlank() -> source.directStreamUrl
            else -> "/api/tv/Videos/${encodeSegment(itemId)}/stream?Static=true&MediaSourceId=${encodeQuery(source.id)}&PlaySessionId=${encodeQuery(playSessionId)}"
        }
        val resolvedUrl = resolveAbsoluteUrl(rawCandidate, serverEndpoint)
        val sameOrigin = isSameOriginWithServer(resolvedUrl, serverEndpoint)
        val headers = headersForMediaUrl(
            url = resolvedUrl,
            serverEndpoint = serverEndpoint,
            accessToken = accessToken,
            identity = identity,
        )
        return ResolvedPlaybackRequest(
            url = resolvedUrl,
            headers = headers,
            isSameOriginServer = sameOrigin,
            isDirectPlay = transcodeDirectStreamUrl.isNullOrBlank(),
            blurayPlaylist = if (transcodeDirectStreamUrl.isNullOrBlank()) source.blurayPlaylist else null,
        )
    }

    fun resolveAudioRequest(
        itemId: String,
        source: MediaSource?,
        serverEndpoint: String,
        accessToken: String,
        identity: OsmClientIdentity,
        fallbackFlacTranscode: Boolean = false,
    ): ResolvedPlaybackRequest {
        val rawCandidate = when {
            fallbackFlacTranscode -> {
                val sid = source?.id.orEmpty()
                "/api/tv/Audio/${encodeSegment(itemId)}/universal?MediaSourceId=${encodeQuery(sid)}&Container=flac&AudioCodec=flac&TranscodingProtocol=http"
            }
            !source?.directStreamUrl.isNullOrBlank() -> source!!.directStreamUrl!!
            else -> {
                val sid = source?.id.orEmpty()
                val query = if (sid.isNotBlank()) "?Static=true&MediaSourceId=${encodeQuery(sid)}" else "?Static=true"
                "/api/tv/Audio/${encodeSegment(itemId)}/stream$query"
            }
        }
        val resolvedUrl = resolveAbsoluteUrl(rawCandidate, serverEndpoint)
        val sameOrigin = isSameOriginWithServer(resolvedUrl, serverEndpoint)
        return ResolvedPlaybackRequest(
            url = resolvedUrl,
            headers = headersForMediaUrl(resolvedUrl, serverEndpoint, accessToken, identity),
            isSameOriginServer = sameOrigin,
            isDirectPlay = !fallbackFlacTranscode,
        )
    }

    fun resolveExternalSubtitleUrl(
        stream: MediaStream,
        itemId: String,
        mediaSourceId: String,
        serverEndpoint: String,
        accessToken: String,
    ): String? {
        val delivery = stream.deliveryUrl
        val raw = if (!delivery.isNullOrBlank()) {
            resolveAbsoluteUrl(delivery, serverEndpoint)
        } else if (stream.isExternal) {
            val ext = (stream.codec ?: "srt").lowercase(Locale.ROOT)
            resolveAbsoluteUrl(
                "/api/tv/Videos/${encodeSegment(itemId)}/${encodeSegment(mediaSourceId)}/Subtitles/${stream.index}/Stream.$ext",
                serverEndpoint,
            )
        } else {
            return null
        }
        return appendTokenIfSameOrigin(raw, serverEndpoint, accessToken)
    }

    fun headersForMediaUrl(
        url: String,
        serverEndpoint: String,
        accessToken: String,
        identity: OsmClientIdentity,
    ): Map<String, String> {
        return if (isSameOriginWithServer(url, serverEndpoint) && accessToken.isNotBlank()) {
            identity.headers(accessToken)
        } else {
            mapOf("User-Agent" to identity.userAgent)
        }
    }

    fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { it.lowercase(Locale.ROOT) !in sensitiveHeaders }

    fun isSameOriginWithServer(url: String, serverEndpoint: String): Boolean {
        val target = OsmUrlNormalizer.parseUri(url) ?: return false
        val server = OsmUrlNormalizer.parseUri(OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)) ?: return false
        return OsmUrlNormalizer.sameOrigin(target, server)
    }

    fun resolveAbsoluteUrl(candidate: String, serverEndpoint: String): String {
        val trimmed = candidate.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val suffix = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return base + suffix
    }

    fun itemImageUrl(
        item: MediaItem,
        serverEndpoint: String,
        accessToken: String,
        imageType: String = "Primary",
        maxWidth: Int = 480,
    ): String? {
        if (serverEndpoint.isBlank()) return null
        val (targetId, tag) = when (imageType) {
            "Backdrop" -> {
                val ownTag = item.backdropImageTags?.firstOrNull()?.takeIf { it.isNotBlank() }
                val parentTag = item.parentBackdropImageTags?.firstOrNull()?.takeIf { it.isNotBlank() }
                val mapTag = item.imageTags?.get("Backdrop")?.takeIf { it.isNotBlank() }
                when {
                    ownTag != null -> item.id to ownTag
                    !item.parentBackdropItemId.isNullOrBlank() && parentTag != null ->
                        item.parentBackdropItemId to parentTag
                    mapTag != null -> item.id to mapTag
                    else -> return null
                }
            }
            "Logo" -> {
                val ownTag = item.imageTags?.get("Logo")?.takeIf { it.isNotBlank() }
                if (ownTag != null) {
                    item.id to ownTag
                } else if (!item.parentLogoItemId.isNullOrBlank() && !item.parentLogoImageTag.isNullOrBlank()) {
                    item.parentLogoItemId to item.parentLogoImageTag
                } else {
                    return null
                }
            }
            else -> item.id to (item.imageTags?.get(imageType)?.takeIf { it.isNotBlank() } ?: item.resolvedPrimaryImageTag)
        }
        if (targetId.isBlank()) return null
        val isLibraryOrPhoto = item.type.equals("Photo", ignoreCase = true) ||
            item.type.equals("CollectionFolder", ignoreCase = true) ||
            item.id.startsWith("library-")
        if (tag.isNullOrBlank() && imageType == "Primary" && !isLibraryOrPhoto) {
            return null
        }
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val params = buildList {
            if (maxWidth > 0) add("maxWidth=$maxWidth")
            if (!tag.isNullOrBlank()) add("tag=${encodeQuery(tag)}")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        val path = "/api/tv/Items/${encodeSegment(targetId)}/Images/$imageType"
        return if (params.isEmpty()) "$base$path" else "$base$path?$params"
    }

    fun itemPrimaryImageUrlById(
        itemId: String,
        imageTag: String?,
        serverEndpoint: String,
        accessToken: String,
        maxWidth: Int = 480,
    ): String? {
        if (serverEndpoint.isBlank() || itemId.isBlank()) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val params = buildList {
            if (maxWidth > 0) add("maxWidth=$maxWidth")
            if (!imageTag.isNullOrBlank()) add("tag=${encodeQuery(imageTag)}")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        return "$base/api/tv/Items/${encodeSegment(itemId)}/Images/Primary?$params"
    }

    fun userAvatarUrl(
        userId: String,
        imageTag: String?,
        serverEndpoint: String,
        accessToken: String,
    ): String? {
        if (serverEndpoint.isBlank() || userId.isBlank()) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val params = buildList {
            add("maxWidth=240")
            if (!imageTag.isNullOrBlank()) add("tag=${encodeQuery(imageTag)}")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        return "$base/api/tv/Users/${encodeSegment(userId)}/Images/Primary?$params"
    }

    fun musicArtworkUrl(
        group: MusicGroup,
        serverEndpoint: String,
        accessToken: String,
        maxWidth: Int = 360,
    ): String? {
        val coverId = group.coverItemId?.takeIf { it.isNotBlank() } ?: return null
        return itemPrimaryImageUrlById(
            itemId = coverId,
            imageTag = group.coverImageTag,
            serverEndpoint = serverEndpoint,
            accessToken = accessToken,
            maxWidth = maxWidth,
        )
    }

    fun photoImageUrl(
        photoId: Int,
        serverEndpoint: String,
        accessToken: String,
        original: Boolean = false,
        maxWidth: Int = 600,
    ): String? {
        if (serverEndpoint.isBlank() || photoId <= 0) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val path = if (original) "/api/tv/Photos/$photoId/Original" else "/api/tv/Photos/$photoId/Thumb"
        val params = buildList {
            if (!original && maxWidth > 0) add("maxWidth=$maxWidth")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        return if (params.isEmpty()) "$base$path" else "$base$path?$params"
    }

    private fun appendTokenIfSameOrigin(url: String, serverEndpoint: String, accessToken: String): String {
        if (accessToken.isBlank() || !isSameOriginWithServer(url, serverEndpoint)) return url
        if (url.contains("X-Emby-Token=", ignoreCase = true) || url.contains("api_key=", ignoreCase = true)) return url
        val sep = if (url.contains('?')) "&" else "?"
        return "$url${sep}X-Emby-Token=${encodeQuery(accessToken)}"
    }

    private fun encodeSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    private fun encodeQuery(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
}

/**
 * Partitioned image cache key matching `osm-ios`'s `OSMImageCacheKey`:
 * independent of token and transient dynamic host/port, strictly partitioned by `(server, user)`.
 * Returns `null` when scope is global (must not cache).
 */
object OsmImageCacheKey {
    private val credentialNames = setOf("x-emby-token", "api_key")

    fun make(url: String, scope: OsmPreferenceScope): String? {
        if (scope == OsmPreferenceScope.Global) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val rawPath = uri.rawPath.orEmpty()
        val rawQuery = uri.rawQuery.orEmpty()
        val normalizedQuery = rawQuery
            .split('&')
            .filter { it.isNotEmpty() }
            .filter { pair ->
                val name = pair.substringBefore('=').lowercase(Locale.ROOT)
                name !in credentialNames
            }
            .sorted()
            .joinToString("&")
        return "${scope.key}|$rawPath?$normalizedQuery"
    }
}
