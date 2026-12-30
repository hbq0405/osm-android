package com.onestopmedia.osm.player

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import com.onestopmedia.osm.core.model.DanmakuComment
import com.onestopmedia.osm.core.model.DanmakuSettings
import com.onestopmedia.osm.core.model.DanmakuTimeline
import com.onestopmedia.osm.core.network.OsmApiClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.floor

/**
 * Fetches danmaku in 2-minute windows from OSM and maintains a deduplicated sorted timeline.
 */
class OsmDanmakuEngine(
    private val api: OsmApiClient,
    private val itemId: String,
    private val playSessionId: String,
) {
    private val fetchedWindows = mutableSetOf<Int>()
    private val commentsByKey = linkedMapOf<String, DanmakuComment>()
    private val _timeline = MutableStateFlow(DanmakuTimeline())
    val timeline: StateFlow<DanmakuTimeline> = _timeline.asStateFlow()

    suspend fun ensureWindowLoaded(positionSeconds: Double) {
        val windowIndex = floor(maxOf(0.0, positionSeconds) / WINDOW_SECONDS).toInt()
        if (!fetchedWindows.add(windowIndex)) return
        val start = windowIndex * WINDOW_SECONDS
        val resp = runCatching { api.fetchDanmaku(itemId, playSessionId, start) }.getOrNull() ?: return
        if (!resp.available || resp.comments.isEmpty()) return
        for (c in resp.comments) {
            val key = c.id.ifBlank { "${(c.time * 100).toLong()}|${c.mode}|${c.text}" }
            commentsByKey[key] = c
        }
        _timeline.value = DanmakuTimeline(commentsByKey.values.toList())
    }

    fun clear() {
        fetchedWindows.clear()
        commentsByKey.clear()
        _timeline.value = DanmakuTimeline()
    }

    companion object {
        private const val WINDOW_SECONDS = 120.0
    }
}

/**
 * Smooth Jetpack Compose Canvas danmaku overlay supporting scrolling, top, and bottom comments,
 * with live font size, opacity, density (lane cap), display area fraction, and speed controls.
 */
@Composable
fun OsmDanmakuOverlay(
    timeline: DanmakuTimeline,
    positionMsProvider: () -> Long,
    isPlaying: Boolean,
    enabled: Boolean,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
) {
    if (!enabled) return
    val clamped = settings.clamped()
    val density = LocalDensity.current
    var frameTick by remember { mutableLongStateOf(0L) }

    LaunchedEffect(isPlaying, enabled) {
        while (enabled && isPlaying) {
            frameTick++
            delay(16L)
        }
    }

    val textSizePx = with(density) { clamped.fontSizeSp.sp.toPx() }
    val strokePaint = remember(textSizePx, clamped.opacity) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            textSize = textSizePx
            color = android.graphics.Color.argb((clamped.opacity * 200).toInt().coerceIn(0, 255), 0, 0, 0)
            isFakeBoldText = true
        }
    }
    val fillPaint = remember(textSizePx, clamped.opacity) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            textSize = textSizePx
            isFakeBoldText = true
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        // Read frameTick so Compose redraws at ~60fps while playing
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick

        val nowSec = positionMsProvider() / 1000.0
        val scrollDurationSec = (7.5 / clamped.speedMultiplier).coerceIn(3.5, 14.0)
        val staticDurationSec = 4.0
        val lookbackSec = maxOf(scrollDurationSec, staticDurationSec)
        val visible = timeline.slice(afterStart = nowSec - lookbackSec, upToEnd = nowSec + 0.05)
        if (visible.isEmpty()) return@Canvas

        val lineHeight = textSizePx * 1.32f
        val usableHeight = size.height * clamped.displayAreaFraction
        val maxLanes = maxOf(1, (usableHeight / lineHeight).toInt()).coerceAtMost(clamped.densityLevel * 4)
        val alphaInt = (clamped.opacity * 255).toInt().coerceIn(0, 255)
        val canvas = drawContext.canvas.nativeCanvas

        var rendered = 0
        val maxCount = clamped.densityLevel * 20
        for ((idx, comment) in visible.withIndex()) {
            if (rendered >= maxCount) break
            val age = nowSec - comment.time
            if (age < 0.0) continue

            val rgb = comment.color and 0xFFFFFF
            fillPaint.color = (alphaInt shl 24) or (if (rgb == 0) 0xFFFFFF else rgb)

            when (comment.mode) {
                5 -> if (clamped.showTop && age <= staticDurationSec) {
                    val lane = idx % maxLanes
                    val y = (lane + 1) * lineHeight
                    val textWidth = fillPaint.measureText(comment.text)
                    val x = (size.width - textWidth) / 2f
                    canvas.drawText(comment.text, x, y, strokePaint)
                    canvas.drawText(comment.text, x, y, fillPaint)
                    rendered++
                }
                4 -> if (clamped.showBottom && age <= staticDurationSec) {
                    val lane = idx % maxLanes
                    val y = size.height - 24f - lane * lineHeight
                    val textWidth = fillPaint.measureText(comment.text)
                    val x = (size.width - textWidth) / 2f
                    canvas.drawText(comment.text, x, y, strokePaint)
                    canvas.drawText(comment.text, x, y, fillPaint)
                    rendered++
                }
                else -> if (clamped.showScroll && age <= scrollDurationSec) {
                    val lane = idx % maxLanes
                    val y = (lane + 1) * lineHeight
                    val textWidth = fillPaint.measureText(comment.text)
                    val progress = (age / scrollDurationSec).toFloat()
                    val x = size.width - progress * (size.width + textWidth)
                    canvas.drawText(comment.text, x, y, strokePaint)
                    canvas.drawText(comment.text, x, y, fillPaint)
                    rendered++
                }
            }
        }
    }
}
