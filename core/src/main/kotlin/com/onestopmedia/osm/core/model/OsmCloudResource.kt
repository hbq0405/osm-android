package com.onestopmedia.osm.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Where the server can get a title from — 1:1 port of `osm-ios`'s `OSMResourceSource`.
 */
enum class ResourceSource(val rawValue: String, val label: String) {
    SharedPool("shared", "共享池"),
    Re0("re0", "re0"),
    Channel("channel", "频道"),
    Pt("pt", "PT"),
    ;

    val id: String get() = rawValue
    val path: String get() = "/api/tv/discover/$rawValue-resources"

    /** Every source uses its own query parameter names on the OSM backend. */
    fun query(item: DiscoveryItem, season: Int?): List<Pair<String, String>> {
        val kind = item.kind.resourceName
        val query = mutableListOf("tmdb_id" to item.tmdbId)
        when (this) {
            SharedPool -> {
                query += "item_type" to (if (season == null) kind else "season")
                query += "q" to item.title
                query += "limit" to "100"
            }
            Re0 -> {
                query += "media_type" to kind
                query += "require_complete" to "false"
                if (season != null) query += "season" to season.toString()
            }
            Channel, Pt -> {
                query += "media_type" to kind
                query += "q" to item.title
                query += "year" to item.year
                if (season != null) {
                    query += (if (this == Pt) "season" else "season_number") to season.toString()
                }
            }
        }
        return query
    }
}

/**
 * One version of a title that the server can acquire — 1:1 port of `osm-ios`'s `OSMCloudResource`.
 */
data class CloudResource(
    val id: String,
    val source: ResourceSource,
    val title: String,
    /** A second title or a remark. */
    val detail: String,
    val tags: List<Tag>,
    /** Why the server's rules would not have picked this torrent. */
    val rejection: String?,
    /** Warnings shown before acquiring. */
    val warnings: List<String>,
    /** Preserved verbatim JSON object sent back on acquire. */
    val raw: JsonObject,
    /** Parsed season number (for PT / shared pool). */
    val season: Int?,
) {
    enum class Tone { Plain, Good, Info, Warning }

    data class Tag(val text: String, val tone: Tone) {
        val id: String get() = text
    }

    data class AcquisitionRequest(
        val path: String,
        val query: List<Pair<String, String>>,
        val body: JsonObject,
    )

    fun acquisition(item: DiscoveryItem, season: Int?): AcquisitionRequest {
        val watch = mutableListOf(
            "TmdbId" to item.tmdbId,
            "MediaType" to item.kind.rawValue,
        )
        if (season != null) {
            watch += "SeasonNumber" to season.toString()
        }
        val path = "${source.path}/acquire"
        return when (source) {
            ResourceSource.SharedPool -> AcquisitionRequest(
                path = path,
                query = watch,
                body = buildJsonObject { put("source", raw.sharedSource()) },
            )
            ResourceSource.Channel -> AcquisitionRequest(
                path = path,
                query = watch,
                body = buildJsonObject { put("resource", raw) },
            )
            ResourceSource.Re0 -> AcquisitionRequest(
                path = path,
                query = watch,
                body = buildJsonObject {
                    put("slug", raw.firstNonEmpty("slug", "id") ?: "")
                    put("title", item.title)
                    put("tmdb_id", item.tmdbId)
                    put("media_type", item.kind.resourceName)
                    if (season != null) put("season_number", season)
                },
            )
            ResourceSource.Pt -> {
                val body = buildJsonObject {
                    put("tmdb_id", item.tmdbId)
                    put("media_type", item.kind.resourceName)
                    put("media_title", item.title)
                    put("poster_path", item.posterPath)
                    put("release_date", item.date)
                    for (key in PT_FORWARD_KEYS) {
                        val value = raw[key]
                        if (value != null && value !is JsonNull) {
                            put(key, value)
                        }
                    }
                    val resolvedSeason = season ?: this@CloudResource.season
                    if (resolvedSeason != null && resolvedSeason >= 0) {
                        put("season", resolvedSeason)
                    }
                }
                AcquisitionRequest(path = path, query = emptyList(), body = body)
            }
        }
    }

    companion object {
        private val PT_FORWARD_KEYS = listOf(
            "site_key", "guid", "title", "subtitle", "labels", "download_url", "detail_url",
            "size_bytes", "seeders", "download_factor", "upload_factor", "published_at", "hit_and_run",
        )

        internal fun fromShared(raw: JsonObject, season: Int?, index: Int): CloudResource {
            val tags = TagList()
            if (season != null) tags.add(if (season == 0) "特别篇" else "第 $season 季", Tone.Info)
            tags.add(if (raw.isTransferable()) "可转存" else "可秒传", Tone.Good)
            tags.addMedia(raw)
            val count = raw["_shared_pool_source_count"].asIntOrNull()
            if (count != null && count > 1) tags.add("共享源 $count", Tone.Info)
            return CloudResource(
                id = "shared-$index",
                source = ResourceSource.SharedPool,
                title = raw.firstNonEmpty("title", "name") ?: "未命名资源",
                detail = "",
                tags = tags.items,
                rejection = null,
                warnings = emptyList(),
                raw = raw,
                season = season,
            )
        }

        internal fun fromRe0OrChannel(raw: JsonObject, source: ResourceSource, index: Int): CloudResource {
            val tags = TagList()
            val warnings = mutableListOf<String>()
            if (source == ResourceSource.Re0) {
                val points = raw["unlock_points"].asDoubleOrNull() ?: 0.0
                if (raw["already_owned"].asBool()) {
                    tags.add("已解锁", Tone.Good)
                } else if (points > 0.0) {
                    val text = "${ceil(points).toInt()} 积分"
                    tags.add(text, Tone.Warning)
                    warnings.add("将消耗服务器账号的 $text。")
                } else {
                    tags.add("免费", Tone.Good)
                }
                tags.add(raw["_season_match_label"].asText(), Tone.Info)
                tags.add(raw["_completion_label"].asText(), Tone.Info)
            }
            tags.add(raw.panTypeLabel(), Tone.Plain)
            tags.addMedia(raw)
            if (source == ResourceSource.Channel) {
                tags.add(raw["source_channel"].asText(), Tone.Info)
                tags.add(raw["message_date"].asText().take(10), Tone.Plain)
            }
            return CloudResource(
                id = "${source.rawValue}-$index",
                source = source,
                title = raw.firstNonEmpty("title", "name") ?: "未命名资源",
                detail = raw["remark"].asText(),
                tags = tags.items,
                rejection = null,
                warnings = warnings,
                raw = raw,
                season = null,
            )
        }

        internal fun fromPt(torrent: PtResource, index: Int): CloudResource {
            val raw = torrent.raw
            val meta = torrent.meta
            val title = raw["title"].asText()
            val subtitle = raw["subtitle"].asText()
            val tags = TagList()
            tags.add(raw.firstNonEmpty("site_name", "site_key") ?: "PT", Tone.Info)
            tags.add(torrent.episodeLabel, Tone.Info)
            torrent.washingLevel?.let { tags.add("洗版 P$it", Tone.Warning) }
            torrent.promotion?.let { tags.add(it, Tone.Good) }
            if (torrent.isHitAndRun) tags.add("H&R", Tone.Warning)
            tags.add("做种 ${torrent.seeders}", if (torrent.seeders >= 5) Tone.Good else Tone.Warning)
            tags.add(raw.sizeLabel(), Tone.Plain)
            for (key in listOf("resolution", "dynamic_range", "source", "video_codec", "audio_codec")) {
                tags.add(meta[key].asText(), Tone.Plain)
            }
            if (meta["has_chinese_audio"].asBool()) tags.add("国语", Tone.Good)
            if (meta["has_special_sub"].asBool()) {
                tags.add("特效字幕", Tone.Good)
            } else if (meta["has_chinese_sub"].asBool()) {
                tags.add("中字", Tone.Good)
            }
            tags.add(meta["release_group"].asText(), Tone.Plain)

            val leadsWithSubtitle = subtitle.length >= 4
            return CloudResource(
                id = "pt-$index",
                source = ResourceSource.Pt,
                title = when {
                    leadsWithSubtitle -> subtitle
                    title.isEmpty() -> "未命名种子"
                    else -> title
                },
                detail = if (leadsWithSubtitle && title != subtitle) title else "",
                tags = tags.items,
                rejection = if (torrent.isPassed) null else torrent.rejection,
                warnings = if (torrent.isHitAndRun) listOf("此种子有 H&R 考核，请先确认站点的保种要求。") else emptyList(),
                raw = raw,
                season = meta["season"].asIntOrNull(),
            )
        }
    }

    private class TagList {
        private val _items = mutableListOf<Tag>()
        val items: List<Tag> get() = _items

        fun add(text: String, tone: Tone) {
            val cleaned = text.trim()
            if (cleaned.isEmpty() || _items.size >= 12 || _items.any { it.text == cleaned }) return
            _items.add(Tag(cleaned, tone))
        }

        fun addMedia(raw: JsonObject) {
            add(raw.sizeLabel(), Tone.Plain)
            add(raw.summary("video_resolution", "resolution", "resolution_display"), Tone.Plain)
            val effect = raw.summary("effect", "effect_key", "effect_display", "hdr_type", "dynamic_range")
            if (!effect.equals("SDR", ignoreCase = true)) add(effect, Tone.Plain)
            add(raw.summary("video_codec", "codec"), Tone.Plain)
            add(raw.episodeProgress(), Tone.Info)
            val quality = raw["quality"].asText()
            if (quality != "[]") add(quality, Tone.Plain)
            for (label in raw.arrayAt("tag_labels")) {
                add(label.asText(), Tone.Plain)
            }
            if (raw["is_clean_version"].asBool()) add("纯净版", Tone.Warning)
        }
    }
}

data class ResourceResults(
    val resources: List<CloudResource> = emptyList(),
    /** Non-null when this source is disabled on the server. */
    val disabledReason: String? = null,
) {
    private data class SharedVersion(val raw: JsonObject, val season: Int?)

    companion object {
        private val SHARED_HEADING_KEYS = listOf(
            "title", "name", "tmdb_id", "season_number", "pan_type", "release_year", "year", "poster_path",
        )

        fun fromJson(root: JsonObject, source: ResourceSource, season: Int?): ResourceResults {
            if (root["enabled"].isExplicitFalse()) {
                return ResourceResults(
                    resources = emptyList(),
                    disabledReason = root.firstNonEmpty("reason") ?: "服务器未启用此来源",
                )
            }
            val rows = root.extractRows()
            val list = when (source) {
                ResourceSource.SharedPool -> sharedVersions(rows)
                    .filter { season == null || it.season == season }
                    .mapIndexed { idx, v -> CloudResource.fromShared(v.raw, v.season, idx) }
                ResourceSource.Pt -> rows
                    .map { PtResource.fromJson(it) }
                    .sortedWith(PtResource.comparator)
                    .mapIndexed { idx, pt -> CloudResource.fromPt(pt, idx) }
                ResourceSource.Re0, ResourceSource.Channel -> rows
                    .mapIndexed { idx, row -> CloudResource.fromRe0OrChannel(row, source, idx) }
            }
            return ResourceResults(resources = list, disabledReason = null)
        }

        private fun sharedVersions(rows: List<JsonObject>): List<SharedVersion> =
            rows.flatMap { row ->
                val versions = row.arrayAt("versions").mapNotNull { it as? JsonObject }
                if (versions.isEmpty()) {
                    return@flatMap listOf(SharedVersion(raw = row, season = row.sharedSeason()))
                }
                val keys = mutableListOf<String>()
                val groups = LinkedHashMap<String, MutableList<JsonObject>>()
                versions.forEachIndexed { index, rawVersion ->
                    val merged = LinkedHashMap<String, JsonElement>(rawVersion)
                    // Copy heading fields only when missing on version; never overwrite file-identifying fields.
                    for (key in SHARED_HEADING_KEYS) {
                        val rowVal = row[key]
                        if (merged[key].asText().isEmpty() && rowVal != null && rowVal !is JsonNull) {
                            merged[key] = rowVal
                        }
                    }
                    val version = JsonObject(merged)
                    val key = version.sharedVersionKey() ?: "row:$index"
                    if (key !in groups) {
                        keys.add(key)
                        groups[key] = mutableListOf()
                    }
                    groups.getValue(key).add(version)
                }
                keys.map { key ->
                    val sources = groups.getValue(key)
                    val sorted = sources.filter { it.isTransferable() } + sources.filterNot { it.isTransferable() }
                    val bestMap = LinkedHashMap<String, JsonElement>(sorted.first())
                    val count = sorted.sumOf { src ->
                        maxOf(1, src["_shared_pool_source_count"].asIntOrNull() ?: src["source_count"].asIntOrNull() ?: 1)
                    }
                    bestMap["_shared_pool_source_count"] = JsonPrimitive(count)
                    bestMap["_shared_pool_alternative_sources"] = JsonArray(sorted.take(20))
                    val best = JsonObject(bestMap)
                    SharedVersion(raw = best, season = best.sharedSeason())
                }
            }
    }
}

internal data class PtResource(
    val raw: JsonObject,
    val meta: JsonObject,
    val isPassed: Boolean,
    val rejection: String,
    val score: Int,
    val washingLevel: Int?,
) {
    val seeders: Int get() = raw["seeders"].asIntOrNull() ?: 0
    val isHitAndRun: Boolean get() = raw["hit_and_run"].asBool()

    val promotion: String?
        get() {
            val factor = raw["download_factor"].asDoubleOrNull() ?: return null
            if (factor >= 1.0) return null
            if (factor > 0.0) return "下载 ${(factor * 100.0).roundToInt()}%"
            val uploadFactor = raw["upload_factor"].asDoubleOrNull() ?: 1.0
            return if (uploadFactor >= 2.0) "2X 免费" else "免费"
        }

    val episodeLabel: String
        get() {
            val sb = StringBuilder()
            val season = meta["season"].asIntOrNull()
            if (season != null) {
                sb.append(String.format(Locale.ROOT, "S%02d", season))
                val seasonEnd = meta["season_end"].asIntOrNull()
                if (seasonEnd != null && seasonEnd > season) {
                    sb.append(String.format(Locale.ROOT, "-S%02d", seasonEnd))
                }
            }
            val episode = meta["episode_start"].asIntOrNull()
            if (episode != null) {
                sb.append(String.format(Locale.ROOT, "E%02d", episode))
                val epEnd = meta["episode_end"].asIntOrNull()
                if (epEnd != null && epEnd > episode) {
                    sb.append(String.format(Locale.ROOT, "-E%02d", epEnd))
                }
            } else if (meta["is_complete_season"].asBool()) {
                sb.append(" 全季")
            } else if (meta["is_season_pack"].asBool()) {
                sb.append(" 季包")
            }
            return sb.toString().trim()
        }

    companion object {
        fun fromJson(obj: JsonObject): PtResource {
            val raw = obj.objectAt("item") ?: obj
            val meta = obj.objectAt("meta") ?: JsonObject(emptyMap())
            return PtResource(
                raw = raw,
                meta = meta,
                isPassed = !obj["passed"].isExplicitFalse(),
                rejection = obj.firstNonEmpty("reject_reason") ?: "不符合筛选规则",
                score = obj["score"].asIntOrNull() ?: 0,
                washingLevel = obj["washing_level"].asIntOrNull()?.takeIf { it > 0 },
            )
        }

        val comparator: Comparator<PtResource> = Comparator { a, b ->
            if (a.isPassed != b.isPassed) return@Comparator if (a.isPassed) -1 else 1
            val wa = a.washingLevel ?: Int.MAX_VALUE
            val wb = b.washingLevel ?: Int.MAX_VALUE
            if (wa != wb) return@Comparator wa.compareTo(wb)
            if (a.seeders != b.seeders) return@Comparator b.seeders.compareTo(a.seeders)
            b.score.compareTo(a.score)
        }
    }
}

// ==================== Cloud Resource JSON Parsing Extensions ====================

private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
private val progressRatioRegex = Regex("""^\d+/\d+$""")
private val sharedSeasonRegex = Regex("""(?i)(?:第\s*|\bS|Season\s*)(\d{1,3})(?:\s*季|\b)""")

private fun JsonObject.extractRows(): List<JsonObject> {
    for (key in listOf("items", "results", "resources", "data")) {
        val el = this[key] ?: continue
        if (el is JsonArray) return el.mapNotNull { it as? JsonObject }
        if (el is JsonObject) return el.extractRows()
    }
    return emptyList()
}

private fun JsonElement?.parseEmbeddedJsonObject(): JsonObject? = when (this) {
    is JsonObject -> this
    is JsonPrimitive -> if (isString) {
        runCatching { lenientJson.parseToJsonElement(content) as? JsonObject }.getOrNull()
    } else {
        null
    }
    else -> null
}

private fun JsonObject.summary(vararg keys: String): String {
    val containers = buildList {
        add(this@summary)
        for (nested in listOf("version_summary", "summary_json", "media_signature_json", "rapid_meta_json")) {
            this@summary[nested].parseEmbeddedJsonObject()?.let(::add)
        }
    }
    for (container in containers) {
        for (key in keys) {
            val text = container[key].asText().trim()
            if (text.isNotEmpty() &&
                !text.equals("unknown", ignoreCase = true) &&
                text != "未知" &&
                text != "[]"
            ) {
                return text
            }
        }
    }
    return ""
}

private fun JsonObject.sizeLabel(): String {
    firstNonEmpty("share_size", "size_text")?.let { return it }
    for (key in listOf("total_size", "size", "file_size", "size_bytes")) {
        val el = this[key] ?: continue
        val bytes = el.asDoubleOrNull()
        if (bytes == null) {
            val text = el.asText().trim()
            if (text.isNotEmpty()) return text
            continue
        }
        if (bytes > 0.0 && bytes < 1e18) {
            return formatBinaryByteCount(bytes.toLong())
        }
    }
    return ""
}

private fun formatBinaryByteCount(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unitIdx = -1
    while (value >= 1024.0 && unitIdx < units.lastIndex) {
        value /= 1024.0
        unitIdx++
    }
    return if (value >= 100.0) {
        String.format(Locale.ROOT, "%.0f %s", value, units[unitIdx])
    } else if (value >= 10.0) {
        String.format(Locale.ROOT, "%.1f %s", value, units[unitIdx])
    } else {
        String.format(Locale.ROOT, "%.2f %s", value, units[unitIdx])
    }
}

private fun JsonObject.episodeProgress(): String {
    val text = this["progress_text"].asText().replace(" ", "")
    if (progressRatioRegex.matches(text)) return "$text 集"
    val current = this["progress_current"].asIntOrNull() ?: this["episode_available"].asIntOrNull()
    val total = this["progress_total"].asIntOrNull() ?: this["episode_total"].asIntOrNull()
    if (current != null && total != null && total > 0) {
        return "$current/$total 集"
    }
    return ""
}

private fun JsonObject.panTypeLabel(): String = when (this["pan_type"].asText().trim().lowercase(Locale.ROOT)) {
    "", "115" -> "115 网盘"
    "magnet" -> "磁力"
    else -> this["pan_type"].asText().trim().uppercase(Locale.ROOT)
}

internal fun JsonObject.isTransferable(): Boolean {
    if (this["share_transfer_available"].asBool() || this["has_valid_share_channel"].asBool()) return true
    if (firstNonEmpty("preferred_transfer_mode", "transfer_mode").equals("share", ignoreCase = true)) return true
    val status = firstNonEmpty("share_channel_status")
        ?: objectAt("share_channel")?.firstNonEmpty("status")
        ?: objectAt("logical_season_share_channel")?.firstNonEmpty("status")
    return status.equals("valid", ignoreCase = true)
}

internal fun JsonObject.sharedSeason(): Int? {
    this["season_number"].asIntOrNull()?.let { return it }
    val title = firstNonEmpty("title", "name") ?: ""
    val match = sharedSeasonRegex.find(title) ?: return null
    return match.groupValues.getOrNull(1)?.toIntOrNull()
}

internal fun JsonObject.sharedSource(): JsonObject {
    val map = LinkedHashMap<String, JsonElement>(this)
    val logicalGroup = objectAt("logical_group")
    if (logicalGroup != null) {
        for (key in listOf("logical_group_id", "content_version_key", "best_asset_map")) {
            val cur = map[key]
            val lgVal = logicalGroup[key]
            if ((cur == null || cur is JsonNull) && lgVal != null && lgVal !is JsonNull) {
                map[key] = lgVal
            }
        }
    }
    val assetMap = map["best_asset_map"]
    if (assetMap is JsonPrimitive && assetMap.isString) {
        map["best_asset_map"] = assetMap.parseEmbeddedJsonObject() ?: JsonObject(emptyMap())
    }
    return JsonObject(map)
}

internal fun JsonObject.sharedVersionKey(): String? {
    val source = sharedSource()
    for (key in listOf("logical_group_id", "content_version_key")) {
        val v = source[key].asText().trim()
        if (v.isNotEmpty()) return "$key:${v.uppercase(Locale.ROOT)}"
    }
    source.firstNonEmpty("sha1", "file_sha1")?.let { return "sha1:${it.uppercase(Locale.ROOT)}" }
    val episodes = source.objectAt("best_asset_map")
        ?.entries
        ?.mapNotNull { (episode, elem) ->
            val asset = elem as? JsonObject ?: return@mapNotNull null
            asset.firstNonEmpty("sha1", "file_sha1")?.let { "$episode:${it.uppercase(Locale.ROOT)}" }
        }
        .orEmpty()
    if (episodes.isNotEmpty()) return "episodes:${episodes.sorted().joinToString("|")}"
    return source.firstNonEmpty("source_id", "source_ref_id", "id", "hub_id")
        ?.let { "source:${it.uppercase(Locale.ROOT)}" }
}
