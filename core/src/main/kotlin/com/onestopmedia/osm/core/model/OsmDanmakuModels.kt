package com.onestopmedia.osm.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DanmakuComment(
    val time: Double = 0.0,
    /** 1 = scrolling, 4 = bottom, 5 = top */
    val mode: Int = 1,
    val color: Int = 0xFFFFFF,
    val text: String = "",
    val id: String = "",
)

@Serializable
data class DanmakuResponse(
    val comments: List<DanmakuComment> = emptyList(),
    @SerialName("next_start") val nextStart: Double? = null,
    val available: Boolean = true,
)

@Serializable
data class DanmakuPreference(
    val enabled: Boolean = false,
    val available: Boolean = true,
)

@Serializable
data class DanmakuSettings(
    val fontSizeSp: Float = 18f,
    val opacity: Float = 0.85f,
    /** 0.25..1.0 fraction of screen height */
    val displayAreaFraction: Float = 0.5f,
    /** 0.5..2.0 speed multiplier */
    val speedMultiplier: Float = 1.0f,
    /** Max concurrent danmaku per lane / density 1..5 */
    val densityLevel: Int = 3,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val showScroll: Boolean = true,
) {
    fun clamped(): DanmakuSettings = copy(
        fontSizeSp = fontSizeSp.coerceIn(12f, 32f),
        opacity = opacity.coerceIn(0.2f, 1.0f),
        displayAreaFraction = displayAreaFraction.coerceIn(0.25f, 1.0f),
        speedMultiplier = speedMultiplier.coerceIn(0.5f, 2.0f),
        densityLevel = densityLevel.coerceIn(1, 5),
    )
}

@Serializable
data class DanmakuSwitch(
    val isOn: Boolean = false,
    val isSynced: Boolean = true,
)

class DanmakuTimeline(comments: List<DanmakuComment> = emptyList()) {
    val comments: List<DanmakuComment> = comments.sortedBy { it.time }

    fun slice(afterStart: Double, upToEnd: Double): List<DanmakuComment> {
        if (comments.isEmpty() || upToEnd <= afterStart) return emptyList()
        val from = firstIndexAfter(afterStart)
        val to = firstIndexAfter(upToEnd)
        return if (from < to) comments.subList(from, to) else emptyList()
    }

    private fun firstIndexAfter(time: Double): Int {
        var low = 0
        var high = comments.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (comments[mid].time > time) high = mid else low = mid + 1
        }
        return low
    }
}
