package com.onestopmedia.osm.core.storage

import android.content.Context
import com.onestopmedia.osm.core.model.DanmakuSettings
import com.onestopmedia.osm.core.model.DanmakuSwitch
import com.onestopmedia.osm.core.model.IngestState
import com.onestopmedia.osm.core.model.OsmClientPreferences
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.model.SkipMode
import com.onestopmedia.osm.core.model.SubtitleChoice
import com.onestopmedia.osm.core.model.UnsentStop
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Account-scoped local preferences store partitioned strictly by `(serverEntry, userId)`.
 * Covers:
 * - Search history (max 20 entries per account)
 * - Per-season Nth audio track ordinal lock (`seasonId -> 0-based audio ordinal`)
 * - Library sort preferences per library
 * - Skip mode local fallback, Danmaku settings & switch, Subtitle size/ASS toggle, Auto-crop black bars
 * - OLED pure black mode & device-locked preferences snapshot
 * - Unsent playback stop reports queue
 */
class PlaybackPreferencesStore(
    private val storage: KeyValueStorage,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // ==================== Search History ====================

    fun searchHistory(scope: OsmPreferenceScope): List<String> {
        val raw = storage.getString(scopedKey(scope, "search_history")) ?: return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
    }

    fun recordSearch(scope: OsmPreferenceScope, query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return searchHistory(scope)
        val updated = (listOf(trimmed) + searchHistory(scope).filterNot { it.equals(trimmed, ignoreCase = true) })
            .take(MAX_SEARCH_HISTORY)
        storage.putString(scopedKey(scope, "search_history"), json.encodeToString(updated))
        return updated
    }

    fun clearSearchHistory(scope: OsmPreferenceScope) {
        storage.remove(scopedKey(scope, "search_history"))
    }

    // ==================== Per-Season Audio Track Ordinal Lock ====================

    fun seasonAudioLock(scope: OsmPreferenceScope, seasonKey: String): Int? {
        if (seasonKey.isBlank()) return null
        val map = loadSeasonAudioLocks(scope)
        return map[seasonKey]
    }

    fun setSeasonAudioLock(scope: OsmPreferenceScope, seasonKey: String, audioOrdinal: Int?) {
        if (seasonKey.isBlank()) return
        val map = loadSeasonAudioLocks(scope).toMutableMap()
        if (audioOrdinal == null || audioOrdinal < 0) {
            map.remove(seasonKey)
        } else {
            map[seasonKey] = audioOrdinal
        }
        storage.putString(scopedKey(scope, "season_audio_locks"), json.encodeToString(map))
    }

    private fun loadSeasonAudioLocks(scope: OsmPreferenceScope): Map<String, Int> {
        val raw = storage.getString(scopedKey(scope, "season_audio_locks")) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Int>>(raw) }.getOrDefault(emptyMap())
    }

    // ==================== Per-Title Subtitle Choice ====================

    fun subtitleChoice(scope: OsmPreferenceScope, titleId: String): SubtitleChoice? {
        if (titleId.isBlank()) return null
        return loadSubtitleChoices(scope)[titleId]
    }

    fun setSubtitleChoice(scope: OsmPreferenceScope, titleId: String, choice: SubtitleChoice?) {
        if (titleId.isBlank()) return
        val map = loadSubtitleChoices(scope).toMutableMap()
        if (choice == null) {
            map.remove(titleId)
        } else {
            map[titleId] = choice
        }
        storage.putString(scopedKey(scope, "subtitle_choices"), json.encodeToString(map))
    }

    private fun loadSubtitleChoices(scope: OsmPreferenceScope): Map<String, SubtitleChoice> {
        val raw = storage.getString(scopedKey(scope, "subtitle_choices")) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, SubtitleChoice>>(raw) }.getOrDefault(emptyMap())
    }

    // ==================== Library Sort ====================

    fun librarySort(scope: OsmPreferenceScope, libraryId: String): Pair<String, String> {
        val raw = storage.getString(scopedKey(scope, "lib_sort_$libraryId")) ?: return "DateCreated" to "Descending"
        val parts = raw.split("|")
        return if (parts.size == 2) parts[0] to parts[1] else "DateCreated" to "Descending"
    }

    fun setLibrarySort(scope: OsmPreferenceScope, libraryId: String, sortBy: String, sortOrder: String) {
        storage.putString(scopedKey(scope, "lib_sort_$libraryId"), "$sortBy|$sortOrder")
    }

    // ==================== Skip, Subtitle, Danmaku & Player Toggles ====================

    fun localSkipMode(scope: OsmPreferenceScope): SkipMode {
        val raw = storage.getString(scopedKey(scope, "skip_mode"))?.toIntOrNull()
        return SkipMode.fromRaw(raw)
    }

    fun setLocalSkipMode(scope: OsmPreferenceScope, mode: SkipMode) {
        storage.putString(scopedKey(scope, "skip_mode"), mode.rawValue.toString())
    }

    fun danmakuSettings(scope: OsmPreferenceScope): DanmakuSettings {
        val raw = storage.getString(scopedKey(scope, "danmaku_settings")) ?: return DanmakuSettings()
        return runCatching { json.decodeFromString<DanmakuSettings>(raw).clamped() }.getOrDefault(DanmakuSettings())
    }

    fun setDanmakuSettings(scope: OsmPreferenceScope, settings: DanmakuSettings) {
        storage.putString(scopedKey(scope, "danmaku_settings"), json.encodeToString(settings.clamped()))
    }

    fun danmakuSwitch(scope: OsmPreferenceScope): DanmakuSwitch {
        val raw = storage.getString(scopedKey(scope, "danmaku_switch")) ?: return DanmakuSwitch()
        return runCatching { json.decodeFromString<DanmakuSwitch>(raw) }.getOrDefault(DanmakuSwitch())
    }

    fun setDanmakuSwitch(scope: OsmPreferenceScope, value: DanmakuSwitch) {
        storage.putString(scopedKey(scope, "danmaku_switch"), json.encodeToString(value))
    }

    fun subtitleSizePercent(scope: OsmPreferenceScope): Int =
        (storage.getString(scopedKey(scope, "subtitle_size_pct"))?.toIntOrNull() ?: 100).coerceIn(50, 200)

    fun setSubtitleSizePercent(scope: OsmPreferenceScope, percent: Int) {
        storage.putString(scopedKey(scope, "subtitle_size_pct"), percent.coerceIn(50, 200).toString())
    }

    fun libassEnabled(scope: OsmPreferenceScope): Boolean =
        storage.getString(scopedKey(scope, "libass_enabled"))?.toBooleanStrictOrNull() ?: true

    fun setLibassEnabled(scope: OsmPreferenceScope, enabled: Boolean) {
        storage.putString(scopedKey(scope, "libass_enabled"), enabled.toString())
    }

    fun autoCropBlackBars(scope: OsmPreferenceScope): Boolean =
        storage.getString(scopedKey(scope, "auto_crop_black_bars"))?.toBooleanStrictOrNull() ?: true

    fun setAutoCropBlackBars(scope: OsmPreferenceScope, enabled: Boolean) {
        storage.putString(scopedKey(scope, "auto_crop_black_bars"), enabled.toString())
    }

    fun softwareVideoPreferred(scope: OsmPreferenceScope): Boolean =
        storage.getString(scopedKey(scope, "software_video"))?.toBooleanStrictOrNull() ?: false

    fun setSoftwareVideoPreferred(scope: OsmPreferenceScope, enabled: Boolean) {
        storage.putString(scopedKey(scope, "software_video"), enabled.toString())
    }

    fun diagnosticHudVisible(scope: OsmPreferenceScope): Boolean =
        storage.getString(scopedKey(scope, "diagnostic_hud"))?.toBooleanStrictOrNull() ?: false

    fun setDiagnosticHudVisible(scope: OsmPreferenceScope, visible: Boolean) {
        storage.putString(scopedKey(scope, "diagnostic_hud"), visible.toString())
    }

    fun pureBlackMode(scope: OsmPreferenceScope): Boolean =
        storage.getString(scopedKey(scope, "pure_black_mode"))?.toBooleanStrictOrNull() ?: false

    fun setPureBlackMode(scope: OsmPreferenceScope, enabled: Boolean) {
        storage.putString(scopedKey(scope, "pure_black_mode"), enabled.toString())
    }

    // ==================== Locked Device Preferences ====================

    fun lockedPreferences(scope: OsmPreferenceScope): OsmClientPreferences? {
        val raw = storage.getString(scopedKey(scope, "locked_prefs")) ?: return null
        return runCatching { json.decodeFromString<OsmClientPreferences>(raw) }.getOrNull()
    }

    fun setLockedPreferences(scope: OsmPreferenceScope, prefs: OsmClientPreferences?) {
        if (prefs == null) {
            storage.remove(scopedKey(scope, "locked_prefs"))
        } else {
            storage.putString(scopedKey(scope, "locked_prefs"), json.encodeToString(prefs))
        }
    }

    // ==================== Unsent Playback Stops ====================

    fun loadUnsentStops(scope: OsmPreferenceScope): Map<String, UnsentStop> {
        val raw = storage.getString(scopedKey(scope, "unsent_stops")) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, UnsentStop>>(raw) }.getOrDefault(emptyMap())
    }

    fun saveUnsentStops(scope: OsmPreferenceScope, stops: Map<String, UnsentStop>) {
        if (stops.isEmpty()) {
            storage.remove(scopedKey(scope, "unsent_stops"))
        } else {
            storage.putString(scopedKey(scope, "unsent_stops"), json.encodeToString(stops))
        }
    }

    // ==================== Ingest Monitor State (Per-Account) ====================

    fun ingestState(scope: OsmPreferenceScope): IngestState {
        val raw = storage.getString(scopedKey(scope, "ingest_state")) ?: return IngestState()
        return runCatching { json.decodeFromString<IngestState>(raw) }.getOrDefault(IngestState())
    }

    fun setIngestState(scope: OsmPreferenceScope, state: IngestState) {
        storage.putString(scopedKey(scope, "ingest_state"), json.encodeToString(state))
    }

    // ==================== App Update Ignored Version (Device-Wide) ====================

    fun ignoredUpdateVersionCode(): Int? =
        storage.getString(scopedKey(OsmPreferenceScope.Global, "ignored_update_version_code"))
            ?.toIntOrNull()
            ?.takeIf { it > 0 }

    fun setIgnoredUpdateVersionCode(versionCode: Int?) {
        val key = scopedKey(OsmPreferenceScope.Global, "ignored_update_version_code")
        if (versionCode == null || versionCode <= 0) {
            storage.remove(key)
        } else {
            storage.putString(key, versionCode.toString())
        }
    }

    private fun scopedKey(scope: OsmPreferenceScope, name: String): String = "${scope.key}::$name"

    companion object {
        private const val MAX_SEARCH_HISTORY = 20

        fun create(context: Context): PlaybackPreferencesStore {
            val prefs = context.getSharedPreferences("osm_playback_prefs", Context.MODE_PRIVATE)
            return PlaybackPreferencesStore(EncryptedPrefsStorage(prefs))
        }
    }
}
