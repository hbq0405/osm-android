package com.onestopmedia.osm.core.network

import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MediaSource
import com.onestopmedia.osm.core.model.MediaStream
import com.onestopmedia.osm.core.model.MusicGroup
import com.onestopmedia.osm.core.model.OsmClientIdentity
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import com.onestopmedia.osm.core.model.PhotoPerson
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
            source.isBlurayIso && !source.path.isNullOrBlank() -> source.path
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
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        if (imageType == "Primary" && item.type.equals("Audio", ignoreCase = true) && !item.artworkHash.isNullOrBlank()) {
            return "$base/api/image_proxy?cache=${encodeQuery(item.artworkHash)}&maxWidth=$maxWidth"
        }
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
        val params = buildList {
            if (maxWidth > 0) add("maxWidth=$maxWidth")
            if (!tag.isNullOrBlank()) add("tag=${encodeQuery(tag)}")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        val path = "/api/tv/Items/${encodeSegment(targetId)}/Images/$imageType"
        return if (params.isEmpty()) "$base$path" else "$base$path?$params"
    }

    /**
     * Web-aligned detail/player title logo rule (`api.js`: `detailTitleLogo`):
     * returns Logo URL ONLY when `UseLogoAsTitle == true` AND own `ImageTags["Logo"]` is non-empty.
     */
    fun detailTitleLogoUrl(
        item: MediaItem?,
        serverEndpoint: String,
        accessToken: String,
        maxWidth: Int = 720,
    ): String? {
        if (item == null || item.useLogoAsTitle != true) return null
        val logoTag = item.imageTags?.get("Logo")?.takeIf { it.isNotBlank() } ?: return null
        if (serverEndpoint.isBlank() || item.id.isBlank()) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val params = buildList {
            if (maxWidth > 0) add("maxWidth=$maxWidth")
            add("tag=${encodeQuery(logoTag)}")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        return "$base/api/tv/Items/${encodeSegment(item.id)}/Images/Logo?$params"
    }

    /**
     * Web-aligned Home Hero logo rule (`HomeHero.vue` + `UseLogoAsTitle` guard):
     * returns `null` if `UseLogoAsTitle == false` or `ImageTags["Logo"]` is absent.
     */
    fun heroTitleLogoUrl(
        item: MediaItem?,
        serverEndpoint: String,
        accessToken: String,
        maxWidth: Int = 720,
    ): String? {
        if (item == null || item.useLogoAsTitle == false) return null
        val logoTag = item.imageTags?.get("Logo")?.takeIf { it.isNotBlank() } ?: return null
        if (serverEndpoint.isBlank() || item.id.isBlank()) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val params = buildList {
            if (maxWidth > 0) add("maxWidth=$maxWidth")
            add("tag=${encodeQuery(logoTag)}")
            if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
        }.joinToString("&")
        return "$base/api/tv/Items/${encodeSegment(item.id)}/Images/Logo?$params"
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
        if (serverEndpoint.isBlank()) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val hash = group.artworkHash?.takeIf { it.isNotBlank() }
        if (hash != null) {
            val variant = if (group.kind.equals("artists", ignoreCase = true)) "&variantGroup=avatar" else ""
            return "$base/api/image_proxy?cache=${encodeQuery(hash)}&maxWidth=$maxWidth$variant"
        }
        val artistImg = group.artistImage
        if (artistImg != null && artistImg.itemId.isNotBlank()) {
            val params = buildList {
                if (artistImg.tag.isNotBlank()) add("tag=${encodeQuery(artistImg.tag)}")
                if (maxWidth > 0) add("maxWidth=$maxWidth")
                if (accessToken.isNotBlank()) add("X-Emby-Token=${encodeQuery(accessToken)}")
            }.joinToString("&")
            return "$base/api/tv/Items/${encodeSegment(artistImg.itemId)}/Images/Backdrop/${artistImg.index}?$params"
        }
        val coverId = group.coverItemId?.takeIf { it.isNotBlank() }
            ?: group.representativeItemId?.takeIf { it.isNotBlank() }
            ?: return null
        val tag = group.coverImageTag?.takeIf { it.isNotBlank() }
            ?: group.primaryImageTag?.takeIf { it.isNotBlank() }
            ?: group.imageTags?.get("Primary")?.takeIf { it.isNotBlank() }
        return itemPrimaryImageUrlById(
            itemId = coverId,
            imageTag = tag,
            serverEndpoint = serverEndpoint,
            accessToken = accessToken,
            maxWidth = maxWidth,
        )
    }

    /**
     * Exact OSM Go photo image route (`GET /api/tv/Users/{userId}/Photos/{assetId}/Image?size=...&api_key=...`).
     * Valid server sizes: `small`, `preview`, `original`.
     */
    fun photoImageUrl(
        photoId: Int,
        serverEndpoint: String,
        accessToken: String,
        userId: String = "",
        size: String = "small",
    ): String? {
        if (serverEndpoint.isBlank() || photoId <= 0) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val normalizedSize = when (size.trim().lowercase(Locale.ROOT)) {
            "original" -> "original"
            "preview", "large", "medium" -> "preview"
            else -> "small"
        }
        val path = if (userId.isNotBlank()) {
            "/api/tv/Users/${encodeSegment(userId)}/Photos/$photoId/Image"
        } else {
            "/api/tv/Photos/$photoId/Image"
        }
        val params = buildList {
            add("size=$normalizedSize")
            if (accessToken.isNotBlank()) add("api_key=${encodeQuery(accessToken)}")
        }.joinToString("&")
        return "$base$path?$params"
    }

    /**
     * Exact OSM Go face crop thumbnail route (`GET /api/tv/Users/{userId}/Photos/Faces/{faceId}/Thumb?api_key=...`).
     */
    fun photoFaceThumbUrl(
        faceId: Int,
        serverEndpoint: String,
        accessToken: String,
        userId: String = "",
    ): String? {
        if (serverEndpoint.isBlank() || faceId <= 0) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        val path = if (userId.isNotBlank()) {
            "/api/tv/Users/${encodeSegment(userId)}/Photos/Faces/$faceId/Thumb"
        } else {
            "/api/tv/Photos/Faces/$faceId/Thumb"
        }
        return if (accessToken.isNotBlank()) "$base$path?api_key=${encodeQuery(accessToken)}" else "$base$path"
    }

    /**
     * Person avatar URL matching Web `PhotoLibrary.vue:1092`: prefers face crop (`cover_face_id`),
     * falling back to `cover_asset_id` small thumbnail.
     */
    fun photoPersonAvatarUrl(
        person: PhotoPerson,
        serverEndpoint: String,
        accessToken: String,
        userId: String = "",
    ): String? {
        val faceId = person.coverFaceId?.takeIf { it > 0 }
        if (faceId != null) {
            return photoFaceThumbUrl(faceId, serverEndpoint, accessToken, userId)
        }
        val assetId = person.coverAssetId?.takeIf { it > 0 } ?: return null
        return photoImageUrl(assetId, serverEndpoint, accessToken, userId, size = "small")
    }

    /**
     * Resolves TMDB / OSM discovery image URLs through the OSM `/api/image_proxy` endpoint,
     * aligning with OSM Web so TMDB relative paths (`/xxx.jpg`) and external TMDB URLs never 404
     * against the OSM origin or bypass the server proxy.
     */
    fun discoveryImageUrl(
        rawPathOrUrl: String?,
        serverEndpoint: String,
        size: String = "w342",
        maxWidth: Int? = null,
    ): String? {
        val raw = rawPathOrUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (serverEndpoint.isBlank()) return null
        val base = OsmUrlNormalizer.normalizeBaseUrl(serverEndpoint)
        if (base.isBlank()) return null

        val maxWidthSuffix = maxWidth?.takeIf { it > 0 }?.let { "&maxWidth=$it" }.orEmpty()

        if (raw.startsWith("/api/image_proxy", ignoreCase = true)) {
            return "$base$raw"
        }
        if (raw.startsWith("api/image_proxy", ignoreCase = true)) {
            return "$base/$raw"
        }
        if (raw.startsWith("$base/api/image_proxy", ignoreCase = true)) {
            return raw
        }
        val parsedRaw = OsmUrlNormalizer.parseUri(raw)
        if (parsedRaw != null &&
            isSameOriginWithServer(raw, base) &&
            parsedRaw.rawPath.orEmpty().startsWith("/api/image_proxy", ignoreCase = true)
        ) {
            val query = parsedRaw.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
            return "$base${parsedRaw.rawPath}$query"
        }

        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            return "$base/api/image_proxy?url=${encodeQuery(raw)}$maxWidthSuffix"
        }

        val cleanSize = size.trim().ifEmpty { "w342" }
        val normalizedPath = if (raw.startsWith("/")) raw else "/$raw"
        val tmdbUrl = "https://image.tmdb.org/t/p/$cleanSize$normalizedPath"
        return "$base/api/image_proxy?url=${encodeQuery(tmdbUrl)}$maxWidthSuffix"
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
