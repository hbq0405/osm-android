package com.onestopmedia.osm.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.YearMonth
import java.util.Locale

// ==================== Music Models ====================

@Serializable
data class MusicArtistImage(
    @SerialName("ItemId") val itemId: String = "",
    @SerialName("Tag") val tag: String = "",
    @SerialName("Index") val index: Int = 0,
)

@Serializable
data class MusicGroup(
    @SerialName("Key") val key: String = "",
    @SerialName("Kind") val kind: String = "albums",
    @SerialName("Name") val name: String = "",
    @SerialName("Subtitle") val subtitle: String? = null,
    @SerialName("Artist") val artist: String? = null,
    @SerialName("ArtistKey") val artistKey: String? = null,
    @SerialName("Count") val count: Int = 0,
    @SerialName("VideoCount") val videoCount: Int = 0,
    @SerialName("ItemCount") val itemCount: Int = 0,
    @SerialName("Category") val category: String? = null,
    @SerialName("ArtworkHash") val artworkHash: String? = null,
    @SerialName("ArtistImage") val artistImage: MusicArtistImage? = null,
    @SerialName("Id") val representativeItemId: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("CoverItemId") val coverItemId: String? = null,
    @SerialName("CoverImageTag") val coverImageTag: String? = null,
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("Editable") val editable: Boolean = false,
) {
    val resolvedCount: Int get() = if (count > 0) count else itemCount
    val resolvedSubtitle: String?
        get() = subtitle?.takeIf { it.isNotBlank() }
            ?: artist?.takeIf { it.isNotBlank() }
            ?: resolvedCount.takeIf { it > 0 }?.let { "$it 首" }
}

@Serializable
data class MusicRecommendedResponse(
    @SerialName("Latest") val latest: List<MusicGroup> = emptyList(),
    @SerialName("Recent") val recent: List<MediaItem> = emptyList(),
    @SerialName("Frequent") val frequent: List<MediaItem> = emptyList(),
    @SerialName("RecentAlbums") val recentAlbums: List<MusicGroup> = emptyList(),
    @SerialName("RecentTracks") val recentTracks: List<MediaItem> = emptyList(),
    @SerialName("Playlists") val playlists: List<MusicGroup> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
) {
    val resolvedLatestAlbums: List<MusicGroup> get() = latest.ifEmpty { recentAlbums }
    val resolvedRecentTracks: List<MediaItem> get() = recent.ifEmpty { recentTracks }
}

@Serializable
data class MusicGroupsResponse(
    @SerialName("Items") val items: List<MusicGroup> = emptyList(),
    @SerialName("Playlists") val playlists: List<MusicGroup> = emptyList(),
    @SerialName("Folders") val folders: List<MusicGroup> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
    @SerialName("StartIndex") val startIndex: Int = 0,
) {
    val resolvedPlaylists: List<MusicGroup> get() = playlists.ifEmpty { items }
    val resolvedFolders: List<MusicGroup> get() = folders.ifEmpty { items }
}

@Serializable
data class MusicTracksResponse(
    @SerialName("Items") val items: List<MediaItem> = emptyList(),
    @SerialName("Folders") val folders: List<MusicGroup> = emptyList(),
    @SerialName("Videos") val videos: List<MediaItem> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
    @SerialName("StartIndex") val startIndex: Int = 0,
)

data class MusicTrackQuery(
    val parentId: String = "",
    val tab: String = "songs",
    val key: String? = null,
    val sortBy: String = "DateCreated",
    val sortOrder: String = "Descending",
    val shuffleSeed: String? = null,
)

@Serializable
data class MusicLyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
)

@Serializable
data class MusicLyricsResponse(
    @SerialName("Lyrics") val rawLyrics: String? = null,
    @SerialName("Synced") val synced: Boolean = false,
) {
    fun parsedLines(): List<MusicLyricLine> = LrcParser.parse(rawLyrics.orEmpty())
}

object LrcParser {
    private val timeRegex = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

    fun parse(raw: String): List<MusicLyricLine> {
        if (raw.isBlank()) return emptyList()
        val lines = mutableListOf<MusicLyricLine>()
        for (line in raw.lineSequence()) {
            val matches = timeRegex.findAll(line).toList()
            if (matches.isEmpty()) continue
            val content = line.replace(timeRegex, "").trim()
            if (content.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = m.groupValues[3]
                val ms = when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                lines.add(MusicLyricLine(min * 60_000L + sec * 1_000L + ms, content))
            }
        }
        return lines.sortedBy { it.timeMs }
    }

    fun activeLineIndex(lines: List<MusicLyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var low = 0
        var high = lines.lastIndex
        var ans = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return ans
    }
}

@Serializable
data class MusicVideoSyncResponse(
    @SerialName("OffsetMs") val offsetMs: Long = 0L,
    @SerialName("Confidence") val confidence: Double = 0.0,
    @SerialName("TrackId") val trackId: String? = null,
)

enum class MusicRepeatMode(val label: String) {
    ListLoop("列表循环"),
    SingleLoop("单曲循环"),
    Shuffle("随机播放"),
}

data class MusicQueueState(
    val queue: List<MediaItem> = emptyList(),
    val currentIndex: Int = -1,
    val repeatMode: MusicRepeatMode = MusicRepeatMode.ListLoop,
) {
    val currentTrack: MediaItem? get() = queue.getOrNull(currentIndex)

    fun nextIndex(userInitiated: Boolean = false): Int? {
        if (queue.isEmpty()) return null
        if (!userInitiated && repeatMode == MusicRepeatMode.SingleLoop && currentIndex in queue.indices) {
            return currentIndex
        }
        if (repeatMode == MusicRepeatMode.Shuffle && queue.size > 1) {
            val candidates = queue.indices.filter { it != currentIndex }
            return candidates.random()
        }
        return if (currentIndex + 1 < queue.size) currentIndex + 1 else 0
    }

    fun previousIndex(): Int? {
        if (queue.isEmpty()) return null
        return if (currentIndex - 1 >= 0) currentIndex - 1 else queue.lastIndex
    }
}

// ==================== Photo Models ====================

@Serializable
data class PhotoAsset(
    val id: Int,
    @SerialName("library_id") val libraryId: Int? = null,
    val filename: String = "",
    val path: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val orientation: Int? = null,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
    @SerialName("taken_at") val takenAt: String? = null,
    @SerialName("taken_at_source") val takenAtSource: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("loc_country") val locCountry: String? = null,
    @SerialName("loc_admin1") val locAdmin1: String? = null,
    @SerialName("loc_city") val locCity: String? = null,
    @SerialName("loc_lat") val locLat: Double? = null,
    @SerialName("loc_lon") val locLon: Double? = null,
    @SerialName("camera_make") val cameraMake: String? = null,
    @SerialName("camera_model") val cameraModel: String? = null,
    @SerialName("lens_model") val lensModel: String? = null,
    @SerialName("focal_length") val focalLength: Double? = null,
    val aperture: Double? = null,
    @SerialName("exposure_time") val exposureTime: String? = null,
    val iso: Int? = null,
    @SerialName("person_names") val personNames: List<String>? = null,
    val score: Double? = null,
    @SerialName("is_hidden") val isHidden: Boolean = false,
) {
    val displayFilename: String get() = filename.ifBlank { "IMG_$id" }
    val locationDisplay: String?
        get() = listOfNotNull(locCountry, locAdmin1, locCity)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")
            .takeIf { it.isNotBlank() }
}

@Serializable
data class PhotosPageResponse(
    val items: List<PhotoAsset> = emptyList(),
    val total: Int = 0,
    val start: Int = 0,
    val sort: String? = null,
)

@Serializable
data class PhotoFace(
    val id: Int,
    @SerialName("person_id") val personId: Int? = null,
    @SerialName("person_name") val personName: String? = null,
    val score: Double? = null,
    @SerialName("is_hidden") val isHidden: Boolean = false,
)

@Serializable
data class PhotoDetailResponse(
    val asset: PhotoAsset,
    val faces: List<PhotoFace> = emptyList(),
)

@Serializable
data class PhotoTimelineMonth(
    val month: String,
    val count: Int = 0,
    @SerialName("cover_asset_id") val coverAssetId: Int? = null,
) {
    fun dateRange(): Pair<String, String>? {
        val parts = month.split("-")
        if (parts.size != 2) return null
        val year = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (m !in 1..12) return null
        val ym = YearMonth.of(year, m)
        val from = String.format(Locale.ROOT, "%04d-%02d-01", year, m)
        val to = String.format(Locale.ROOT, "%04d-%02d-%02d", year, m, ym.lengthOfMonth())
        return from to to
    }
}

@Serializable
data class PhotoTimelineResponse(
    val items: List<PhotoTimelineMonth> = emptyList(),
    val months: List<PhotoTimelineMonth> = emptyList(),
) {
    val resolvedMonths: List<PhotoTimelineMonth> get() = items.ifEmpty { months }
}

@Serializable
data class PhotoPerson(
    val id: Int,
    @SerialName("library_id") val libraryId: Int? = null,
    val name: String = "",
    @SerialName("photo_count") val photoCount: Int = 0,
    @SerialName("cover_asset_id") val coverAssetId: Int? = null,
    @SerialName("cover_face_id") val coverFaceId: Int? = null,
    @SerialName("is_hidden") val isHidden: Boolean = false,
) {
    val displayName: String get() = name.ifBlank { "未命名 #$id" }
}

@Serializable
data class PhotoPeopleResponse(
    val items: List<PhotoPerson> = emptyList(),
    val people: List<PhotoPerson> = emptyList(),
    val total: Int = 0,
) {
    val resolvedPeople: List<PhotoPerson> get() = items.ifEmpty { people }
}

@Serializable
data class PhotoPlace(
    val name: String = "",
    val country: String? = null,
    val admin1: String? = null,
    val city: String? = null,
    val count: Int = 0,
    @SerialName("cover_asset_id") val coverAssetId: Int? = null,
    val lat: Double? = null,
    val lon: Double? = null,
) {
    val displayTitle: String
        get() = city?.takeIf { it.isNotBlank() }
            ?: name.takeIf { it.isNotBlank() }
            ?: admin1?.takeIf { it.isNotBlank() }
            ?: country?.takeIf { it.isNotBlank() }
            ?: "未知地点"

    val displaySubtitle: String
        get() = listOfNotNull(country, admin1)
            .filter { it.isNotBlank() && it != displayTitle }
            .distinct()
            .joinToString(" · ")
}

@Serializable
data class PhotoPlacesResponse(
    val cities: List<PhotoPlace> = emptyList(),
    val places: List<PhotoPlace> = emptyList(),
) {
    val resolvedPlaces: List<PhotoPlace> get() = cities.ifEmpty { places }
}

// ==================== Discovery, Cloud Resources, Admin & Update Models ====================

enum class DiscoveryKind(val rawValue: String, val label: String) {
    Movie("movie", "电影"),
    Series("series", "剧集"),
}

@Serializable
data class DiscoveryOption(
    val value: String = "",
    val label: String = "",
)

@Serializable
data class DiscoveryOptions(
    val genres: List<DiscoveryOption> = emptyList(),
    val regions: List<DiscoveryOption> = emptyList(),
    val years: List<DiscoveryOption> = emptyList(),
    val sorts: List<DiscoveryOption> = emptyList(),
    val providers: List<DiscoveryOption> = emptyList(),
)

data class DiscoveryFilter(
    val kind: DiscoveryKind = DiscoveryKind.Movie,
    val genre: String = "",
    val region: String = "",
    val year: String = "",
    val sort: String = "popular",
    val provider: String = "",
)

@Serializable
data class DiscoveryItem(
    val tmdbId: String = "",
    val kind: String = "movie",
    val title: String = "",
    val originalTitle: String? = null,
    val overview: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String? = null,
    val rating: Double? = null,
    val inLibrary: Boolean = false,
    val localItemId: String? = null,
    val subscribed: Boolean = false,
) {
    val id: String get() = "$kind:$tmdbId"
    val discoveryKind: DiscoveryKind
        get() = if (kind.equals("series", true) || kind.equals("tv", true)) DiscoveryKind.Series else DiscoveryKind.Movie
}

@Serializable
data class DiscoverySeason(
    @SerialName("season_number") val seasonNumber: Int = 1,
    val name: String = "",
    @SerialName("episode_count") val episodeCount: Int = 0,
    @SerialName("air_date") val airDate: String? = null,
    @SerialName("poster_url") val posterUrl: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("in_library") val inLibrary: Boolean = false,
    val subscribed: Boolean = false,
) {
    val resolvedPosterUrl: String?
        get() = posterUrl?.takeIf { it.isNotBlank() } ?: posterPath?.takeIf { it.isNotBlank() }
}

@Serializable
data class DiscoverySeries(
    @SerialName("tmdb_id") val tmdbId: String = "",
    val title: String = "",
    val overview: String? = null,
    @SerialName("poster_url") val posterUrl: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_url") val backdropUrl: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val seasons: List<DiscoverySeason> = emptyList(),
) {
    val resolvedPosterUrl: String?
        get() = posterUrl?.takeIf { it.isNotBlank() } ?: posterPath?.takeIf { it.isNotBlank() }
    val resolvedBackdropUrl: String?
        get() = backdropUrl?.takeIf { it.isNotBlank() } ?: backdropPath?.takeIf { it.isNotBlank() }
}

@Serializable
data class DiscoveryPerson(
    val id: String = "",
    val name: String = "",
    val role: String? = null,
    @SerialName("profile_url") val profileUrl: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
) {
    val resolvedProfileUrl: String?
        get() = profileUrl?.takeIf { it.isNotBlank() } ?: profilePath?.takeIf { it.isNotBlank() }
}

@Serializable
data class DiscoveryCredits(
    val cast: List<DiscoveryPerson> = emptyList(),
    val crew: List<DiscoveryPerson> = emptyList(),
)

data class DiscoveryPage(
    val items: List<DiscoveryItem> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
) {
    val hasMore: Boolean get() = page < totalPages
}

enum class ResourceSource(val rawValue: String, val label: String, val path: String) {
    SharedPool("shared", "共享资源池", "/api/tv/discover/shared-resources"),
    CloudPan("cloud", "云盘搜索", "/api/tv/discover/cloud-resources"),
    Pt("pt", "PT 站资源", "/api/tv/discover/pt-resources"),
}

@Serializable
data class CloudResource(
    val id: String = "",
    val source: String = "shared",
    val title: String = "",
    val sizeText: String = "",
    val resolution: String = "",
    val shareUrl: String = "",
    val pickCode: String = "",
    val seeders: Int = 0,
    val isFree: Boolean = false,
    val isRecommended: Boolean = true,
    val extraJson: String = "",
)

@Serializable
data class AcquisitionResponse(
    @SerialName("workflow_run_id") val runId: Int = 0,
    val message: String? = null,
)

@Serializable
data class AcquireStatus(
    val finished: Boolean = false,
    val failed: Boolean = false,
    val message: String? = null,
    @SerialName("ingest_items") val ingestedCount: Int = 0,
)

@Serializable
data class IngestUpdate(
    @SerialName("EventId") val eventId: String = "",
    @SerialName("Id") val itemId: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("Outcome") val outcome: String = "",
)

@Serializable
data class IngestUpdates(
    @SerialName("Items") val items: List<IngestUpdate> = emptyList(),
    @SerialName("Cursor") val cursor: String? = null,
    @SerialName("HasMore") val hasMore: Boolean = false,
)

@Serializable
data class SystemResourceUsage(
    @SerialName("cpu_percent") val cpuPercent: Double = 0.0,
    @SerialName("memory_used_bytes") val memoryUsedBytes: Long = 0L,
    @SerialName("memory_limit_bytes") val memoryLimitBytes: Long = 0L,
    @SerialName("memory_percent") val memoryPercent: Double = 0.0,
    @SerialName("uptime_seconds") val uptimeSeconds: Long = 0L,
)

@Serializable
data class SubscriptionOverview(
    @SerialName("total_count") val totalCount: Int = 0,
    @SerialName("resolving_count") val resolvingCount: Int = 0,
    @SerialName("washing_count") val washingCount: Int = 0,
    @SerialName("completed_count") val completedCount: Int = 0,
)

@Serializable
data class ActivePlaybackSession(
    @SerialName("session_id") val sessionId: String = "",
    @SerialName("user_name") val userName: String = "",
    @SerialName("client_name") val clientName: String = "",
    @SerialName("device_name") val deviceName: String = "",
    @SerialName("item_name") val itemName: String = "",
    @SerialName("series_name") val seriesName: String? = null,
    @SerialName("delivery_mode") val deliveryMode: String? = null,
    @SerialName("position_seconds") val positionSeconds: Double = 0.0,
    @SerialName("duration_seconds") val durationSeconds: Double = 0.0,
)

@Serializable
data class AppUpdateRelease(
    val version: String = "",
    @SerialName("version_code") val versionCode: Int = 0,
    val url: String = "",
    val sha256: String = "",
    val size: Long = 0L,
    val notes: String = "",
)
