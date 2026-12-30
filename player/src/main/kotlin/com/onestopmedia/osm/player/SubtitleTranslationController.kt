package com.onestopmedia.osm.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.onestopmedia.osm.core.model.SubtitleTranslatedCue
import com.onestopmedia.osm.core.model.SubtitleTranslationRequest
import com.onestopmedia.osm.core.network.OsmApiClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * OSM server AI real-time subtitle translation controller.
 */
class SubtitleTranslationController(
    private val api: OsmApiClient,
    private val itemId: String,
    private val mediaSourceId: String,
    private val playSessionId: String,
    private val planKey: String,
) {
    private val _cues = MutableStateFlow<List<SubtitleTranslatedCue>>(emptyList())
    val cues: StateFlow<List<SubtitleTranslatedCue>> = _cues.asStateFlow()

    @Volatile
    var isComplete: Boolean = false
        private set

    suspend fun poll(positionMs: Long): Boolean {
        if (planKey.isBlank()) return false
        val resp = runCatching {
            api.requestSubtitleTranslation(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                playSessionId = playSessionId,
                payload = SubtitleTranslationRequest(
                    key = planKey,
                    position = positionMs.toInt().coerceAtLeast(0),
                    serverExtract = true,
                ),
            )
        }.getOrNull() ?: return false

        if (!resp.enabled) return false
        isComplete = resp.complete
        if (resp.cues.isNotEmpty()) {
            val merged = (_cues.value + resp.cues)
                .distinctBy { "${it.start}:${it.end}:${it.text}" }
                .sortedBy { it.start }
            _cues.value = merged
        }
        return true
    }

    fun activeCuesAt(positionMs: Long, offsetMs: Int = 0): List<SubtitleTranslatedCue> {
        val t = positionMs - offsetMs
        return _cues.value.filter { t in it.start.toLong()..it.end.toLong() }
    }
}

@Composable
fun OsmTranslatedSubtitleOverlay(
    cues: List<SubtitleTranslatedCue>,
    positionMs: Long,
    offsetMs: Int,
    sizePercent: Int,
    modifier: Modifier = Modifier,
) {
    val t = positionMs - offsetMs
    val active = cues.filter { t in it.start.toLong()..it.end.toLong() }
    if (active.isEmpty()) return

    val scale = OsmSubtitleSizeHelper.clamp(sizePercent) / 100f
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = 42.dp, start = 24.dp, end = 24.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            active.forEach { cue ->
                Column(
                    modifier = Modifier.padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    OutlinedSubtitleText(
                        text = cue.text,
                        color = Color.White,
                        fontSize = (18f * scale).sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (!cue.source.isNullOrBlank()) {
                        OutlinedSubtitleText(
                            text = cue.source!!,
                            color = Color(0xFFE6EFEA),
                            fontSize = (13f * scale).sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutlinedSubtitleText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight,
) {
    val outlineColor = Color(0xE6000000)
    Box(contentAlignment = Alignment.Center) {
        Text(
            text = text,
            color = outlineColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            textAlign = TextAlign.Center,
            style = TextStyle(
                drawStyle = Stroke(width = 6f, join = StrokeJoin.Round),
            ),
        )
        Text(
            text = text,
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight,
            textAlign = TextAlign.Center,
            style = TextStyle(
                shadow = Shadow(
                    color = outlineColor,
                    offset = Offset(0f, 2f),
                    blurRadius = 4f,
                ),
            ),
        )
    }
}
