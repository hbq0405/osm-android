package com.onestopmedia.osm.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
data class PlaybackInfoResponse(
    @SerialName("MediaSources") val mediaSources: List<MediaSource> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String = "",
    @SerialName("DefaultAudioStreamIndex") val defaultAudioStreamIndex: Int? = null,
    @SerialName("DefaultSubtitleStreamIndex") val defaultSubtitleStreamIndex: Int? = null,
)

@Serializable
data class SubtitleTranslationCueInput(
    val start: Int,
    val end: Int,
    val text: String,
)

@Serializable
data class SubtitleTranslationRequest(
    val key: String,
    val position: Int,
    val cues: List<SubtitleTranslationCueInput> = emptyList(),
    @SerialName("server_extract") val serverExtract: Boolean = true,
) {
    fun clamped(): SubtitleTranslationRequest = copy(position = position.coerceIn(0, 604_800_000))
}

@Serializable
data class SubtitleTranslatedCue(
    val start: Int,
    val end: Int,
    val text: String,
    val source: String? = null,
)

@Serializable
data class SubtitleTranslationResponse(
    @SerialName("Enabled") val enabled: Boolean = false,
    @SerialName("Key") val key: String? = null,
    @SerialName("Complete") val complete: Boolean = false,
    @SerialName("Cues") val cues: List<SubtitleTranslatedCue> = emptyList(),
    @SerialName("SourceIndex") val sourceIndex: Int? = null,
    @SerialName("SourceOrdinal") val sourceOrdinal: Int? = null,
    @SerialName("Mode") val mode: String? = null,
    @SerialName("Target") val target: String? = null,
    @SerialName("IsBitmap") val isBitmap: Boolean = false,
)

@Serializable
data class PlaybackReportPayload(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("AudioStreamIndex") val audioStreamIndex: Int? = null,
    @SerialName("SubtitleStreamIndex") val subtitleStreamIndex: Int? = null,
    @SerialName("PlayedToCompletion") val playedToCompletion: Boolean? = null,
)

@Serializable
data class UnsentStop(
    val itemId: String,
    val payload: PlaybackReportPayload,
    val recordedAtEpochMs: Long = System.currentTimeMillis(),
)

data class PlaybackQuality(
    val width: Int,
    val height: Int,
    /** 0 = Auto, -1 = Original, >0 = Server transcode target bitrate in Mbps. */
    val megabits: Int,
) {
    val isTranscoded: Boolean get() = megabits > 0
    val isAuto: Boolean get() = megabits == 0
    val isOriginal: Boolean get() = megabits < 0

    private val resolutionLabel: String get() = if (height == 2160) "4K" else "${height}p"

    val label: String
        get() = when {
            megabits == 0 -> "自动"
            megabits < 0 -> "原画"
            else -> "$resolutionLabel · $megabits Mbps"
        }

    val shortLabel: String get() = if (isTranscoded) "$resolutionLabel ${megabits}M" else label

    companion object {
        val Auto = PlaybackQuality(0, 0, 0)
        val Original = PlaybackQuality(0, 0, -1)

        val All: List<PlaybackQuality> = listOf(
            Auto,
            Original,
            PlaybackQuality(3840, 2160, 80),
            PlaybackQuality(3840, 2160, 40),
            PlaybackQuality(1920, 1080, 20),
            PlaybackQuality(1920, 1080, 12),
            PlaybackQuality(1920, 1080, 8),
            PlaybackQuality(1920, 1080, 4),
            PlaybackQuality(1280, 720, 2),
            PlaybackQuality(1280, 720, 1),
        )
    }
}

@Serializable
data class TranscodeCapability(
    @SerialName("Width") val width: Int = 3840,
    @SerialName("Height") val height: Int = 2160,
    @SerialName("FrameRate") val frameRate: Int = 60,
)

@Serializable
data class TranscodeRequest(
    @SerialName("MediaSourceId") val mediaSourceId: String,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("Reason") val reason: String,
    @SerialName("Bitrate") val bitrate: Int,
    @SerialName("MaxWidth") val maxWidth: Int,
    @SerialName("MaxHeight") val maxHeight: Int,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("AudioStreamIndex") val audioStreamIndex: Int,
    @SerialName("SubtitleIndex") val subtitleIndex: Int,
    @SerialName("H264") val h264: List<TranscodeCapability> = listOf(TranscodeCapability()),
) {
    companion object {
        fun build(
            mediaSourceId: String,
            playSessionId: String,
            quality: PlaybackQuality,
            positionSeconds: Double,
            audioStreamIndex: Int?,
            embeddedSubtitleIndex: Int?,
        ): TranscodeRequest = TranscodeRequest(
            mediaSourceId = mediaSourceId,
            playSessionId = playSessionId,
            reason = if (quality.isTranscoded) "user_bitrate" else "decoder_error",
            bitrate = maxOf(0, quality.megabits) * 1_000_000,
            maxWidth = quality.width,
            maxHeight = quality.height,
            positionTicks = (maxOf(0.0, positionSeconds) * 10_000_000.0).toLong(),
            audioStreamIndex = audioStreamIndex ?: -1,
            subtitleIndex = embeddedSubtitleIndex ?: -1,
        )
    }
}

@Serializable
data class TranscodeResponse(
    @SerialName("SessionId") val sessionId: String? = null,
    @SerialName("DirectStreamUrl") val directStreamUrl: String? = null,
    @SerialName("Method") val method: String? = null,
    @SerialName("AssistanceAllowed") val assistanceAllowed: Boolean? = null,
)

enum class SkipSegmentKind(val label: String) {
    Intro("片头"),
    Ad("广告贴片"),
    Preview("下集预告"),
    Outro("片尾"),
}

data class SkipSegment(
    val kind: SkipSegmentKind,
    val startSeconds: Double,
    val endSeconds: Double,
    val title: String = kind.label,
) {
    val durationSeconds: Double get() = maxOf(0.0, endSeconds - startSeconds)
    fun contains(positionSeconds: Double): Boolean = positionSeconds >= startSeconds && positionSeconds < endSeconds - 0.2
}

object SkipSegmentExtractor {
    fun extract(chapters: List<ChapterMarker>, totalDurationSeconds: Double): List<SkipSegment> {
        if (chapters.isEmpty()) return emptyList()
        val sorted = chapters.sortedBy { it.startPositionTicks }
        val result = mutableListOf<SkipSegment>()
        var idx = 0
        while (idx < sorted.size) {
            val chapter = sorted[idx]
            val marker = (chapter.markerType ?: "").lowercase(Locale.ROOT)
            val name = (chapter.name ?: "").lowercase(Locale.ROOT)
            val kind = when {
                marker == "introstart" || marker == "intro" || name.contains("片头") || name == "intro" || name == "op" ->
                    SkipSegmentKind.Intro
                marker == "commercialstart" || marker == "adstart" || marker == "ad" || name.contains("广告") || name.contains("贴片") ->
                    SkipSegmentKind.Ad
                marker == "previewstart" || marker == "preview" || name.contains("预告") || name.contains("下集") ->
                    SkipSegmentKind.Preview
                marker == "creditsstart" || marker == "outrostart" || marker == "outro" || name.contains("片尾") || name == "ed" || name == "outro" || name == "credits" ->
                    SkipSegmentKind.Outro
                else -> null
            }
            if (kind != null) {
                val start = chapter.startSeconds
                val explicitEnd = chapter.endSeconds
                val nextChapter = sorted.getOrNull(idx + 1)
                val end = when {
                    explicitEnd != null && explicitEnd > start -> explicitEnd
                    nextChapter != null && nextChapter.startSeconds > start -> nextChapter.startSeconds
                    kind == SkipSegmentKind.Outro && totalDurationSeconds > start -> totalDurationSeconds
                    else -> start
                }
                if (end > start + 0.5) {
                    result.add(
                        SkipSegment(
                            kind = kind,
                            startSeconds = start,
                            endSeconds = end,
                            title = chapter.name?.takeIf { it.isNotBlank() } ?: kind.label,
                        ),
                    )
                }
            }
            idx++
        }
        return result
    }
}

object TrackPreselector {
    /**
     * Resolves initial audio stream index:
     * 1. Per-season audio ordinal lock (`lockedAudioOrdinal`, 0-based among audio streams)
     * 2. Account audio language priority
     * 3. Server defaultAudioStreamIndex / stream isDefault / first audio stream
     */
    fun selectAudioStreamIndex(
        source: MediaSource,
        lockedAudioOrdinal: Int?,
        audioLangPriority: List<String>,
        fallbackDefaultIndex: Int? = source.defaultAudioStreamIndex,
    ): Int? {
        val audioStreams = source.audioStreams
        if (audioStreams.isEmpty()) return null
        if (lockedAudioOrdinal != null && lockedAudioOrdinal in audioStreams.indices) {
            return audioStreams[lockedAudioOrdinal].index
        }
        for (lang in audioLangPriority) {
            val needle = lang.trim().lowercase(Locale.ROOT)
            if (needle.isEmpty()) continue
            val matched = audioStreams.firstOrNull { stream ->
                matchesLanguage(stream, needle)
            }
            if (matched != null) return matched.index
        }
        if (fallbackDefaultIndex != null && audioStreams.any { it.index == fallbackDefaultIndex }) {
            return fallbackDefaultIndex
        }
        return audioStreams.firstOrNull { it.isDefault }?.index ?: audioStreams.first().index
    }

    /**
     * Resolves initial subtitle stream index (`null` = subtitle off).
     */
    fun selectSubtitleStreamIndex(
        source: MediaSource,
        subtitlePriority: List<String>,
        fallbackDefaultIndex: Int? = source.defaultSubtitleStreamIndex,
    ): Int? {
        val subs = source.subtitleStreams
        if (subs.isEmpty()) return null
        for (pref in subtitlePriority) {
            val needle = pref.trim().lowercase(Locale.ROOT)
            if (needle.isEmpty()) continue
            if (needle == "off" || needle == "none" || needle == "关闭") return null
            val matched = subs.firstOrNull { stream -> matchesSubtitlePreference(stream, needle) }
            if (matched != null) return matched.index
        }
        if (fallbackDefaultIndex != null && subs.any { it.index == fallbackDefaultIndex }) {
            return fallbackDefaultIndex
        }
        return subs.firstOrNull { it.isDefault }?.index
    }

    fun audioOrdinalForIndex(source: MediaSource, streamIndex: Int): Int? {
        val idx = source.audioStreams.indexOfFirst { it.index == streamIndex }
        return if (idx >= 0) idx else null
    }

    private fun matchesLanguage(stream: MediaStream, needle: String): Boolean {
        val lang = (stream.language ?: "").lowercase(Locale.ROOT)
        val title = (stream.title ?: "").lowercase(Locale.ROOT)
        val display = (stream.displayTitle ?: "").lowercase(Locale.ROOT)
        if (lang == needle || lang.startsWith("$needle-") || lang.startsWith("${needle}_")) return true
        return when (needle) {
            "zh", "chi", "zho", "chs", "cht", "cmn" ->
                lang in setOf("zh", "chi", "zho", "chs", "cht", "cmn") ||
                    title.contains("中") || title.contains("国语") || title.contains("简") || title.contains("繁") ||
                    display.contains("chinese") || display.contains("中文")
            "yue", "cantonese" ->
                lang == "yue" || title.contains("粤") || display.contains("cantonese")
            "ja", "jpn" -> lang == "ja" || lang == "jpn" || title.contains("日") || display.contains("japanese")
            "en", "eng" -> lang == "en" || lang == "eng" || title.contains("英") || display.contains("english")
            "ko", "kor" -> lang == "ko" || lang == "kor" || title.contains("韩") || display.contains("korean")
            else -> title.contains(needle) || display.contains(needle)
        }
    }

    private fun matchesSubtitlePreference(stream: MediaStream, needle: String): Boolean {
        val title = (stream.title ?: "").lowercase(Locale.ROOT)
        val display = (stream.displayTitle ?: "").lowercase(Locale.ROOT)
        return when (needle) {
            "chs", "sc", "zh-hans", "simplified" ->
                (title.contains("简") || display.contains("简") || display.contains("chs") || display.contains("simplified"))
            "cht", "tc", "zh-hant", "traditional" ->
                (title.contains("繁") || display.contains("繁") || display.contains("cht") || display.contains("traditional"))
            "bilingual", "zh-en", "双语" ->
                title.contains("双语") || display.contains("双语") || display.contains("bilingual")
            "ass", "ssa" -> stream.isAssSubtitle
            else -> matchesLanguage(stream, needle)
        }
    }
}

/**
 * Remembered subtitle preference per title (matching `osm-ios`'s `OSMSubtitleChoice`).
 */
@Serializable
sealed class SubtitleChoice {
    @Serializable
    @SerialName("off")
    data object Off : SubtitleChoice()

    @Serializable
    @SerialName("translation")
    data object Translation : SubtitleChoice()

    @Serializable
    @SerialName("track")
    data class Track(
        val language: String? = null,
        val label: String,
    ) : SubtitleChoice()
}

/**
 * Concrete subtitle selection for a specific `MediaSource` (matching `osm-ios`'s `OSMSubtitleSelection`).
 */
sealed class SubtitleSelection {
    data object Off : SubtitleSelection()
    data object Translation : SubtitleSelection()
    data class Stream(val index: Int) : SubtitleSelection()
}

/**
 * Resolves the initial subtitle selection for this source: remembered choice where offered,
 * otherwise account subtitle priority / server default / AI translation plan.
 */
fun MediaSource.initialSubtitle(
    choice: SubtitleChoice?,
    subtitlePriority: List<String> = emptyList(),
    fallbackDefaultIndex: Int? = defaultSubtitleStreamIndex,
): SubtitleSelection? {
    val canTranslate = !subtitleTranslation?.key.isNullOrBlank()
    when (choice) {
        SubtitleChoice.Off -> return SubtitleSelection.Off
        SubtitleChoice.Translation -> if (canTranslate) return SubtitleSelection.Translation
        is SubtitleChoice.Track -> {
            val sameLanguage = subtitleStreams.filter { it.language == choice.language }
            val match = sameLanguage.firstOrNull { it.formattedLabel == choice.label }
                ?: sameLanguage.firstOrNull { it.displayTitle == choice.label }
                ?: if (choice.language == null) null else sameLanguage.firstOrNull()
            if (match != null) return SubtitleSelection.Stream(match.index)
        }
        null -> Unit
    }
    val preferred = TrackPreselector.selectSubtitleStreamIndex(this, subtitlePriority, fallbackDefaultIndex)
    if (preferred != null && preferred >= 0) return SubtitleSelection.Stream(preferred)
    return if (canTranslate) SubtitleSelection.Translation else null
}
