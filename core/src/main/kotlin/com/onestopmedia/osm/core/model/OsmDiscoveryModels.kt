package com.onestopmedia.osm.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

// ==================== JSON Helpers (Shared by Discovery & Cloud Resources) ====================

internal fun JsonElement?.asText(): String = when (this) {
    null, is JsonNull -> ""
    is JsonPrimitive -> contentOrNull.orEmpty()
    else -> ""
}

internal fun JsonElement?.asIntOrNull(): Int? = when (this) {
    is JsonPrimitive -> intOrNull ?: contentOrNull?.trim()?.toIntOrNull()
    else -> null
}

internal fun JsonElement?.asLongOrNull(): Long? = when (this) {
    is JsonPrimitive -> longOrNull ?: contentOrNull?.trim()?.toLongOrNull()
    else -> null
}

internal fun JsonElement?.asDoubleOrNull(): Double? = when (this) {
    is JsonPrimitive -> doubleOrNull ?: contentOrNull?.trim()?.toDoubleOrNull()
    else -> null
}

internal fun JsonElement?.asBool(): Boolean = when (this) {
    is JsonPrimitive -> {
        booleanOrNull ?: when (contentOrNull?.trim()?.lowercase()) {
            "true", "1", "yes" -> true
            else -> false
        }
    }
    else -> false
}

internal fun JsonElement?.isExplicitFalse(): Boolean = when (this) {
    is JsonPrimitive -> !isString && booleanOrNull == false
    else -> false
}

internal fun JsonObject.firstNonEmpty(vararg keys: String): String? {
    for (key in keys) {
        val text = this[key].asText().trim()
        if (text.isNotEmpty()) return text
    }
    return null
}

internal fun JsonObject.arrayAt(key: String): List<JsonElement> =
    (this[key] as? JsonArray)?.toList().orEmpty()

internal fun JsonObject.objectAt(key: String): JsonObject? =
    this[key] as? JsonObject

// ==================== Discovery Core Models (1:1 with osm-ios OSMDiscoveryModels.swift) ====================

@Serializable
enum class SubscriptionStatus(val rawValue: String, val label: String?) {
    NONE("NONE", null),
    SUBSCRIBED("SUBSCRIBED", "已订阅"),
    WANTED("WANTED", "待订阅"),
    PAUSED("PAUSED", "已暂停"),
    REQUESTED("REQUESTED", "待审核"),
    PENDING_RELEASE("PENDING_RELEASE", "未发行"),
    IGNORED("IGNORED", "已忽略"),
    ;

    companion object {
        fun fromRaw(raw: String?): SubscriptionStatus {
            val cleaned = raw?.trim().orEmpty()
            return entries.firstOrNull { it.rawValue.equals(cleaned, ignoreCase = true) } ?: NONE
        }
    }
}

@Serializable
data class DiscoveryState(
    val isInLibrary: Boolean = false,
    val mediaItemId: String? = null,
    val status: SubscriptionStatus = SubscriptionStatus.NONE,
) {
    val label: String?
        get() = if (isInLibrary) "已入库" else status.label

    /** Whether "subscribe to everything missing" includes this title or season. */
    val isMissing: Boolean
        get() = !isInLibrary && status != SubscriptionStatus.SUBSCRIBED && status != SubscriptionStatus.WANTED

    companion object {
        fun fromJson(obj: JsonObject): DiscoveryState {
            val itemId = obj.firstNonEmpty("media_item_id", "local_item_id", "item_id")
            val parsedStatus = SubscriptionStatus.fromRaw(obj["subscription_status"].asText())
            val resolvedStatus = if (parsedStatus == SubscriptionStatus.NONE && obj["subscribed"].asBool()) {
                SubscriptionStatus.SUBSCRIBED
            } else {
                parsedStatus
            }
            return DiscoveryState(
                isInLibrary = obj["in_library"].asBool(),
                mediaItemId = itemId,
                status = resolvedStatus,
            )
        }
    }
}

@Serializable
enum class DiscoveryKind(
    val rawValue: String,
    val label: String,
    /** Resource search endpoints use TMDb's name (`tv`) for series. */
    val resourceName: String,
) {
    Movie("movie", "电影", "movie"),
    Series("series", "剧集", "tv"),
    ;

    companion object {
        fun fromRaw(raw: String?): DiscoveryKind =
            if (raw.equals("series", ignoreCase = true) || raw.equals("tv", ignoreCase = true)) Series else Movie
    }
}

@Serializable
data class DiscoveryItem(
    val tmdbId: String,
    val kind: DiscoveryKind,
    val title: String,
    val overview: String = "",
    val posterPath: String = "",
    /** Release of the movie or first episode, `yyyy-MM-dd`. */
    val date: String = "",
    val voteAverage: Double? = null,
    val state: DiscoveryState = DiscoveryState(),
) {
    val id: String get() = "${kind.rawValue}:$tmdbId"
    val year: String get() = date.take(4)

    /** Payload for `POST /api/tv/discover/subscribe` (movie or one season of a series). */
    fun subscriptionPayload(season: DiscoverySeason? = null): JsonObject = buildJsonObject {
        put("tmdb_id", tmdbId)
        put("entity_type", if (season == null) "movie" else "season")
        put("name", season?.let { "$title 第 ${it.number} 季" } ?: title)
        put("poster_path", season?.posterPath?.takeIf { it.isNotEmpty() } ?: posterPath)
        put("release_date", season?.airDate?.takeIf { it.isNotEmpty() } ?: date)
        put("first_air_date", if (kind == DiscoveryKind.Series) date else "")
        put("priority", 50)
        if (season != null) {
            put("season_number", season.number)
        }
    }

    companion object {
        fun fromJson(obj: JsonObject, kind: DiscoveryKind): DiscoveryItem? {
            val id = obj.firstNonEmpty("id", "tmdb_id") ?: return null
            val vote = obj["vote_average"].asDoubleOrNull()?.takeIf { it > 0.0 }
                ?: obj["rating"].asDoubleOrNull()?.takeIf { it > 0.0 }
            return DiscoveryItem(
                tmdbId = id,
                kind = kind,
                title = obj.firstNonEmpty("title", "name", "original_title", "original_name") ?: "未命名",
                overview = obj["overview"].asText(),
                posterPath = obj.firstNonEmpty("poster_path", "poster_url") ?: "",
                date = obj.firstNonEmpty("release_date", "first_air_date", "year") ?: "",
                voteAverage = vote,
                state = DiscoveryState.fromJson(obj),
            )
        }

        /** Creates a DiscoveryItem from a library Movie or Series item, or null without TMDb ID. */
        fun fromMediaItem(item: MediaItem): DiscoveryItem? {
            val kind = when {
                item.type.equals("Movie", ignoreCase = true) -> DiscoveryKind.Movie
                item.type.equals("Series", ignoreCase = true) -> DiscoveryKind.Series
                else -> return null
            }
            val tmdbId = item.providerIds
                ?.entries
                ?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            val inLibrary = !item.isMissing && !item.isVirtualItem
            return DiscoveryItem(
                tmdbId = tmdbId,
                kind = kind,
                title = item.name,
                overview = item.overview.orEmpty(),
                posterPath = "",
                date = item.premiereDate.orEmpty().take(10),
                voteAverage = item.tmdbRating?.takeIf { it > 0.0 },
                state = DiscoveryState(
                    isInLibrary = inLibrary,
                    mediaItemId = if (inLibrary) item.id else null,
                ),
            )
        }
    }
}

@Serializable
data class DiscoverySeason(
    val number: Int,
    val name: String,
    val episodeCount: Int? = null,
    val airDate: String = "",
    val posterPath: String = "",
    val state: DiscoveryState = DiscoveryState(),
) {
    val id: Int get() = number

    companion object {
        fun fromJson(obj: JsonObject): DiscoverySeason? {
            // Specials (season_number <= 0) are not subscribed to.
            val number = obj["season_number"].asIntOrNull() ?: return null
            if (number <= 0) return null
            val rawName = obj["name"].asText().trim()
            return DiscoverySeason(
                number = number,
                name = rawName.ifEmpty { "第 $number 季" },
                episodeCount = obj["episode_count"].asIntOrNull(),
                airDate = obj["air_date"].asText(),
                posterPath = obj.firstNonEmpty("poster_path", "poster_url") ?: "",
                state = DiscoveryState.fromJson(obj),
            )
        }
    }
}

@Serializable
data class DiscoverySeries(
    val overview: String = "",
    val posterPath: String = "",
    val seasons: List<DiscoverySeason> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JsonObject): DiscoverySeries {
            val seasons = obj.arrayAt("seasons")
                .mapNotNull { (it as? JsonObject)?.let(DiscoverySeason::fromJson) }
                .sortedBy { it.number }
            return DiscoverySeries(
                overview = obj["overview"].asText(),
                posterPath = obj.firstNonEmpty("poster_path", "poster_url") ?: "",
                seasons = seasons,
            )
        }
    }
}

@Serializable
data class DiscoveryPerson(
    val id: String,
    val name: String,
    val character: String = "",
    val profilePath: String = "",
) {
    companion object {
        fun fromJson(obj: JsonObject): DiscoveryPerson? {
            val id = obj["id"].asText().trim()
            val name = obj["name"].asText().trim()
            if (id.isEmpty() || name.isEmpty()) return null
            return DiscoveryPerson(
                id = id,
                name = name,
                character = obj.firstNonEmpty("character", "role") ?: "",
                profilePath = obj.firstNonEmpty("profile_path", "profile_url") ?: "",
            )
        }
    }
}

@Serializable
data class DiscoveryCredits(
    val cast: List<DiscoveryPerson> = emptyList(),
    val backdropPath: String = "",
    val overview: String = "",
) {
    companion object {
        fun fromJson(obj: JsonObject): DiscoveryCredits {
            val known = HashSet<String>()
            val cast = obj.arrayAt("cast")
                .mapNotNull { (it as? JsonObject)?.let(DiscoveryPerson::fromJson) }
                .filter { known.add(it.id) }
            return DiscoveryCredits(
                cast = cast,
                backdropPath = obj.firstNonEmpty("backdrop_path", "backdrop_url") ?: "",
                overview = obj["overview"].asText(),
            )
        }
    }
}

@Serializable
data class DiscoveryPersonWorks(
    val biography: String = "",
    val profilePath: String = "",
    val works: List<DiscoveryItem> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JsonObject): DiscoveryPersonWorks {
            val personObj = obj.objectAt("person")
            val works = obj.arrayAt("works").mapNotNull { elem ->
                val workObj = elem as? JsonObject ?: return@mapNotNull null
                val kind = if (workObj["media_type"].asText().equals("movie", ignoreCase = true)) {
                    DiscoveryKind.Movie
                } else {
                    DiscoveryKind.Series
                }
                DiscoveryItem.fromJson(workObj, kind)
            }
            return DiscoveryPersonWorks(
                biography = personObj?.get("biography").asText(),
                profilePath = personObj?.firstNonEmpty("profile_path", "profile_url") ?: "",
                works = works,
            )
        }
    }
}

data class DiscoveryPage(
    val items: List<DiscoveryItem> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
) {
    val hasMore: Boolean get() = page < totalPages

    companion object {
        /** The server accepts no page beyond 500. */
        const val LAST_PAGE = 500

        fun fromJson(obj: JsonObject, kind: DiscoveryKind): DiscoveryPage {
            val items = obj.arrayAt("results").mapNotNull { elem ->
                (elem as? JsonObject)?.let { DiscoveryItem.fromJson(it, kind) }
            }
            val page = obj["page"].asIntOrNull() ?: 1
            val totalPages = minOf(obj["total_pages"].asIntOrNull() ?: 1, LAST_PAGE)
            return DiscoveryPage(items = items, page = page, totalPages = totalPages)
        }
    }
}

/**
 * Dual-stream discovery search across both movies and series.
 * Each kind tracks its own pagination and error independently; new results are interleaved round-robin.
 */
data class DiscoverySearch(
    val items: List<DiscoveryItem> = emptyList(),
    private val pages: Map<DiscoveryKind, DiscoveryPage> = emptyMap(),
    private val errors: Map<DiscoveryKind, String> = emptyMap(),
) {
    /** Next page to request for [kind], or 0 when exhausted. */
    fun nextPage(kind: DiscoveryKind): Int {
        val p = pages[kind] ?: return 1
        return if (p.hasMore) p.page + 1 else 0
    }

    val hasMore: Boolean
        get() = DiscoveryKind.entries.any { nextPage(it) > 0 }

    val error: String?
        get() = if (errors.isEmpty()) {
            null
        } else {
            DiscoveryKind.entries.mapNotNull { errors[it] }.joinToString("；")
        }

    fun accepting(root: JsonObject): DiscoverySearch {
        val sources = root.objectAt("sources") ?: return this
        val nextPages = pages.toMutableMap()
        val nextErrors = errors.toMutableMap()
        val batches = mutableListOf<List<DiscoveryItem>>()

        for (kind in DiscoveryKind.entries) {
            val source = sources.objectAt(kind.rawValue) ?: continue
            nextErrors.remove(kind)
            val errEl = source["error"]
            if (errEl != null && errEl !is JsonNull) {
                nextErrors[kind] = errEl.asText()
                continue
            }
            val page = DiscoveryPage.fromJson(source, kind)
            nextPages[kind] = page
            batches.add(page.items)
        }

        val known = items.mapTo(HashSet()) { it.id }
        val merged = items.toMutableList()
        val maxLen = batches.maxOfOrNull { it.size } ?: 0
        for (idx in 0 until maxLen) {
            for (batch in batches) {
                if (idx < batch.size) {
                    val candidate = batch[idx]
                    if (known.add(candidate.id)) {
                        merged.add(candidate)
                    }
                }
            }
        }
        return DiscoverySearch(items = merged, pages = nextPages, errors = nextErrors)
    }
}

@Serializable
data class DiscoveryOption(
    val label: String,
    val value: String,
) {
    val id: String get() = value
}

data class DiscoveryOptions(
    val genres: List<DiscoveryOption> = emptyList(),
    val countries: List<DiscoveryOption> = emptyList(),
    val languages: List<DiscoveryOption> = emptyList(),
    /** Movie studios or TV networks/platforms. */
    val studios: List<DiscoveryOption> = emptyList(),
    /** Age ratings (`ratings` field from server). */
    val certifications: List<DiscoveryOption> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JsonObject): DiscoveryOptions {
            fun parseList(key: String): List<DiscoveryOption> =
                obj.arrayAt(key).mapNotNull { elem ->
                    val item = elem as? JsonObject ?: return@mapNotNull null
                    val value = item["value"].asText().trim()
                    if (value.isEmpty()) null else DiscoveryOption(label = item["label"].asText(), value = value)
                }
            return DiscoveryOptions(
                genres = parseList("genres"),
                countries = parseList("countries"),
                languages = parseList("languages"),
                studios = parseList("studios"),
                certifications = parseList("ratings"),
            )
        }
    }
}

/** Years of release, either a single year or a decade (or pre-1960). */
data class DiscoveryPeriod(
    val label: String,
    val from: Int?,
    val to: Int,
) {
    val id: String get() = label

    companion object {
        fun choices(currentYear: Int): List<DiscoveryPeriod> {
            val years = (0 until 5).map { offset ->
                val y = currentYear - offset
                DiscoveryPeriod(label = "$y 年", from = y, to = y)
            }
            val decades = mutableListOf<DiscoveryPeriod>()
            var decade = (currentYear / 10) * 10
            while (decade >= 1960) {
                decades.add(DiscoveryPeriod(label = "$decade 年代", from = decade, to = decade + 9))
                decade -= 10
            }
            return years + decades + DiscoveryPeriod(label = "1960 年以前", from = null, to = 1959)
        }
    }
}

enum class DiscoverySort(val rawValue: String, val label: String) {
    Popularity("popularity", "热度"),
    Date("date", "上映日期"),
    Rating("rating", "评分"),
}

data class DiscoveryFilter(
    val kind: DiscoveryKind = DiscoveryKind.Movie,
    val sort: DiscoverySort = DiscoverySort.Popularity,
    val genre: DiscoveryOption? = null,
    val country: DiscoveryOption? = null,
    val language: DiscoveryOption? = null,
    val period: DiscoveryPeriod? = null,
    val minimumRating: Int? = null,
    val certification: DiscoveryOption? = null,
    val studio: DiscoveryOption? = null,
    val hidesLibraryItems: Boolean = false,
) {
    val conditionCount: Int
        get() = listOfNotNull(genre, country, language, certification, studio).size +
            (if (period != null) 1 else 0) +
            (if (minimumRating != null) 1 else 0)

    /** Switching kind resets genre and studio (different IDs / networks vs studios) while keeping other filters. */
    fun switchingKind(to: DiscoveryKind): DiscoveryFilter {
        if (to == kind) return this
        return copy(kind = to, genre = null, studio = null)
    }

    /** Clears only the filter-sheet conditions; kind, sort, and hidesLibraryItems stay. */
    fun clearingConditions(): DiscoveryFilter =
        DiscoveryFilter(kind = kind, sort = sort, hidesLibraryItems = hidesLibraryItems)

    fun payload(page: Int): JsonObject {
        val sortKey = when (sort) {
            DiscoverySort.Popularity -> "popularity.desc"
            DiscoverySort.Date -> if (kind == DiscoveryKind.Movie) "primary_release_date.desc" else "first_air_date.desc"
            DiscoverySort.Rating -> "vote_average.desc"
        }
        return buildJsonObject {
            put("page", page)
            put("sort_by", sortKey)
            put("hide_in_library", hidesLibraryItems)
            genre?.let { put("with_genres", it.value) }
            country?.let { put("with_origin_country", it.value) }
            language?.let { put("with_original_language", it.value) }
            period?.let { p ->
                p.from?.let { put("release_date_gte", "$it-01-01") }
                put("release_date_lte", "${p.to}-12-31")
            }
            minimumRating?.let { put("vote_average_gte", it) }
            certification?.let { put("rating", it.value) }
            studio?.let { put("studios", JsonArray(listOf(JsonPrimitive(it.value)))) }
        }
    }
}

// ==================== Ingest & Acquire Run Models (1:1 with OSMIngestUpdates.swift) ====================

@Serializable
data class IngestUpdate(
    @SerialName("EventId") val eventId: String = "",
    @SerialName("Id") val itemId: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("SeriesName") val seriesName: String = "",
    @SerialName("Outcome") val outcome: String = "",
)

@Serializable
data class IngestUpdates(
    @SerialName("Items") val items: List<IngestUpdate> = emptyList(),
    @SerialName("Cursor") val cursor: String = "",
    @SerialName("HasMore") val hasMore: Boolean = false,
)

@Serializable
data class AcquisitionResponse(
    @SerialName("workflow_run_id") val runId: Int? = null,
    val downloader: String? = null,
    val message: String? = null,
)

@Serializable
data class AcquireStatus(
    @SerialName("finished") val isFinished: Boolean = false,
    @SerialName("failed") val isFailed: Boolean = false,
    val error: String = "",
    @SerialName("ingest_items") val ingested: List<IngestUpdate> = emptyList(),
)

@Serializable
data class AcquireRun(
    val id: Int,
    val title: String,
    /** `DiscoveryItem.id` (`movie:123` / `series:456`). */
    val itemId: String,
    val startedEpochMs: Long = System.currentTimeMillis(),
) {
    fun isExpired(nowEpochMs: Long = System.currentTimeMillis()): Boolean =
        nowEpochMs - startedEpochMs > LIFETIME_MS

    companion object {
        private const val LIFETIME_MS = 7L * 24L * 3600L * 1000L

        fun forItem(id: Int, item: DiscoveryItem, startedEpochMs: Long = System.currentTimeMillis()): AcquireRun =
            AcquireRun(id = id, title = item.title, itemId = item.id, startedEpochMs = startedEpochMs)
    }
}

@Serializable
data class IngestState(
    val isEnabled: Boolean = false,
    val cursor: String? = null,
    val runs: List<AcquireRun> = emptyList(),
    val seenEvents: List<String> = emptyList(),
) {
    /** Returns unseen updates and the updated state keeping the latest 1000 event IDs. */
    fun unseen(updates: List<IngestUpdate>): Pair<List<IngestUpdate>, IngestState> {
        val seen = seenEvents.toMutableSet()
        val fresh = mutableListOf<IngestUpdate>()
        for (u in updates) {
            if (u.eventId.isEmpty() || seen.add(u.eventId)) {
                fresh.add(u)
            }
        }
        val nextSeen = (seenEvents + fresh.mapNotNull { it.eventId.takeIf(String::isNotEmpty) }).takeLast(1000)
        return fresh to copy(seenEvents = nextSeen)
    }
}

data class IngestNotice(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val message: String,
    val itemId: String? = null,
    val isFailure: Boolean = false,
) {
    companion object {
        fun notices(updates: List<IngestUpdate>, limit: Int = 3): List<IngestNotice> {
            val keys = mutableListOf<String>()
            val groups = LinkedHashMap<String, MutableList<IngestUpdate>>()
            for (update in updates) {
                val key = if (update.seriesName.isEmpty()) {
                    update.itemId
                } else {
                    "${update.seriesName}|${update.outcome == "replaced"}"
                }
                if (key !in groups) {
                    keys.add(key)
                    groups[key] = mutableListOf()
                }
                groups.getValue(key).add(update)
            }
            val shown = if (keys.size > limit + 1) limit else keys.size
            val result = mutableListOf<IngestNotice>()
            for (key in keys.take(shown)) {
                notice(groups.getValue(key))?.let(result::add)
            }
            if (shown < keys.size) {
                result.add(
                    IngestNotice(
                        title = "还有 ${keys.size - shown} 部影视有更新",
                        message = "可在首页的最新入库中查看",
                    ),
                )
            }
            return result
        }

        private fun notice(updates: List<IngestUpdate>): IngestNotice? {
            val first = updates.firstOrNull() ?: return null
            val count = updates.mapTo(HashSet()) { it.itemId }.size
            val isReplaced = first.outcome == "replaced"
            if (first.seriesName.isEmpty()) {
                val title = when {
                    isReplaced -> "洗版成功"
                    first.outcome == "version_added" -> "新增版本"
                    else -> "已入库"
                }
                return IngestNotice(title = title, message = first.name, itemId = first.itemId)
            }
            return IngestNotice(
                title = if (isReplaced) "《${first.seriesName}》洗版成功" else "《${first.seriesName}》有更新",
                message = if (count > 1) "共 $count 集" else first.name,
                itemId = first.itemId,
            )
        }
    }
}
