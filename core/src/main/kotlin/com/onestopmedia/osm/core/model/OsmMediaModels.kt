package com.onestopmedia.osm.core.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

@Serializable(with = ItemsPageSerializer::class)
data class ItemsPage<T>(
    @SerialName("Items") val items: List<T> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = items.size,
    @SerialName("StartIndex") val startIndex: Int = 0,
    @SerialName("NextStartIndex") val nextStartIndex: Int? = null,
)

/**
 * Decodes both object pages (`{"Items":[...],"TotalRecordCount":...}`) and bare top-level JSON
 * arrays (`[...]`, as returned by Emby/OSM `/Items/Latest`), matching `osm-ios`'s `OSMItemsPage`.
 */
class ItemsPageSerializer<T>(
    private val itemSerializer: KSerializer<T>,
) : KSerializer<ItemsPage<T>> {
    private val listSerializer = ListSerializer(itemSerializer)

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ItemsPage") {
        element("Items", listSerializer.descriptor, isOptional = true)
        element<Int>("TotalRecordCount", isOptional = true)
        element<Int>("StartIndex", isOptional = true)
        element<Int?>("NextStartIndex", isOptional = true)
    }

    override fun deserialize(decoder: Decoder): ItemsPage<T> {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("ItemsPageSerializer requires JSON decoding")
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonArray -> {
                val decoded = jsonDecoder.json.decodeFromJsonElement(listSerializer, element)
                ItemsPage(
                    items = decoded,
                    totalRecordCount = decoded.size,
                    startIndex = 0,
                    nextStartIndex = null,
                )
            }
            is JsonObject -> {
                val itemsEl = element["Items"] ?: element["items"]
                val decoded = if (itemsEl is JsonArray) {
                    jsonDecoder.json.decodeFromJsonElement(listSerializer, itemsEl)
                } else {
                    emptyList()
                }
                val total = (element["TotalRecordCount"] ?: element["totalRecordCount"])
                    ?.let { (it as? JsonPrimitive)?.intOrNull }
                    ?: decoded.size
                val start = (element["StartIndex"] ?: element["startIndex"])
                    ?.let { (it as? JsonPrimitive)?.intOrNull }
                    ?: 0
                val nextStart = (element["NextStartIndex"] ?: element["nextStartIndex"])
                    ?.let { (it as? JsonPrimitive)?.intOrNull }
                ItemsPage(
                    items = decoded,
                    totalRecordCount = total,
                    startIndex = start,
                    nextStartIndex = nextStart,
                )
            }
            else -> throw SerializationException("Expected JSON array or object for ItemsPage")
        }
    }

    override fun serialize(encoder: Encoder, value: ItemsPage<T>) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("ItemsPageSerializer requires JSON encoding")
        val obj = buildJsonObject {
            put("Items", jsonEncoder.json.encodeToJsonElement(listSerializer, value.items))
            put("TotalRecordCount", JsonPrimitive(value.totalRecordCount))
            put("StartIndex", JsonPrimitive(value.startIndex))
            value.nextStartIndex?.let { put("NextStartIndex", JsonPrimitive(it)) }
        }
        jsonEncoder.encodeJsonElement(obj)
    }
}

@Serializable
data class UserData(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0L,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
    @SerialName("UnplayedItemCount") val unplayedItemCount: Int? = null,
)

@Serializable
data class NamedRef(
    @SerialName("Name") val name: String = "",
    @SerialName("Id") val id: String? = null,
)

@Serializable
data class PersonCredit(
    @SerialName("Id") val rawId: String? = null,
    @SerialName("Name") val name: String = "",
    @SerialName("Role") val role: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
) {
    val id: String get() = rawId?.takeIf { it.isNotBlank() } ?: "$name|${role.orEmpty()}|${type.orEmpty()}"
}

@Serializable
data class ChapterMarker(
    @SerialName("Name") val name: String? = null,
    @SerialName("MarkerType") val markerType: String? = null,
    @SerialName("ChapterIndex") val chapterIndex: Int? = null,
    @SerialName("StartPositionTicks") val startPositionTicks: Long = 0L,
    @SerialName("EndPositionTicks") val endPositionTicks: Long? = null,
    @SerialName("ImageTag") val imageTag: String? = null,
    @SerialName("ImagePath") val imagePath: String? = null,
) {
    val startSeconds: Double get() = startPositionTicks / 10_000_000.0
    val endSeconds: Double? get() = endPositionTicks?.let { it / 10_000_000.0 }
}

@Serializable
data class LiveChapters(
    @SerialName("Revision") val revision: Long = 0L,
    @SerialName("Changed") val isChanged: Boolean = false,
    @SerialName("Chapters") val chapters: List<ChapterMarker> = emptyList(),
)

@Serializable
data class SubtitleTranslationPlan(
    @SerialName("Key") val key: String = "",
    @SerialName("SourceIndex") val sourceIndex: Int? = null,
    @SerialName("SourceOrdinal") val sourceOrdinal: Int? = null,
    @SerialName("Mode") val mode: String? = null,
    @SerialName("Target") val target: String? = null,
    @SerialName("IsBitmap") val isBitmap: Boolean = false,
    @SerialName("Label") val label: String? = null,
    @SerialName("SubtitleOffsetKey") val subtitleOffsetKey: String? = null,
    @SerialName("SubtitleOffsetMs") val subtitleOffsetMs: Int? = null,
) {
    val isConvertMode: Boolean get() = mode == "convert"

    val displayLabel: String
        get() {
            val explicit = label?.trim()
            if (!explicit.isNullOrEmpty()) return explicit
            val modeText = if (isConvertMode) "繁简转换" else "实时翻译"
            val targetText = if (target == "cht") "繁中" else "简中"
            return "$modeText（$targetText）"
        }
}

@Serializable
data class MediaStream(
    @SerialName("Index") val index: Int = 0,
    @SerialName("Type") val type: String? = null,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Profile") val profile: String? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("BitDepth") val bitDepth: Int? = null,
    @SerialName("BitRate") val bitRate: Long? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("SampleRate") val sampleRate: Int? = null,
    @SerialName("VideoRange") val videoRange: String? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
    @SerialName("GeneratedSubtitleId") val generatedSubtitleId: String? = null,
    @SerialName("SubtitleOffsetKey") val subtitleOffsetKey: String? = null,
    @SerialName("SubtitleOffsetMs") val subtitleOffsetMs: Int? = null,
) {
    val isVideo: Boolean get() = type.equals("Video", ignoreCase = true)
    val isAudio: Boolean get() = type.equals("Audio", ignoreCase = true)
    val isSubtitle: Boolean get() = type.equals("Subtitle", ignoreCase = true)

    val isBitmapSubtitle: Boolean
        get() {
            val lower = (codec ?: "").lowercase(Locale.ROOT)
            return lower.contains("pgs") || lower.contains("dvdsub") || lower.contains("dvbsub") ||
                lower.contains("dvd_subtitle") || lower.contains("dvb_subtitle")
        }

    val isAssSubtitle: Boolean
        get() {
            val lower = (codec ?: "").lowercase(Locale.ROOT)
            return lower == "ass" || lower == "ssa"
        }

    val formattedLabel: String
        get() {
            val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            val cleanDisplay = displayTitle?.trim()?.takeIf { it.isNotEmpty() }
            // Aligned with osm-ios (3324d2c): subtitles prefer server embedded title; audio prefers DisplayTitle.
            if (isSubtitle && cleanTitle != null) return cleanTitle
            if (cleanDisplay != null) return cleanDisplay
            val parts = buildList {
                if (cleanTitle != null) add(cleanTitle)
                language?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it.uppercase(Locale.ROOT)) }
                codec?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it.uppercase(Locale.ROOT)) }
                if ((channels ?: 0) > 0) add("${channels}ch")
            }
            return if (parts.isEmpty()) "轨道 #$index" else parts.joinToString(" · ")
        }
}

@Serializable
data class MediaSource(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("DirectStreamUrl") val directStreamUrl: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("BlurayPlaylist") val blurayPlaylist: Int? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean = true,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean = true,
    @SerialName("MediaStreams") val mediaStreams: List<MediaStream> = emptyList(),
    @SerialName("DefaultAudioStreamIndex") val defaultAudioStreamIndex: Int? = null,
    @SerialName("DefaultSubtitleStreamIndex") val defaultSubtitleStreamIndex: Int? = null,
    @SerialName("Chapters") val chapters: List<ChapterMarker>? = null,
    @SerialName("SubtitleTranslation") val subtitleTranslation: SubtitleTranslationPlan? = null,
) {
    val videoStream: MediaStream? get() = mediaStreams.firstOrNull { it.isVideo }
    val audioStreams: List<MediaStream> get() = mediaStreams.filter { it.isAudio }
    val subtitleStreams: List<MediaStream> get() = mediaStreams.filter { it.isSubtitle }
    val isBlurayIso: Boolean
        get() = (blurayPlaylist != null && blurayPlaylist >= 0) ||
            container.equals("iso", ignoreCase = true) ||
            hasIsoExtension(path) ||
            hasIsoExtension(directStreamUrl)

    companion object {
        fun hasIsoExtension(raw: String?): Boolean {
            val cleaned = raw?.trim()?.substringBefore('#')?.substringBefore('?') ?: return false
            return cleaned.endsWith(".iso", ignoreCase = true)
        }
    }
}

enum class RatingSource(val label: String) {
    Douban("豆瓣"),
    Imdb("IMDb"),
    Tmdb("TMDb"),
    FreshTomato("烂番茄"),
    RottenTomato("烂番茄"),
}

data class MediaRating(
    val source: RatingSource,
    val text: String,
)

@Serializable
data class MediaItem(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("OriginalTitle") val originalTitle: String? = null,
    @SerialName("Type") val type: String = "",
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("SourceType") val sourceType: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Taglines") val taglines: List<String>? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("DoubanRating") val doubanRating: Double? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @JsonNames("IMDbRating", "ImdbRating")
    @SerialName("IMDbRating") val imdbRating: Double? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @JsonNames("TMDbRating", "TmdbRating")
    @SerialName("TMDbRating") val tmdbRating: Double? = null,
    @SerialName("CriticRating") val criticRating: Int? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CustomRating") val customRating: String? = null,
    @SerialName("Genres") val genres: List<String>? = null,
    @SerialName("Tags") val tags: List<String>? = null,
    @SerialName("Studios") val studios: List<NamedRef>? = null,
    @SerialName("Networks") val networks: List<String>? = null,
    @SerialName("Companies") val companies: List<String>? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("ParentId") val parentId: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RecursiveItemCount") val recursiveItemCount: Int? = null,
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("IsMissing") val isMissing: Boolean = false,
    @SerialName("IsVirtualItem") val isVirtualItem: Boolean = false,
    @SerialName("IsUnaired") val isUnaired: Boolean = false,
    @SerialName("LocationType") val locationType: String? = null,
    @SerialName("PrimaryImageAspectRatio") val primaryImageAspectRatio: Double? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("BackdropImageTags") val backdropImageTags: List<String>? = null,
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropImageTags: List<String>? = null,
    @SerialName("ParentLogoItemId") val parentLogoItemId: String? = null,
    @SerialName("ParentLogoImageTag") val parentLogoImageTag: String? = null,
    @SerialName("UseLogoAsTitle") val useLogoAsTitle: Boolean? = null,
    @SerialName("People") val people: List<PersonCredit>? = null,
    @SerialName("Chapters") val chapters: List<ChapterMarker>? = null,
    @SerialName("MediaSources") val mediaSources: List<MediaSource>? = null,
    @SerialName("UserData") val userData: UserData? = null,
    @SerialName("Artists") val artists: List<String>? = null,
    @SerialName("Album") val album: String? = null,
    @SerialName("AlbumArtist") val albumArtist: String? = null,
    @SerialName("ArtworkHash") val artworkHash: String? = null,
    @SerialName("MusicVideo") val musicVideo: Boolean? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String>? = null,
) {
    val isLibraryGroup: Boolean
        get() = id.startsWith("library-group-") || sourceType.equals("group", ignoreCase = true)

    val isPlayable: Boolean
        get() {
            val nonPlayable = setOf("Series", "Season", "Person", "BoxSet", "CollectionFolder", "Folder")
            return !isFolder && type !in nonPlayable && !isMissing && !isVirtualItem && !isUnaired &&
                locationType != "Virtual"
        }

    val resumePositionSeconds: Double
        get() = maxOf(0.0, (userData?.playbackPositionTicks ?: 0L) / 10_000_000.0)

    val durationSeconds: Double
        get() = maxOf(0.0, (runTimeTicks ?: mediaSources?.firstOrNull()?.runTimeTicks ?: 0L) / 10_000_000.0)

    val playbackProgressFraction: Float
        get() {
            val pct = userData?.playedPercentage
            if (pct != null && pct.isFinite()) return (pct / 100.0).toFloat().coerceIn(0f, 1f)
            val dur = durationSeconds
            if (dur <= 0.0) return 0f
            return (resumePositionSeconds / dur).toFloat().coerceIn(0f, 1f)
        }

    val episodeCodeLabel: String?
        get() {
            if (!type.equals("Episode", ignoreCase = true)) return null
            val ep = indexNumber ?: return null
            val season = parentIndexNumber
            return if (season != null) {
                String.format(Locale.ROOT, "S%02dE%02d", season, ep)
            } else {
                "第 $ep 集"
            }
        }

    val resolvedPrimaryImageTag: String?
        get() = primaryImageTag ?: imageTags?.get("Primary")

    val ratings: List<MediaRating>
        get() = buildList {
            if ((doubanRating ?: 0.0) > 0.0) {
                add(MediaRating(RatingSource.Douban, String.format(Locale.ROOT, "%.1f", doubanRating)))
            }
            if ((imdbRating ?: 0.0) > 0.0) {
                add(MediaRating(RatingSource.Imdb, String.format(Locale.ROOT, "%.1f", imdbRating)))
            }
            val effectiveTmdb = tmdbRating?.takeIf { it > 0.0 } ?: communityRating?.takeIf { it > 0.0 }
            if (effectiveTmdb != null) {
                add(MediaRating(RatingSource.Tmdb, String.format(Locale.ROOT, "%.1f", effectiveTmdb)))
            }
            val critic = criticRating
            if (critic != null && critic in 0..100) {
                add(
                    MediaRating(
                        if (critic < 60) RatingSource.RottenTomato else RatingSource.FreshTomato,
                        "$critic%",
                    ),
                )
            }
        }
}

@Serializable
data class PreviewThumbnails(
    @SerialName("IntervalSeconds") val intervalSeconds: Double = 10.0,
    @SerialName("Frames") val frames: List<Frame> = emptyList(),
) {
    @Serializable
    data class Frame(
        @SerialName("Index") val index: Int = 0,
        @SerialName("TimeSeconds") val timeSeconds: Double = 0.0,
        @SerialName("ImageTag") val imageTag: String = "",
    )
}

@Serializable
data class LibraryFacets(
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("Tags") val tags: List<String> = emptyList(),
    @SerialName("Years") val years: List<String> = emptyList(),
    @SerialName("Networks") val networks: List<String> = emptyList(),
    @SerialName("Companies") val companies: List<String> = emptyList(),
    @SerialName("Studios") val studios: List<String> = emptyList(),
    @SerialName("OfficialRatings") val officialRatings: List<String> = emptyList(),
) {
    /** Unified company / network studio facets matching Go `/Items/Filters` (`Studios`) + optional split lists. */
    val resolvedStudios: List<String>
        get() = (studios + networks + companies).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

data class LibraryFilter(
    val status: String = "",
    val genres: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val years: Set<String> = emptySet(),
    val studios: Set<String> = emptySet(),
    val networks: Set<String> = emptySet(),
    val companies: Set<String> = emptySet(),
) {
    val isActive: Boolean
        get() = status.isNotEmpty() || genres.isNotEmpty() || tags.isNotEmpty() ||
            years.isNotEmpty() || studios.isNotEmpty() || networks.isNotEmpty() || companies.isNotEmpty()
}

enum class MetadataRefreshAction(val rawValue: String, val label: String) {
    Missing("missing_metadata", "补全缺失元数据"),
    ReplaceMetadata("replace_metadata", "重新刮削元数据"),
    ReplaceImages("replace_images", "重新拉取图片"),
    Everything("replace_metadata_images", "全部替换元数据与图片"),
}

@Serializable
data class RefreshRequestResult(
    @SerialName("RefreshRunId") val runId: Int = 0,
    @SerialName("Status") val status: String? = null,
)

@Serializable
data class RefreshStatus(
    @SerialName("Status") val status: String = "",
    @SerialName("Message") val message: String? = null,
    @SerialName("Finished") val finished: Boolean = false,
    @SerialName("Failed") val failed: Boolean = false,
)

data class UserDataChange(
    val itemId: String,
    val isFavorite: Boolean? = null,
    val played: Boolean? = null,
    val playbackPositionTicks: Long? = null,
    val hiddenFromResume: Boolean = false,
)
