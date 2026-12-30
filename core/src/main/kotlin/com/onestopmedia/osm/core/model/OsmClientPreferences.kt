package com.onestopmedia.osm.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class SkipMode(val rawValue: Int, val label: String) {
    ShowButton(0, "显示跳过按钮"),
    AutoSkip(1, "自动跳过"),
    Disabled(2, "关闭");

    companion object {
        fun fromRaw(value: Int?): SkipMode = entries.firstOrNull { it.rawValue == value } ?: ShowButton
    }
}

@Serializable
enum class CardSize(val rawValue: Int, val label: String) {
    Small(0, "紧凑"),
    Medium(1, "标准"),
    Large(2, "大卡片");

    companion object {
        fun fromRaw(value: Int?): CardSize = entries.firstOrNull { it.rawValue == value } ?: Medium
    }
}

@Serializable
data class PriorityLists(
    @SerialName("audio_lang_priority") val audio: List<String>? = null,
    @SerialName("subtitle_priority") val subtitle: List<String>? = null,
)

@Serializable
data class PlaybackPreferencesPayload(
    @SerialName("preferences") val personal: PriorityLists = PriorityLists(),
    @SerialName("global_preferences") val global: PriorityLists = PriorityLists(),
    @SerialName("hide_watched_latest") val hideWatchedLatest: Boolean = false,
    @SerialName("show_placeholder_items") val showPlaceholderItems: Boolean = false,
    @SerialName("show_total_episode_count") val showTotalEpisodeCount: Boolean = false,
) {
    val audioPriority: List<String> get() = personal.audio.orEmpty()
    val subtitlePriority: List<String> get() = personal.subtitle.orEmpty()
    val globalAudioPriority: List<String> get() = global.audio.orEmpty()
    val globalSubtitlePriority: List<String> get() = global.subtitle.orEmpty()
    val effectiveAudioPriority: List<String> get() = audioPriority.ifEmpty { globalAudioPriority }
    val effectiveSubtitlePriority: List<String> get() = subtitlePriority.ifEmpty { globalSubtitlePriority }
}

@Serializable
data class OsmClientPreferences(
    @SerialName("skip_mode") val skipModeRaw: Int = 0,
    @SerialName("show_home_libraries") val showHomeLibraries: Boolean = true,
    @SerialName("home_carousel") val homeCarousel: Boolean = true,
    @SerialName("card_size") val cardSizeRaw: Int = 1,
    @SerialName("prefer_music_video_audio") val prefersMusicVideoAudio: Boolean = false,
    @SerialName("theme_color") val themeColor: String = "",
    @SerialName("playback_preferences") val playback: PlaybackPreferencesPayload = PlaybackPreferencesPayload(),
) {
    val skipMode: SkipMode get() = SkipMode.fromRaw(skipModeRaw)
    val cardSize: CardSize get() = CardSize.fromRaw(cardSizeRaw)

    fun applying(change: PreferenceChange): OsmClientPreferences = when (change) {
        is PreferenceChange.SkipModeChange -> copy(skipModeRaw = change.mode.rawValue)
        is PreferenceChange.ShowHomeLibraries -> copy(showHomeLibraries = change.value)
        is PreferenceChange.HomeCarousel -> copy(homeCarousel = change.value)
        is PreferenceChange.CardSizeChange -> copy(cardSizeRaw = change.size.rawValue)
        is PreferenceChange.PrefersMusicVideoAudio -> copy(prefersMusicVideoAudio = change.value)
        is PreferenceChange.AudioPriority -> copy(
            playback = playback.copy(personal = playback.personal.copy(audio = change.codes)),
        )
        is PreferenceChange.SubtitlePriority -> copy(
            playback = playback.copy(personal = playback.personal.copy(subtitle = change.codes)),
        )
        is PreferenceChange.HideWatchedLatest -> copy(playback = playback.copy(hideWatchedLatest = change.value))
        is PreferenceChange.ShowPlaceholderItems -> copy(playback = playback.copy(showPlaceholderItems = change.value))
        is PreferenceChange.ShowTotalEpisodeCount -> copy(playback = playback.copy(showTotalEpisodeCount = change.value))
    }
}

sealed interface PreferenceChange {
    data class SkipModeChange(val mode: SkipMode) : PreferenceChange
    data class ShowHomeLibraries(val value: Boolean) : PreferenceChange
    data class HomeCarousel(val value: Boolean) : PreferenceChange
    data class CardSizeChange(val size: CardSize) : PreferenceChange
    data class PrefersMusicVideoAudio(val value: Boolean) : PreferenceChange
    data class AudioPriority(val codes: List<String>) : PreferenceChange
    data class SubtitlePriority(val codes: List<String>) : PreferenceChange
    data class HideWatchedLatest(val value: Boolean) : PreferenceChange
    data class ShowPlaceholderItems(val value: Boolean) : PreferenceChange
    data class ShowTotalEpisodeCount(val value: Boolean) : PreferenceChange
}

@Serializable
data class LockedPreferencesHeader(
    @SerialName("audio_lang_priority") val audioLangPriority: List<String> = emptyList(),
    @SerialName("subtitle_priority") val subtitlePriority: List<String> = emptyList(),
    @SerialName("hide_watched_latest") val hideWatchedLatest: Boolean = false,
    @SerialName("show_placeholder_items") val showPlaceholderItems: Boolean = false,
    @SerialName("show_total_episode_count") val showTotalEpisodeCount: Boolean = false,
) {
    companion object {
        fun from(playback: PlaybackPreferencesPayload) = LockedPreferencesHeader(
            audioLangPriority = playback.effectiveAudioPriority,
            subtitlePriority = playback.effectiveSubtitlePriority,
            hideWatchedLatest = playback.hideWatchedLatest,
            showPlaceholderItems = playback.showPlaceholderItems,
            showTotalEpisodeCount = playback.showTotalEpisodeCount,
        )
    }
}

@Serializable
data class ResumeLibrary(
    val id: Int,
    val name: String = "",
    val hidden: Boolean = false,
)
