package com.onestopmedia.osm.core.network

import com.onestopmedia.osm.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

sealed class OsmApiException(message: String) : Exception(message) {
    class InvalidUrl(url: String) : OsmApiException("无效的请求地址：$url")
    class Unauthorized(detail: String) : OsmApiException(detail.ifBlank { "登录已失效，请重新登录" })
    class Forbidden(detail: String) : OsmApiException(detail.ifBlank { "当前账号没有权限执行该操作" })
    class UntrustedRedirect(location: String) :
        OsmApiException("服务器重定向到未核验的地址，已拦截以保护凭据安全（$location）")
    class HttpError(val statusCode: Int, detail: String) :
        OsmApiException(detail.ifBlank { "服务器返回错误 ($statusCode)" })
    class DecodingError(detail: String) : OsmApiException("数据解析失败：$detail")
    class TransportError(detail: String) : OsmApiException(detail)
}

@Serializable
private data class ErrorDetailPayload(
    val detail: String? = null,
    val message: String? = null,
)

@Serializable
private data class HealthPayload(
    val status: String = "",
)

@Serializable
private data class LoginBody(
    val Username: String,
    val Pw: String,
)

/**
 * Full async OSM HTTP/Emby-compatible API client (1:1 port of `osm-ios`'s `OSMAPIClient`).
 *
 * Security invariants:
 * - Disables OkHttp automatic redirects (`followRedirects(false)`) and manually permits ONLY
 *   exact same-origin redirects without scheme downgrade or userinfo.
 * - Tracks Cloudflare HTTPS dynamic ports via `ServerRouteResolver` with server ID validation.
 * - Pins a unified `User-Agent` across API and media playback for 115 302 compatibility.
 */
class OsmApiClient(
    serverEntry: String,
    val identity: OsmClientIdentity = OsmClientIdentity(),
    accessToken: String = "",
    userId: String = "",
    httpClient: OkHttpClient? = null,
    routeResolver: ServerRouteResolver? = null,
) {
    val serverEntry: String = OsmUrlNormalizer.normalizeBaseUrl(serverEntry)

    @Volatile
    var accessToken: String = accessToken
        private set

    @Volatile
    var userId: String = userId
        private set

    @Volatile
    private var lockedPreferencesHeader: String? = null

    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    /** Dedicated OkHttpClient with auto-redirects disabled to guarantee zero credential leaks. */
    val client: OkHttpClient = (httpClient ?: defaultHttpClient())
        .newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val routeResolver: ServerRouteResolver = routeResolver ?: ServerRouteResolver(
        probe = { entry -> probeEntry(entry, client, identity, json) },
    )

    fun setEndpointChangeHandler(handler: ((String) -> Unit)?) {
        if (handler == null) {
            routeResolver.setEndpointChangeHandler(null)
        } else {
            routeResolver.setEndpointChangeHandler { _, endpoint -> handler(endpoint) }
        }
    }

    suspend fun updateSession(accessToken: String, userId: String, serverId: String? = null) {
        this.accessToken = accessToken
        this.userId = userId
        if (!serverId.isNullOrBlank()) {
            routeResolver.restore(serverEntry, serverId)
        }
    }

    suspend fun currentEndpoint(): String = routeResolver.endpoint(serverEntry)

    suspend fun invalidateEndpoint(failedTarget: String, force: Boolean = false): Boolean =
        routeResolver.invalidate(serverEntry, failedTarget, force)

    val encodedUserPath: String
        get() = "/api/tv/Users/${encodePathSegment(userId)}"

    // ==================== Probe & Auth ====================

    suspend fun probeAndRegister(): ProbedInstance {
        val instance = probeEntry(serverEntry, client, identity, json)
        routeResolver.register(serverEntry, instance)
        return instance
    }

    suspend fun authenticate(username: String, password: String): AuthResponse {
        val body = json.encodeToString(LoginBody(Username = username, Pw = password))
        val response: AuthResponse = requestJson(
            method = "POST",
            path = "/api/tv/Users/AuthenticateByName",
            bodyJson = body,
            authenticated = false,
        )
        accessToken = response.accessToken
        userId = response.user.id
        val sid = response.serverId ?: response.user.serverId
        if (!sid.isNullOrBlank()) {
            routeResolver.restore(serverEntry, sid)
        }
        return response
    }

    suspend fun fetchCurrentUser(): OsmUser = requestJson("GET", "/api/tv/Users/Me")

    suspend fun fetchServerBranding(): ServerBranding =
        requestJson("GET", "/api/tv/System/Branding", authenticated = false)

    suspend fun logout() {
        runCatching { requestNoContent("POST", "/api/tv/Sessions/Logout") }
    }

    /**
     * Exchanges the active `X-Emby-Token` for HttpOnly browser-session cookies via
     * `POST /api/tv/auth/browser-session` for isolated Admin WebView.
     */
    suspend fun issueBrowserSessionCookies(): List<Cookie> {
        val base = currentEndpoint()
        val fullUrl = "$base/api/tv/auth/browser-session"
        val httpUrl = fullUrl.toHttpUrlOrNull() ?: throw OsmApiException.InvalidUrl(fullUrl)
        val reqBuilder = Request.Builder()
            .url(httpUrl)
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        identity.headers(accessToken).forEach { (k, v) -> reqBuilder.header(k, v) }

        return withContext(Dispatchers.IO) {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code in 300..399) {
                    throw OsmApiException.UntrustedRedirect(resp.header("Location").orEmpty())
                }
                if (resp.code == 401) throw OsmApiException.Unauthorized("")
                if (resp.code == 403) throw OsmApiException.Forbidden("")
                if (resp.code !in 200..299) {
                    throw OsmApiException.HttpError(resp.code, resp.body?.string().orEmpty())
                }
                Cookie.parseAll(httpUrl, resp.headers)
            }
        }
    }

    // ==================== Preferences ====================

    fun lockPreferences(preferences: OsmClientPreferences?) {
        lockedPreferencesHeader = preferences?.let {
            json.encodeToString(LockedPreferencesHeader.from(it.playback))
        }
    }

    suspend fun fetchClientPreferences(): OsmClientPreferences =
        requestJson("GET", CLIENT_PREFERENCES_PATH)

    suspend fun savePreference(change: PreferenceChange): OsmClientPreferences {
        return when (change) {
            is PreferenceChange.SkipModeChange -> saveClientPreference("skip_mode", JsonPrimitive(change.mode.rawValue))
            is PreferenceChange.ShowHomeLibraries -> saveClientPreference("show_home_libraries", JsonPrimitive(change.value))
            is PreferenceChange.HomeCarousel -> saveClientPreference("home_carousel", JsonPrimitive(change.value))
            is PreferenceChange.CardSizeChange -> saveClientPreference("card_size", JsonPrimitive(change.size.rawValue))
            is PreferenceChange.PrefersMusicVideoAudio -> saveClientPreference("prefer_music_video_audio", JsonPrimitive(change.value))
            is PreferenceChange.AudioPriority -> {
                val payload = buildJsonObject {
                    put("audio_lang_priority", if (change.codes.isEmpty()) JsonNull else JsonArray(change.codes.map(::JsonPrimitive)))
                }
                requestNoContent("POST", "/api/tv/Users/Me/PlaybackPreferences", payload.toString())
                fetchClientPreferences()
            }
            is PreferenceChange.SubtitlePriority -> {
                val payload = buildJsonObject {
                    put("subtitle_priority", if (change.codes.isEmpty()) JsonNull else JsonArray(change.codes.map(::JsonPrimitive)))
                }
                requestNoContent("POST", "/api/tv/Users/Me/PlaybackPreferences", payload.toString())
                fetchClientPreferences()
            }
            is PreferenceChange.HideWatchedLatest -> {
                requestNoContent("POST", "/api/tv/Users/Me/PlaybackPreferences", """{"hide_watched_latest":${change.value}}""")
                fetchClientPreferences()
            }
            is PreferenceChange.ShowPlaceholderItems -> {
                requestNoContent("POST", "/api/tv/Users/Me/PlaybackPreferences", """{"show_placeholder_items":${change.value}}""")
                fetchClientPreferences()
            }
            is PreferenceChange.ShowTotalEpisodeCount -> {
                requestNoContent("POST", "/api/tv/Users/Me/PlaybackPreferences", """{"show_total_episode_count":${change.value}}""")
                fetchClientPreferences()
            }
        }
    }

    private suspend fun saveClientPreference(key: String, value: JsonElement): OsmClientPreferences {
        var attemptsLeft = 3
        while (true) {
            attemptsLeft--
            val currentBytes = sendRaw("GET", CLIENT_PREFERENCES_PATH, emptyList(), null, authenticated = true)
            val currentObj = runCatching {
                json.parseToJsonElement(currentBytes.decodeToString()).jsonObject
            }.getOrElse { throw OsmApiException.DecodingError("偏好设置格式无效") }
            val merged = buildJsonObject {
                currentObj.forEach { (k, v) -> put(k, v) }
                put(key, value)
            }
            try {
                val savedBytes = sendRaw(
                    method = "PUT",
                    path = CLIENT_PREFERENCES_PATH,
                    query = emptyList(),
                    bodyJson = merged.toString(),
                    authenticated = true,
                )
                return decodeJson(savedBytes)
            } catch (err: OsmApiException.HttpError) {
                if (err.statusCode == 409 && attemptsLeft > 0) continue
                throw err
            }
        }
    }

    suspend fun fetchResumeLibraries(): List<ResumeLibrary> {
        val raw = sendRaw("GET", "/api/tv/Users/Me/ResumeLibraries", emptyList(), null, true)
        return runCatching {
            val el = json.parseToJsonElement(raw.decodeToString())
            val arr = if (el is JsonArray) el else el.jsonObject["items"]?.jsonArray ?: JsonArray(emptyList())
            json.decodeFromJsonElement<List<ResumeLibrary>>(arr)
        }.getOrDefault(emptyList())
    }

    suspend fun setResumeLibrary(id: Int, hidden: Boolean): List<ResumeLibrary> {
        requestNoContent("POST", "/api/tv/Users/Me/ResumeLibraries", """{"library_id":$id,"hidden":$hidden}""")
        return fetchResumeLibraries()
    }

    // ==================== Home & Library ====================

    suspend fun fetchPersonalRecommendations(limit: Int = 8): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "$encodedUserPath/Items/PersonalRecommendations",
            query = listOf("Limit" to limit.toString(), "Fields" to "Overview,Genres,PrimaryImageAspectRatio"),
        ).items

    suspend fun fetchResumeItems(limit: Int = 20): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "$encodedUserPath/Items/Resume",
            query = listOf("Limit" to limit.toString(), "Fields" to "Overview,MediaSources"),
        ).items

    suspend fun fetchLibraryViews(): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>("GET", "$encodedUserPath/Views").items

    suspend fun fetchLatestItems(parentId: String, limit: Int = 16): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "$encodedUserPath/Items/Latest",
            query = listOf("ParentId" to parentId, "Limit" to limit.toString(), "Fields" to "Overview,Genres"),
        ).items

    suspend fun fetchLibraryItems(
        parentId: String? = null,
        includeItemTypes: String? = null,
        sortBy: String = "DateCreated",
        sortOrder: String = "Descending",
        filters: String? = null,
        filter: LibraryFilter = LibraryFilter(),
        searchTerm: String? = null,
        startIndex: Int = 0,
        limit: Int = 40,
        recursive: Boolean = true,
    ): ItemsPage<MediaItem> {
        val query = mutableListOf(
            "SortBy" to sortBy,
            "SortOrder" to sortOrder,
            "StartIndex" to startIndex.toString(),
            "Limit" to limit.toString(),
            "Recursive" to if (recursive) "true" else "false",
            "Fields" to "Overview,Genres,PrimaryImageAspectRatio",
        )
        if (!parentId.isNullOrBlank()) query += "ParentId" to parentId
        if (!includeItemTypes.isNullOrBlank()) query += "IncludeItemTypes" to includeItemTypes
        if (!filters.isNullOrBlank()) {
            query += "Filters" to filters
        } else if (filter.status.isNotBlank()) {
            query += "Filters" to filter.status
        }
        if (filter.genres.isNotEmpty()) query += "Genres" to filter.genres.sorted().joinToString(",")
        if (filter.tags.isNotEmpty()) query += "Tags" to filter.tags.sorted().joinToString(",")
        if (filter.years.isNotEmpty()) query += "Years" to filter.years.sorted().joinToString(",")
        val combinedStudios = (filter.studios + filter.companies).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (combinedStudios.isNotEmpty()) query += "Studios" to combinedStudios.sorted().joinToString(",")
        if (filter.networks.isNotEmpty()) query += "Networks" to filter.networks.sorted().joinToString(",")
        if (!searchTerm.isNullOrBlank()) query += "SearchTerm" to searchTerm
        return requestJson("GET", "$encodedUserPath/Items", query)
    }

    /**
     * Fetches full library filter facets (`Genres`, `Tags`, `Studios`, `OfficialRatings`, `Years`)
     * from `/Items/Filters` (matching Go `catalogFilters`), merging `/api/tv/Items/Filters` if needed.
     */
    suspend fun fetchLibraryFacets(parentId: String): LibraryFacets {
        val full = runCatching {
            requestJson<LibraryFacets>("GET", "/Items/Filters", listOf("ParentId" to parentId))
        }.getOrNull()
        if (full != null && (full.genres.isNotEmpty() || full.tags.isNotEmpty())) {
            return full
        }
        val tv = runCatching {
            requestJson<LibraryFacets>("GET", "/api/tv/Items/Filters", listOf("ParentId" to parentId))
        }.getOrNull()
        if (full != null) {
            return full.copy(
                genres = full.genres.ifEmpty { tv?.genres.orEmpty() },
                tags = full.tags.ifEmpty { tv?.tags.orEmpty() },
            )
        }
        return tv ?: LibraryFacets()
    }

    suspend fun fetchLibraryYears(parentId: String): List<String> =
        fetchLibraryFacets(parentId).years

    suspend fun fetchLibraryFolders(
        libraryId: String,
        folderId: String? = null,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
        startIndex: Int = 0,
        limit: Int = 60,
    ): ItemsPage<MediaItem> {
        val query = mutableListOf(
            "SortBy" to sortBy,
            "SortOrder" to sortOrder,
            "StartIndex" to startIndex.toString(),
            "Limit" to limit.toString(),
            "Fields" to "Overview,Genres,PrimaryImageAspectRatio",
        )
        if (!folderId.isNullOrBlank()) query += "FolderId" to folderId
        return requestJson("GET", "$encodedUserPath/Libraries/${encodePathSegment(libraryId)}/Folders", query)
    }

    suspend fun fetchCollections(libraryId: String, startIndex: Int = 0, limit: Int = 60): ItemsPage<MediaItem> =
        requestJson(
            method = "GET",
            path = "$encodedUserPath/Libraries/${encodePathSegment(libraryId)}/Collections",
            query = listOf("StartIndex" to startIndex.toString(), "Limit" to limit.toString()),
        )

    suspend fun fetchItemCollections(itemId: String): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "$encodedUserPath/Items/${encodePathSegment(itemId)}/Collections",
            query = listOf("Limit" to "60"),
        ).items

    suspend fun fetchFavoriteItems(startIndex: Int = 0, limit: Int = 40): ItemsPage<MediaItem> =
        fetchLibraryItems(filters = "IsFavorite", startIndex = startIndex, limit = limit)

    // ==================== Detail & User State ====================

    suspend fun fetchItemDetail(itemId: String): MediaItem =
        requestJson("GET", "$encodedUserPath/Items/${encodePathSegment(itemId)}")

    suspend fun fetchPerson(personId: String): MediaItem =
        requestJson("GET", "$encodedUserPath/Items/${encodePathSegment(personId)}")

    suspend fun fetchPersonItems(personId: String, startIndex: Int = 0, limit: Int = 40): ItemsPage<MediaItem> =
        requestJson(
            method = "GET",
            path = "$encodedUserPath/Items",
            query = listOf(
                "PersonIds" to personId,
                "Recursive" to "true",
                "StartIndex" to startIndex.toString(),
                "Limit" to limit.toString(),
                "Fields" to "Overview,Genres,PrimaryImageAspectRatio",
            ),
        )

    suspend fun fetchSeasons(seriesId: String): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "/api/tv/Shows/${encodePathSegment(seriesId)}/Seasons",
            query = listOf("UserId" to userId),
        ).items

    suspend fun fetchEpisodes(
        seriesId: String,
        seasonId: String? = null,
        startIndex: Int = 0,
        limit: Int = 100,
    ): ItemsPage<MediaItem> {
        val query = mutableListOf(
            "UserId" to userId,
            "StartIndex" to startIndex.toString(),
            "Limit" to limit.toString(),
            "Fields" to "Overview,MediaSources",
        )
        if (!seasonId.isNullOrBlank()) query += "SeasonId" to seasonId
        return requestJson("GET", "/api/tv/Shows/${encodePathSegment(seriesId)}/Episodes", query)
    }

    suspend fun fetchPlaybackTarget(seriesId: String, seasonId: String? = null): MediaItem? {
        val query = mutableListOf("Fields" to "Id,SeasonId")
        if (!seasonId.isNullOrBlank()) query += "SeasonId" to seasonId
        return requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "/api/tv/Shows/${encodePathSegment(seriesId)}/PlaybackTarget",
            query = query,
        ).items.firstOrNull()
    }

    suspend fun fetchNextEpisode(itemId: String): MediaItem? =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/NextEpisode",
        ).items.firstOrNull()

    suspend fun fetchSimilarItems(itemId: String, limit: Int = 12): List<MediaItem> =
        requestJson<ItemsPage<MediaItem>>(
            method = "GET",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/Similar",
            query = listOf("Limit" to limit.toString()),
        ).items

    suspend fun setFavorite(itemId: String, isFavorite: Boolean) {
        requestNoContent(
            method = if (isFavorite) "POST" else "DELETE",
            path = "$encodedUserPath/FavoriteItems/${encodePathSegment(itemId)}",
        )
    }

    suspend fun setPlayed(itemId: String, played: Boolean) {
        requestNoContent(
            method = if (played) "POST" else "DELETE",
            path = "$encodedUserPath/PlayedItems/${encodePathSegment(itemId)}",
        )
    }

    suspend fun hideFromResume(itemId: String) {
        requestNoContent("POST", "$encodedUserPath/Items/${encodePathSegment(itemId)}/HideFromResume")
    }

    // ==================== Maintenance ====================

    suspend fun refreshMetadata(itemId: String, action: MetadataRefreshAction): RefreshRequestResult =
        requestJson(
            method = "POST",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/Refresh",
            query = listOf("Action" to action.rawValue),
        )

    suspend fun fetchRefreshStatus(itemId: String, runId: Int): RefreshStatus =
        requestJson("GET", "/api/tv/Items/${encodePathSegment(itemId)}/Refresh/$runId")

    suspend fun scanLibrary(libraryId: String) {
        requestNoContent("POST", "/api/tv/Items/${encodePathSegment(libraryId)}/Scan")
    }

    suspend fun generateFolderCover(libraryId: String, folderId: String) {
        requestNoContent(
            method = "POST",
            path = "$encodedUserPath/Libraries/${encodePathSegment(libraryId)}/FolderCover",
            query = listOf("FolderId" to folderId),
        )
    }

    suspend fun deleteItem(itemId: String, sourceId: String? = null) {
        var path = "/api/tv/Items/${encodePathSegment(itemId)}"
        if (sourceId != null) {
            if (!sourceId.startsWith("version-")) throw OsmApiException.InvalidUrl(sourceId)
            val version = sourceId.removePrefix("version-").toIntOrNull()
                ?: throw OsmApiException.InvalidUrl(sourceId)
            path += "/Versions/$version"
        }
        requestNoContent("DELETE", path)
    }

    // ==================== Music ====================

    suspend fun fetchMusicRecommended(parentId: String, frequentLimit: Int = 12): MusicRecommendedResponse =
        requestJson(
            method = "GET",
            path = "$encodedUserPath/Music",
            query = listOf("ParentId" to parentId, "Tab" to "recommended", "FrequentLimit" to frequentLimit.toString()),
        )

    suspend fun fetchMusicGroups(
        parentId: String,
        tab: String,
        key: String? = null,
        sortBy: String = "DateCreated",
        sortOrder: String = "Descending",
        shuffleSeed: String? = null,
        startIndex: Int = 0,
        limit: Int = 60,
    ): MusicGroupsResponse {
        val query = mutableListOf(
            "ParentId" to parentId,
            "Tab" to tab,
            "SortBy" to sortBy,
            "SortOrder" to sortOrder,
            "StartIndex" to startIndex.toString(),
            "Limit" to limit.toString(),
        )
        if (!key.isNullOrBlank()) query += "Key" to key
        if (sortBy.equals("Random", ignoreCase = true) && !shuffleSeed.isNullOrBlank()) {
            query += "ShuffleSeed" to shuffleSeed
        }
        return requestJson("GET", "$encodedUserPath/Music", query)
    }

    suspend fun fetchMusicTracks(
        list: MusicTrackQuery,
        startIndex: Int = 0,
        limit: Int = 100,
    ): MusicTracksResponse {
        val query = mutableListOf(
            "Tab" to list.tab,
            "SortBy" to list.sortBy,
            "SortOrder" to list.sortOrder,
            "StartIndex" to startIndex.toString(),
            "Limit" to limit.toString(),
        )
        if (list.parentId.isNotBlank()) query += "ParentId" to list.parentId
        if (!list.key.isNullOrBlank()) query += "Key" to list.key
        if (list.sortBy.equals("Random", ignoreCase = true) && !list.shuffleSeed.isNullOrBlank()) {
            query += "ShuffleSeed" to list.shuffleSeed
        }
        return requestJson("GET", "$encodedUserPath/Music", query)
    }

    suspend fun fetchMusicPlaylists(parentId: String? = null, itemId: String? = null): List<MusicGroup> {
        val query = mutableListOf<Pair<String, String>>()
        if (!parentId.isNullOrBlank()) query += "ParentId" to parentId
        if (!itemId.isNullOrBlank()) query += "ItemId" to itemId
        val resp = requestJson<MusicGroupsResponse>("GET", "$encodedUserPath/Music/Playlists", query)
        return resp.resolvedPlaylists
    }

    suspend fun createMusicPlaylist(name: String): MusicGroup =
        requestJson("POST", "$encodedUserPath/Music/Playlists", bodyJson = buildJsonObject { put("Name", name) }.toString())

    suspend fun deleteMusicPlaylist(key: String) {
        requestNoContent("DELETE", "$encodedUserPath/Music/Playlists/${encodePathSegment(key)}")
    }

    suspend fun addToMusicPlaylist(key: String, itemId: String) {
        requestNoContent(
            method = "POST",
            path = "$encodedUserPath/Music/Playlists/${encodePathSegment(key)}/Items",
            bodyJson = buildJsonObject { put("ItemId", itemId) }.toString(),
        )
    }

    suspend fun removeFromMusicPlaylist(key: String, itemId: String) {
        requestNoContent(
            method = "DELETE",
            path = "$encodedUserPath/Music/Playlists/${encodePathSegment(key)}/Items/${encodePathSegment(itemId)}",
        )
    }

    suspend fun fetchMusicLyrics(itemId: String, mediaSourceId: String? = null): MusicLyricsResponse {
        val query = if (!mediaSourceId.isNullOrBlank()) listOf("MediaSourceId" to mediaSourceId) else emptyList()
        return requestJson("GET", "/api/tv/Audio/${encodePathSegment(itemId)}/Lyrics", query)
    }

    suspend fun fetchMusicVideoSync(videoId: String, trackId: String): MusicVideoSyncResponse =
        requestJson(
            method = "GET",
            path = "/api/tv/Videos/${encodePathSegment(videoId)}/MusicSync",
            query = listOf("TrackId" to trackId),
        )

    // ==================== Photos ====================

    suspend fun fetchPhotoLibraryCounts(): Map<String, Int> {
        val raw = sendRaw("GET", "$encodedUserPath/Photos/Libraries", emptyList(), null, true)
        return runCatching {
            val el = json.parseToJsonElement(raw.decodeToString())
            val obj = el.jsonObject
            val items = obj["items"]?.jsonArray
            if (items != null) {
                buildMap {
                    for (entry in items) {
                        val libObj = entry.jsonObject
                        val id = libObj["id"]?.jsonPrimitive?.intOrNull ?: continue
                        val count = libObj["count"]?.jsonPrimitive?.intOrNull ?: continue
                        put("library-$id", count)
                    }
                }
            } else {
                json.decodeFromJsonElement<Map<String, Int>>(obj)
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun fetchPhotos(
        libraryId: Int? = null,
        personId: Int? = null,
        place: String? = null,
        country: String? = null,
        admin1: String? = null,
        searchQuery: String? = null,
        dateFrom: String? = null,
        dateTo: String? = null,
        sort: String = "taken_at",
        order: String = "desc",
        start: Int = 0,
        limit: Int = 60,
        latestOnly: Boolean = false,
    ): PhotosPageResponse {
        val query = mutableListOf(
            "sort" to sort,
            "order" to order,
            "start" to start.toString(),
            "limit" to limit.toString(),
        )
        if (libraryId != null) query += "library_id" to libraryId.toString()
        if (personId != null) query += "person_ids" to personId.toString()
        if (!country.isNullOrBlank()) query += "country" to country
        if (!admin1.isNullOrBlank()) query += "admin1" to admin1
        if (!place.isNullOrBlank()) query += "city" to place
        if (!searchQuery.isNullOrBlank()) query += "q" to searchQuery.trim()
        if (!dateFrom.isNullOrBlank()) query += "date_from" to dateFrom
        if (!dateTo.isNullOrBlank()) query += "date_to" to dateTo
        if (latestOnly) query += "latest_only" to "true"
        return requestJson("GET", "$encodedUserPath/Photos", query)
    }

    suspend fun fetchPhotoDetail(photoId: Int): PhotoDetailResponse =
        requestJson("GET", "$encodedUserPath/Photos/$photoId")

    suspend fun fetchPhotoTimeline(libraryId: Int?): PhotoTimelineResponse {
        val query = if (libraryId != null) listOf("library_id" to libraryId.toString()) else emptyList()
        return requestJson("GET", "$encodedUserPath/Photos/Timeline", query)
    }

    suspend fun fetchPhotoPeople(libraryId: Int?): PhotoPeopleResponse {
        val query = if (libraryId != null) listOf("library_id" to libraryId.toString()) else emptyList()
        return requestJson("GET", "$encodedUserPath/Photos/People", query)
    }

    suspend fun fetchPhotoPlaces(libraryId: Int?): PhotoPlacesResponse {
        val query = if (libraryId != null) listOf("library_id" to libraryId.toString()) else emptyList()
        return requestJson("GET", "$encodedUserPath/Photos/Places", query)
    }

    // ==================== Playback, Danmaku, Subtitles & Transcode ====================

    suspend fun fetchPlaybackInfo(itemId: String, playSessionId: String? = null): PlaybackInfoResponse {
        val query = mutableListOf("UserId" to userId)
        if (!playSessionId.isNullOrBlank()) query += "PlaySessionId" to playSessionId
        return requestJson("POST", "/api/tv/Items/${encodePathSegment(itemId)}/PlaybackInfo", query)
    }

    suspend fun fetchPreviewThumbnails(itemId: String, mediaSourceId: String): PreviewThumbnails? {
        val data = sendRaw(
            method = "GET",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/PreviewThumbnails",
            query = listOf("MediaSourceId" to mediaSourceId),
            bodyJson = null,
            authenticated = true,
        )
        if (data.isEmpty()) return null
        return decodeJson(data)
    }

    suspend fun fetchDanmaku(itemId: String, playSessionId: String, startSeconds: Double): DanmakuResponse =
        requestJson(
            method = "GET",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/Danmaku",
            query = listOf(
                "start" to (startSeconds * 1000.0).toLong().toString(),
                "session" to playSessionId.take(100),
                "local" to "true",
            ),
        )

    suspend fun fetchDanmakuPreference(): DanmakuPreference =
        requestJson("GET", "/api/tv/Users/Me/Danmaku")

    suspend fun setDanmakuEnabled(enabled: Boolean) {
        requestNoContent("POST", "/api/tv/Users/Me/Danmaku", """{"enabled":$enabled}""")
    }

    suspend fun requestSubtitleTranslation(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        payload: SubtitleTranslationRequest,
    ): SubtitleTranslationResponse {
        val query = if (playSessionId.isNotBlank()) listOf("PlaySessionId" to playSessionId) else emptyList()
        return requestJson(
            method = "POST",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/${encodePathSegment(mediaSourceId)}/SubtitleTranslation",
            query = query,
            bodyJson = json.encodeToString(payload.clamped()),
        )
    }

    suspend fun fetchLiveChapters(itemId: String, mediaSourceId: String, revision: Long): LiveChapters =
        requestJson(
            method = "GET",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/Chapters",
            query = listOf("MediaSourceId" to mediaSourceId, "Revision" to revision.toString()),
        )

    suspend fun fetchSubtitleOffsets(itemId: String, mediaSourceId: String): Map<String, Int> {
        val raw = sendRaw(
            method = "GET",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/SubtitleOffsets",
            query = listOf("MediaSourceId" to mediaSourceId),
            bodyJson = null,
            authenticated = true,
        )
        return runCatching { json.decodeFromString<Map<String, Int>>(raw.decodeToString()) }.getOrDefault(emptyMap())
    }

    suspend fun saveSubtitleOffset(itemId: String, mediaSourceId: String, key: String, offsetMs: Int) {
        val body = buildJsonObject {
            put("MediaSourceId", mediaSourceId)
            put("Key", key)
            put("OffsetMs", offsetMs)
        }.toString()
        requestNoContent("POST", "/api/tv/Items/${encodePathSegment(itemId)}/SubtitleOffsets", body)
    }

    suspend fun requestTranscode(itemId: String, payload: TranscodeRequest): TranscodeResponse =
        requestJson(
            method = "POST",
            path = "/api/tv/Items/${encodePathSegment(itemId)}/Transcode",
            bodyJson = json.encodeToString(payload),
        )

    suspend fun stopTranscode(sessionId: String) {
        if (sessionId.isBlank()) return
        runCatching { requestNoContent("DELETE", "/api/tv/Transcodes/${encodePathSegment(sessionId)}") }
    }

    suspend fun reportPlaybackStarted(payload: PlaybackReportPayload) {
        runCatching { requestNoContent("POST", "/api/tv/Sessions/Playing", json.encodeToString(payload)) }
    }

    suspend fun reportPlaybackProgress(payload: PlaybackReportPayload) {
        runCatching { requestNoContent("POST", "/api/tv/Sessions/Playing/Progress", json.encodeToString(payload)) }
    }

    suspend fun reportPlaybackStopped(payload: PlaybackReportPayload): Boolean =
        runCatching {
            requestNoContent("POST", "/api/tv/Sessions/Playing/Stopped", json.encodeToString(payload))
            true
        }.getOrDefault(false)

    // ==================== Discovery, Cloud Resources & Admin ====================

    suspend fun fetchDiscoveryOptions(kind: DiscoveryKind): DiscoveryOptions =
        requestJson("GET", "/api/tv/discover/options", listOf("media_type" to kind.rawValue))

    suspend fun fetchDiscoveryPage(filter: DiscoveryFilter, page: Int): DiscoveryPage {
        val payload = buildJsonObject {
            put("page", page)
            if (filter.genre.isNotBlank()) put("genre", filter.genre)
            if (filter.region.isNotBlank()) put("region", filter.region)
            if (filter.year.isNotBlank()) put("year", filter.year)
            if (filter.sort.isNotBlank()) put("sort", filter.sort)
            if (filter.provider.isNotBlank()) put("provider", filter.provider)
        }
        val raw = sendRaw("POST", "/api/tv/discover/query/${filter.kind.rawValue}", emptyList(), payload.toString(), true)
        return parseDiscoveryPage(raw.decodeToString(), filter.kind, page)
    }

    suspend fun searchDiscovery(term: String, moviePage: Int = 1, seriesPage: Int = 1): List<DiscoveryItem> {
        val payload = buildJsonObject {
            put("query", term)
            put("movie_page", moviePage)
            put("series_page", seriesPage)
        }
        val raw = sendRaw("POST", "/api/tv/discover/search", emptyList(), payload.toString(), true)
        val root = runCatching { json.parseToJsonElement(raw.decodeToString()).jsonObject }.getOrNull()
            ?: return emptyList()
        val movies = root["movies"]?.jsonObject?.get("results")?.jsonArray
            ?: root["movie"]?.jsonArray ?: JsonArray(emptyList())
        val series = root["series"]?.jsonObject?.get("results")?.jsonArray
            ?: root["tv"]?.jsonArray ?: JsonArray(emptyList())
        return parseDiscoveryArray(movies, DiscoveryKind.Movie) + parseDiscoveryArray(series, DiscoveryKind.Series)
    }

    suspend fun fetchDiscoverySeries(tmdbId: String): DiscoverySeries =
        requestJson("GET", "/api/tv/discover/series/${encodePathSegment(tmdbId)}")

    suspend fun fetchDiscoveryCredits(item: DiscoveryItem): DiscoveryCredits =
        requestJson("GET", "/api/tv/discover/media/${item.discoveryKind.rawValue}/${encodePathSegment(item.tmdbId)}/credits")

    suspend fun subscribe(item: DiscoveryItem, season: DiscoverySeason? = null) {
        val payload = buildJsonObject {
            put("tmdb_id", item.tmdbId)
            put("media_type", item.discoveryKind.rawValue)
            put("title", item.title)
            if (season != null) put("season", season.seasonNumber)
        }
        requestNoContent("POST", "/api/tv/discover/subscribe", payload.toString())
    }

    suspend fun fetchCloudResources(source: ResourceSource, item: DiscoveryItem, season: Int? = null): List<CloudResource> {
        val query = mutableListOf(
            "tmdb_id" to item.tmdbId,
            "media_type" to item.discoveryKind.rawValue,
            "title" to item.title,
        )
        if (season != null) query += "season" to season.toString()
        val raw = sendRaw("GET", source.path, query, null, true)
        return parseCloudResources(raw.decodeToString(), source)
    }

    suspend fun acquireCloudResource(
        resource: CloudResource,
        item: DiscoveryItem,
        season: Int? = null,
    ): AcquisitionResponse {
        val path = when (resource.source) {
            ResourceSource.CloudPan.rawValue -> "/api/tv/discover/cloud-resources/acquire"
            ResourceSource.Pt.rawValue -> "/api/tv/discover/pt-resources/acquire"
            else -> "/api/tv/discover/shared-resources/acquire"
        }
        val payload = buildJsonObject {
            put("tmdb_id", item.tmdbId)
            put("media_type", item.discoveryKind.rawValue)
            put("title", item.title)
            put("resource_id", resource.id)
            if (resource.shareUrl.isNotBlank()) put("share_url", resource.shareUrl)
            if (resource.pickCode.isNotBlank()) put("pick_code", resource.pickCode)
            if (season != null) put("season", season)
        }
        return requestJson("POST", path, bodyJson = payload.toString())
    }

    suspend fun fetchAcquireStatus(runId: Int): AcquireStatus =
        requestJson("GET", "/api/tv/discover/acquire-status/$runId")

    suspend fun fetchIngestUpdates(afterCursor: String?): IngestUpdates {
        val query = if (!afterCursor.isNullOrBlank()) listOf("After" to afterCursor) else emptyList()
        return requestJson("GET", "$encodedUserPath/IngestUpdates", query)
    }

    suspend fun fetchSystemResourceUsage(): SystemResourceUsage =
        requestJson("GET", "/api/system/resource-usage")

    suspend fun fetchSubscriptionOverview(): SubscriptionOverview =
        requestJson("GET", "/api/subscriptions/overview")

    suspend fun fetchActiveSessions(): List<ActivePlaybackSession> {
        val raw = sendRaw("GET", "/api/sessions/active", emptyList(), null, true)
        return runCatching {
            val el = json.parseToJsonElement(raw.decodeToString())
            val arr = if (el is JsonArray) el else el.jsonObject["sessions"]?.jsonArray ?: JsonArray(emptyList())
            json.decodeFromJsonElement<List<ActivePlaybackSession>>(arr)
        }.getOrDefault(emptyList())
    }

    suspend fun checkAppUpdate(manifestUrl: String): AppUpdateRelease {
        if (!manifestUrl.startsWith("https://", ignoreCase = true)) {
            throw OsmApiException.InvalidUrl(manifestUrl)
        }
        return withContext(Dispatchers.IO) {
            var currentUrl = manifestUrl
            var hops = 0
            while (hops < 5) {
                hops++
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", identity.userAgent)
                    .header("Accept", "application/json")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location")
                            ?: throw OsmApiException.TransportError("更新地址跳转无效")
                        val next = resp.request.url.resolve(loc)?.toString()
                            ?: throw OsmApiException.InvalidUrl(loc)
                        if (!next.startsWith("https://", ignoreCase = true)) {
                            throw OsmApiException.UntrustedRedirect(next)
                        }
                        currentUrl = next
                    } else if (resp.code == 404) {
                        throw OsmApiException.HttpError(404, "发行仓库尚未提供正式版本")
                    } else if (resp.code !in 200..299) {
                        throw OsmApiException.HttpError(resp.code, "更新服务暂不可用")
                    } else {
                        val text = resp.body?.string().orEmpty()
                        return@withContext runCatching {
                            json.decodeFromString<AppUpdateRelease>(text)
                        }.getOrElse { throw OsmApiException.DecodingError(it.message.orEmpty()) }
                    }
                }
            }
            throw OsmApiException.TransportError("更新服务跳转过多")
        }
    }

    // ==================== Core Transport ====================

    private suspend inline fun <reified T> requestJson(
        method: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        bodyJson: String? = null,
        authenticated: Boolean = true,
    ): T {
        val bytes = sendRaw(method, path, query, bodyJson, authenticated)
        return decodeJson(bytes)
    }

    private inline fun <reified T> decodeJson(bytes: ByteArray): T =
        runCatching { json.decodeFromString<T>(bytes.decodeToString()) }
            .getOrElse { throw OsmApiException.DecodingError(it.message ?: "JSON 解析异常") }

    private suspend fun requestNoContent(
        method: String,
        path: String,
        bodyJson: String? = null,
        query: List<Pair<String, String>> = emptyList(),
        authenticated: Boolean = true,
    ) {
        sendRaw(method, path, query, bodyJson, authenticated)
    }

    private suspend fun sendRaw(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        bodyJson: String?,
        authenticated: Boolean,
        isRetryAfterRouteRefresh: Boolean = false,
    ): ByteArray {
        val base = currentEndpoint()
        val urlString = buildUrl(base, path, query)
        val initialHttpUrl = urlString.toHttpUrlOrNull() ?: throw OsmApiException.InvalidUrl(urlString)

        val requestBody = when {
            bodyJson != null -> bodyJson.toRequestBody(JSON_MEDIA_TYPE)
            method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody(null)
            else -> null
        }

        try {
            return withContext(Dispatchers.IO) {
                var currentUrl = initialHttpUrl
                var sameOriginHops = 0
                while (true) {
                    val reqBuilder = Request.Builder()
                        .url(currentUrl)
                        .method(method, requestBody)
                        .header("Accept", "application/json")
                    if (bodyJson != null) {
                        reqBuilder.header("Content-Type", "application/json")
                    }
                    identity.headers(if (authenticated) accessToken else null)
                        .forEach { (k, v) -> reqBuilder.header(k, v) }
                    if (authenticated && path.startsWith("/api/tv/")) {
                        lockedPreferencesHeader?.let { reqBuilder.header("X-ETKN-Locked-Preferences", it) }
                    }

                    val nextUrlOrNull = client.newCall(reqBuilder.build()).execute().use { resp ->
                        val code = resp.code
                        val data = resp.body?.bytes() ?: ByteArray(0)
                        if (code in 200..299) {
                            return@withContext data
                        }
                        if (code in 300..399) {
                            val location = resp.header("Location").orEmpty()
                            val resolved = if (location.isNotBlank()) currentUrl.resolve(location) else null
                            if (resolved != null &&
                                sameOriginHops < 3 &&
                                OsmUrlNormalizer.isTrustedSameOriginRedirect(currentUrl.toString(), resolved.toString())
                            ) {
                                return@use resolved
                            }
                            throw RedirectInterceptException(location)
                        }
                        val detail = runCatching {
                            val err = json.decodeFromString<ErrorDetailPayload>(data.decodeToString())
                            err.detail ?: err.message ?: ""
                        }.getOrDefault("")
                        when (code) {
                            401 -> throw OsmApiException.Unauthorized(detail)
                            403 -> throw OsmApiException.Forbidden(detail)
                            else -> throw OsmApiException.HttpError(code, detail)
                        }
                    }
                    if (nextUrlOrNull != null) {
                        currentUrl = nextUrlOrNull
                        sameOriginHops++
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                ByteArray(0)
            }
        } catch (redirect: RedirectInterceptException) {
            if (!isRetryAfterRouteRefresh &&
                serverEntry.startsWith("https://", ignoreCase = true) &&
                routeResolver.invalidate(serverEntry, base, force = true)
            ) {
                val refreshed = runCatching { routeResolver.endpoint(serverEntry) }.getOrNull()
                if (refreshed != null && refreshed != base) {
                    return sendRaw(method, path, query, bodyJson, authenticated, isRetryAfterRouteRefresh = true)
                }
            }
            throw OsmApiException.UntrustedRedirect(redirect.location)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OsmApiException) {
            throw e
        } catch (e: ServerRouteException) {
            throw e
        } catch (e: IOException) {
            if (!isRetryAfterRouteRefresh && base != serverEntry) {
                routeResolver.invalidate(serverEntry, base, force = true)
                val isSentOnce = path.endsWith("-resources/acquire") ||
                    (method == "DELETE" && path.startsWith("/api/tv/Items/"))
                if (isSentOnce && e !is ConnectException) {
                    throw OsmApiException.TransportError(e.message ?: "网络连接中断")
                }
                return sendRaw(method, path, query, bodyJson, authenticated, isRetryAfterRouteRefresh = true)
            }
            throw OsmApiException.TransportError(e.message ?: "网络请求失败")
        }
    }

    private class RedirectInterceptException(val location: String) : Exception()

    private fun parseDiscoveryPage(raw: String, kind: DiscoveryKind, page: Int): DiscoveryPage {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return DiscoveryPage(emptyList(), page, page)
        val arr = root["results"]?.jsonArray ?: root["items"]?.jsonArray ?: JsonArray(emptyList())
        val totalPages = root["total_pages"]?.jsonPrimitive?.intOrNull ?: page
        return DiscoveryPage(parseDiscoveryArray(arr, kind), page, maxOf(page, totalPages))
    }

    private fun parseDiscoveryArray(arr: JsonArray, fallbackKind: DiscoveryKind): List<DiscoveryItem> =
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val tmdbId = obj["tmdb_id"]?.jsonPrimitive?.contentOrNull
                ?: obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            DiscoveryItem(
                tmdbId = tmdbId,
                kind = obj["media_type"]?.jsonPrimitive?.contentOrNull ?: fallbackKind.rawValue,
                title = obj["title"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: "",
                originalTitle = obj["original_title"]?.jsonPrimitive?.contentOrNull
                    ?: obj["original_name"]?.jsonPrimitive?.contentOrNull,
                overview = obj["overview"]?.jsonPrimitive?.contentOrNull,
                posterUrl = obj["poster_url"]?.jsonPrimitive?.contentOrNull
                    ?: obj["poster_path"]?.jsonPrimitive?.contentOrNull,
                backdropUrl = obj["backdrop_url"]?.jsonPrimitive?.contentOrNull,
                year = obj["year"]?.jsonPrimitive?.contentOrNull
                    ?: obj["release_date"]?.jsonPrimitive?.contentOrNull?.take(4)
                    ?: obj["first_air_date"]?.jsonPrimitive?.contentOrNull?.take(4),
                rating = obj["rating"]?.jsonPrimitive?.doubleOrNull
                    ?: obj["vote_average"]?.jsonPrimitive?.doubleOrNull,
                inLibrary = obj["in_library"]?.jsonPrimitive?.booleanOrNull ?: false,
                localItemId = obj["local_item_id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["item_id"]?.jsonPrimitive?.contentOrNull,
                subscribed = obj["subscribed"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }

    private fun parseCloudResources(raw: String, source: ResourceSource): List<CloudResource> {
        val el = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr = when (el) {
            is JsonArray -> el
            is JsonObject -> el["items"]?.jsonArray ?: el["results"]?.jsonArray ?: el["resources"]?.jsonArray
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapIndexedNotNull { idx, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            CloudResource(
                id = obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["resource_id"]?.jsonPrimitive?.contentOrNull ?: "${source.rawValue}-$idx",
                source = source.rawValue,
                title = obj["title"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: "未命名资源",
                sizeText = obj["size_text"]?.jsonPrimitive?.contentOrNull
                    ?: obj["size"]?.jsonPrimitive?.contentOrNull ?: "",
                resolution = obj["resolution"]?.jsonPrimitive?.contentOrNull
                    ?: obj["quality"]?.jsonPrimitive?.contentOrNull ?: "",
                shareUrl = obj["share_url"]?.jsonPrimitive?.contentOrNull
                    ?: obj["url"]?.jsonPrimitive?.contentOrNull ?: "",
                pickCode = obj["pick_code"]?.jsonPrimitive?.contentOrNull ?: "",
                seeders = obj["seeders"]?.jsonPrimitive?.intOrNull ?: 0,
                isFree = obj["is_free"]?.jsonPrimitive?.booleanOrNull ?: false,
                isRecommended = obj["passed"]?.jsonPrimitive?.booleanOrNull ?: true,
                extraJson = obj.toString(),
            )
        }
    }

    companion object {
        private const val CLIENT_PREFERENCES_PATH = "/api/tv/Users/Me/ClientPreferences"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun numericLibraryId(rawLibraryId: String): Int? =
            rawLibraryId.removePrefix("library-").toIntOrNull()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun buildUrl(base: String, path: String, query: List<Pair<String, String>>): String {
            val cleanBase = OsmUrlNormalizer.normalizeBaseUrl(base)
            val cleanPath = if (path.startsWith("/")) path else "/$path"
            if (query.isEmpty()) return cleanBase + cleanPath
            val encoded = query.joinToString("&") { (k, v) ->
                "${encodeQueryParam(k)}=${encodeQueryParam(v)}"
            }
            return "$cleanBase$cleanPath?$encoded"
        }

        private fun encodePathSegment(raw: String): String =
            URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

        private fun encodeQueryParam(raw: String): String =
            URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

        /**
         * Probes `<entry>/api/health` (without following redirects automatically).
         * If an HTTPS entry redirects to a validated Cloudflare dynamic-port destination, follows
         * once and validates `/api/tv/System/Info/Public`.
         */
        suspend fun probeEntry(
            entry: String,
            httpClient: OkHttpClient,
            identity: OsmClientIdentity,
            json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
        ): ProbedInstance = withContext(Dispatchers.IO) {
            val normalized = OsmUrlNormalizer.normalizeBaseUrl(entry)
            if (OsmUrlNormalizer.parseUri(normalized) == null) {
                throw ServerRouteException.InvalidEntryUrl()
            }
            val noRedirectClient = httpClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

            var resolvedBase = normalized
            val healthReq = Request.Builder()
                .url("$normalized/api/health")
                .header("User-Agent", identity.userAgent)
                .build()

            noRedirectClient.newCall(healthReq).execute().use { resp ->
                when (resp.code) {
                    in 200..299 -> {
                        val health = runCatching {
                            json.decodeFromString<HealthPayload>(resp.body?.string().orEmpty())
                        }.getOrNull()
                        if (health?.status != "ok") {
                            throw ServerRouteException.ProbeFailed("服务器健康检查未就绪")
                        }
                    }
                    in 300..399 -> {
                        val loc = resp.header("Location")
                            ?: throw ServerRouteException.UntrustedRedirect("")
                        resolvedBase = ServerRouteResolver.validatedRedirectDestination(normalized, loc)
                        val redirectedHealth = Request.Builder()
                            .url("$resolvedBase/api/health")
                            .header("User-Agent", identity.userAgent)
                            .build()
                        noRedirectClient.newCall(redirectedHealth).execute().use { r2 ->
                            if (r2.code !in 200..299) {
                                throw ServerRouteException.ProbeFailed("动态端口节点不可达 (HTTP ${r2.code})")
                            }
                        }
                    }
                    else -> throw ServerRouteException.ProbeFailed("服务器健康检查失败 (HTTP ${resp.code})")
                }
            }

            val infoReq = Request.Builder()
                .url("$resolvedBase/api/tv/System/Info/Public")
                .header("User-Agent", identity.userAgent)
                .build()
            noRedirectClient.newCall(infoReq).execute().use { resp ->
                if (resp.code !in 200..299) {
                    throw ServerRouteException.ProbeFailed("无法获取 OSM 服务器信息 (HTTP ${resp.code})")
                }
                val info = runCatching {
                    json.decodeFromString<ServerPublicInfo>(resp.body?.string().orEmpty())
                }.getOrElse { throw ServerRouteException.ProbeFailed("服务器信息解析失败") }
                if (info.id.isBlank()) throw ServerRouteException.MissingServerIdentity()
                ProbedInstance(
                    address = resolvedBase,
                    serverId = info.id,
                    serverName = info.serverName,
                    isOsm = info.isOsmServer,
                )
            }
        }
    }
}
