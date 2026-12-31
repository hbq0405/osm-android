package com.onestopmedia.osm.android.ui.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.android.state.VideoPlaybackLaunch
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.LocalOsmTheme
import com.onestopmedia.osm.designsystem.OsmGlassSurface
import com.onestopmedia.osm.designsystem.OsmTitleLogo
import com.onestopmedia.osm.designsystem.OsmTokens
import com.onestopmedia.osm.player.*
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

private enum class PlayerSheetType {
    None, Quality, TracksAndSubtitles, Danmaku, VersionsAndDisc
}

@OptIn(UnstableApi::class)
@Composable
fun FullScreenPlayerScreen(
    appState: OsmAppState,
    launch: VideoPlaybackLaunch,
    isInPipMode: Boolean,
    onRequestPip: (OsmPlayerSession) -> Unit,
    onClose: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val context = LocalContext.current
    val activity = context as? Activity
    val coroutineScope = rememberCoroutineScope()
    val accent = LocalOsmTheme.current.accent

    val playerSession = remember(launch.launchId) {
        OsmPlayerSession(
            context = context.applicationContext,
            api = session.api,
            scope = session.scope,
            prefsStore = appState.prefsStore,
            coroutineScope = coroutineScope,
            accountPrefs = { appState.uiState.value.preferences },
            onUnsentStop = { appState.recordUnsentStop(it) },
        )
    }
    val pState by playerSession.state.collectAsState()
    val danmakuTimeline by playerSession.danmakuTimeline.collectAsState()
    var danmakuSettings by remember(session.scope) {
        mutableStateOf(appState.prefsStore.danmakuSettings(session.scope))
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(PlayerSheetType.None) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }

    // Landscape orientation lock & immersive full-screen bars
    DisposableEffect(activity) {
        val prevOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val insets = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.requestedOrientation = prevOrientation
            insets?.show(WindowInsetsCompat.Type.systemBars())
            playerSession.release()
        }
    }

    LaunchedEffect(launch.launchId) {
        playerSession.loadItem(
            itemId = launch.itemId,
            preferredSourceId = launch.preferredSourceId,
            startPositionMs = launch.startPositionMs,
            preselectedAudioIndex = launch.preselectedAudioIndex,
            preselectedSubtitleIndex = launch.preselectedSubtitleIndex,
            preselectedSubtitleSelection = launch.preselectedSubtitleSelection,
        )
    }

    LaunchedEffect(controlsVisible, pState.isPlaying, activeSheet) {
        if (controlsVisible && pState.isPlaying && activeSheet == PlayerSheetType.None) {
            delay(4_500L)
            controlsVisible = false
        }
    }

    LaunchedEffect(pState.notice) {
        if (pState.notice != null) {
            delay(3_000L)
            playerSession.clearNotice()
        }
    }

    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val cropScale = if (pState.zoomMode == VideoZoomMode.AutoCropBlackBars) pState.blackBarCropScale else 1f

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        // Video Surface + PGS & libass SubtitleView
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    OsmSubtitleStyleHelper.applyTransparentStyle(subtitleView, pState.subtitleSizePercent)
                    playerSession.attachSubtitleView(subtitleView)
                }
            },
            update = { view ->
                if (view.player !== playerSession.exoPlayer) {
                    view.player = playerSession.exoPlayer
                }
                view.resizeMode = when (pState.zoomMode) {
                    VideoZoomMode.Fill -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(scaleX = cropScale, scaleY = cropScale),
        )

        // AI Translated Subtitle Overlay
        if (pState.aiTranslationEnabled && pState.aiTranslatedCues.isNotEmpty()) {
            OsmTranslatedSubtitleOverlay(
                cues = pState.aiTranslatedCues,
                positionMs = pState.positionMs,
                offsetMs = pState.subtitleOffsetMs,
                sizePercent = pState.subtitleSizePercent,
            )
        }

        // Danmaku Canvas Layer
        if (!isInPipMode) {
            OsmDanmakuOverlay(
                timeline = danmakuTimeline,
                positionMsProvider = { playerSession.exoPlayer?.currentPosition ?: pState.positionMs },
                isPlaying = pState.isPlaying,
                enabled = pState.danmakuEnabled,
                settings = danmakuSettings,
            )
        }

        // Touch Gesture Overlay (Left Brightness, Right Volume, Horizontal Seek, Double-Tap, Long-Press 2x)
        if (!isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { controlsVisible = !controlsVisible },
                            onDoubleTap = { offset ->
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                when {
                                    offset.x < w * 0.28f -> {
                                        playerSession.seekBy(-10_000L)
                                        gestureHudText = "快退 10 秒"
                                    }
                                    offset.x > w * 0.72f -> {
                                        playerSession.seekBy(10_000L)
                                        gestureHudText = "快进 10 秒"
                                    }
                                    else -> playerSession.togglePlayPause()
                                }
                            },
                            onLongPress = {
                                playerSession.setLongPressSpeedBoost(true)
                                gestureHudText = "2.0× 倍速播放中"
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (pState.isLongPressBoost) {
                                    playerSession.setLongPressSpeedBoost(false)
                                    gestureHudText = null
                                }
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        var dragMode = 0 // 1=seek, 2=brightness, 3=volume
                        var startPosMs = 0L
                        var accumulatedX = 0f
                        detectDragGestures(
                            onDragStart = { start ->
                                dragMode = 0
                                accumulatedX = 0f
                                startPosMs = pState.positionMs
                            },
                            onDragEnd = { gestureHudText = null },
                            onDragCancel = { gestureHudText = null },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                if (dragMode == 0) {
                                    dragMode = if (abs(dragAmount.x) > abs(dragAmount.y)) {
                                        1
                                    } else if (change.position.x < w * 0.5f) {
                                        2
                                    } else {
                                        3
                                    }
                                }
                                when (dragMode) {
                                    1 -> {
                                        accumulatedX += dragAmount.x
                                        val deltaMs = ((accumulatedX / w) * 120_000f).toLong()
                                        val target = (startPosMs + deltaMs).coerceIn(0L, pState.durationMs.coerceAtLeast(1L))
                                        playerSession.seekTo(target)
                                        gestureHudText = "${formatTimeMs(target)} / ${formatTimeMs(pState.durationMs)}"
                                    }
                                    2 -> {
                                        activity?.window?.let { win ->
                                            val lp = win.attributes
                                            val cur = if (lp.screenBrightness < 0f) 0.5f else lp.screenBrightness
                                            val next = (cur - dragAmount.y / h).coerceIn(0.05f, 1.0f)
                                            lp.screenBrightness = next
                                            win.attributes = lp
                                            gestureHudText = "亮度 ${(next * 100).toInt()}%"
                                        }
                                    }
                                    3 -> {
                                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                        val step = if (dragAmount.y < -12f) 1 else if (dragAmount.y > 12f) -1 else 0
                                        if (step != 0) {
                                            val next = (curVol + step).coerceIn(0, maxVol)
                                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                            gestureHudText = "音量 ${(next * 100 / maxVol)}%"
                                        }
                                    }
                                }
                            },
                        )
                    },
            )
        }

        // Loading / Buffering spinner
        if (pState.isLoading || pState.isBuffering) {
            CircularProgressIndicator(
                color = accent,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Gesture / Notice HUD pill
        val hudBadge = gestureHudText ?: pState.notice
        if (!isInPipMode && !hudBadge.isNullOrBlank()) {
            OsmGlassSurface(
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 64.dp),
                cornerRadius = 20.dp,
            ) {
                Text(
                    hudBadge,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        // Live Diagnostic HUD
        if (!isInPipMode && pState.showDiagnosticHud) {
            val d = pState.diagnostic
            OsmGlassSurface(
                modifier = Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 56.dp),
                cornerRadius = 12.dp,
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "${d.videoDecoderKind.label} · ${d.videoCodec} ${d.width}×${d.height} @ ${"%.1f".format(d.fps)}fps",
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "解码器：${d.videoDecoderName.ifBlank { "待检测" }}",
                        color = Color.White,
                        fontSize = 10.sp,
                    )
                    Text(
                        "音频：${d.audioCodec} ${d.audioChannels}ch · ${d.deliveryMode}" +
                            if (d.directLinkRetries > 0) " · 403重拉×${d.directLinkRetries}" else "",
                        color = OsmTokens.TextSecondary,
                        fontSize = 10.sp,
                    )
                }
            }
        }

        // One-tap Skip Segment Floating Pill (Intro / Ad / Preview / Outro)
        val activeSeg = pState.activeSkipSegment
        if (!isInPipMode && activeSeg != null) {
            Button(
                onClick = { playerSession.skipSegment(activeSeg) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 24.dp, bottom = 92.dp),
                shape = RoundedCornerShape(20.dp),
            ) {
                Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("跳过${activeSeg.title}", fontWeight = FontWeight.Bold)
            }
        }

        // Error overlay
        if (!pState.errorMessage.isNullOrBlank()) {
            OsmGlassSurface(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                cornerRadius = 18.dp,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(pState.errorMessage!!, color = OsmTokens.Crimson)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { playerSession.loadItem(launch.itemId, launch.preferredSourceId) }) { Text("重试") }
                        OutlinedButton(onClick = { playerSession.selectQuality(PlaybackQuality(1920, 1080, 8)) }) { Text("切 1080p 转码") }
                        TextButton(onClick = onClose) { Text("退出") }
                    }
                }
            }
        }

        // Top & Bottom Controls Overlay
        AnimatedVisibility(visible = controlsVisible && !isInPipMode, modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Color.White)
                    }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        val currentItem = pState.item
                        val isEpisode = currentItem?.type.equals("Episode", ignoreCase = true)
                        val title = currentItem?.let {
                            listOfNotNull(it.seriesName, it.episodeCodeLabel, it.name).joinToString(" · ")
                        } ?: "正在加载…"
                        val episodeInlineText = currentItem?.let {
                            listOfNotNull(it.episodeCodeLabel, it.name).joinToString(" · ").ifBlank { it.name }
                        }
                        val playerLogoUrl = remember(
                            currentItem?.id,
                            currentItem?.useLogoAsTitle,
                            currentItem?.imageTags,
                            pState.seriesItem?.id,
                            pState.seriesItem?.useLogoAsTitle,
                            pState.seriesItem?.imageTags,
                            session.resolvedEndpoint,
                            session.accessToken,
                        ) {
                            val logoSource = if (isEpisode) pState.seriesItem else currentItem
                            PlaybackAddressResolver.detailTitleLogoUrl(
                                item = logoSource,
                                serverEndpoint = session.resolvedEndpoint,
                                accessToken = session.accessToken,
                                maxWidth = 540,
                            )
                        }
                        OsmTitleLogo(
                            logoUrl = playerLogoUrl,
                            title = title,
                            scope = session.scope,
                            textStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            textColor = Color.White,
                            maxLogoHeight = 30.dp,
                            maxLogoWidth = if (isEpisode) 150.dp else 200.dp,
                            keepText = isEpisode,
                            inlineText = episodeInlineText,
                            maxLines = 1,
                        )
                    }
                    IconButton(onClick = { playerSession.toggleDiagnosticHud(!pState.showDiagnosticHud) }) {
                        Icon(Icons.Rounded.Speed, contentDescription = "诊断 HUD", tint = if (pState.showDiagnosticHud) accent else Color.White)
                    }
                    IconButton(onClick = { onRequestPip(playerSession) }) {
                        Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = "画中画", tint = Color.White)
                    }
                }

                // Bottom Bar with Colored Skip-Segment Timeline
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Colored progress markers + Seek Slider
                    val durMs = pState.durationMs.coerceAtLeast(1L)
                    Box(modifier = Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.Center) {
                        if (pState.skipSegments.isNotEmpty()) {
                            Canvas(modifier = Modifier.fillMaxWidth().height(6.dp).padding(horizontal = 8.dp)) {
                                pState.skipSegments.forEach { seg ->
                                    val startFrac = ((seg.startSeconds * 1000.0) / durMs).toFloat().coerceIn(0f, 1f)
                                    val endFrac = ((seg.endSeconds * 1000.0) / durMs).toFloat().coerceIn(startFrac, 1f)
                                    val segColor = when (seg.kind) {
                                        SkipSegmentKind.Intro -> OsmTokens.Emerald
                                        SkipSegmentKind.Ad -> OsmTokens.Crimson
                                        SkipSegmentKind.Preview -> OsmTokens.Sky
                                        SkipSegmentKind.Outro -> OsmTokens.Amber
                                    }
                                    drawRect(
                                        color = segColor,
                                        topLeft = Offset(size.width * startFrac, 0f),
                                        size = Size(size.width * (endFrac - startFrac), size.height),
                                    )
                                }
                            }
                        }
                        Slider(
                            value = (pState.positionMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f),
                            onValueChange = { frac -> playerSession.seekTo((frac * durMs).toLong()) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(onClick = { playerSession.togglePlayPause() }) {
                            Icon(
                                if (pState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "播放/暂停",
                                tint = Color.White,
                            )
                        }
                        if (pState.hasPreviousEpisode) {
                            IconButton(onClick = { playerSession.playPreviousEpisode() }) {
                                Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一集", tint = Color.White)
                            }
                        }
                        if (pState.hasNextEpisode) {
                            IconButton(onClick = { playerSession.playNextEpisode() }) {
                                Icon(Icons.Rounded.SkipNext, contentDescription = "下一集", tint = Color.White)
                            }
                        }
                        Text(
                            "${formatTimeMs(pState.positionMs)} / ${formatTimeMs(pState.durationMs)}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Spacer(Modifier.weight(1f))

                        TextButton(onClick = { activeSheet = PlayerSheetType.Quality }) {
                            Text(pState.quality.shortLabel, color = accent)
                        }
                        TextButton(onClick = { activeSheet = PlayerSheetType.TracksAndSubtitles }) {
                            Text("音轨/字幕", color = Color.White)
                        }
                        TextButton(onClick = { activeSheet = PlayerSheetType.Danmaku }) {
                            Text(if (pState.danmakuEnabled) "弹幕开" else "弹幕关", color = if (pState.danmakuEnabled) accent else Color.White)
                        }
                        TextButton(onClick = {
                            val nextSpeed = when (pState.playbackSpeed) {
                                1.0f -> 1.25f
                                1.25f -> 1.5f
                                1.5f -> 2.0f
                                else -> 1.0f
                            }
                            playerSession.setPlaybackSpeed(nextSpeed)
                        }) {
                            Text("${pState.playbackSpeed}×", color = Color.White)
                        }
                        TextButton(onClick = { activeSheet = PlayerSheetType.VersionsAndDisc }) {
                            Text("画面/版本", color = Color.White)
                        }
                    }
                }
            }
        }
    }

    // Control Sheets
    when (activeSheet) {
        PlayerSheetType.None -> Unit
        PlayerSheetType.Quality -> PlayerQualitySheet(
            current = pState.quality,
            onSelect = { playerSession.selectQuality(it); activeSheet = PlayerSheetType.None },
            onDismiss = { activeSheet = PlayerSheetType.None },
        )
        PlayerSheetType.TracksAndSubtitles -> PlayerTracksSheet(
            state = pState,
            onSelectAudio = { idx, lock -> playerSession.selectAudioStream(idx, lock) },
            onClearAudioLock = { playerSession.clearSeasonAudioLock() },
            onSelectSubtitle = { playerSession.selectSubtitleStream(it) },
            onAdjustOffset = { playerSession.adjustSubtitleOffset(it) },
            onSubtitleSize = { playerSession.setSubtitleSizePercent(it) },
            onToggleLibass = { playerSession.toggleLibass(it) },
            onToggleAiTranslate = { playerSession.toggleAiSubtitleTranslation(it) },
            onDismiss = { activeSheet = PlayerSheetType.None },
        )
        PlayerSheetType.Danmaku -> PlayerDanmakuSheet(
            enabled = pState.danmakuEnabled,
            settings = danmakuSettings,
            onToggle = { playerSession.toggleDanmaku(it) },
            onChangeSettings = {
                danmakuSettings = it.clamped()
                appState.prefsStore.setDanmakuSettings(session.scope, danmakuSettings)
            },
            onDismiss = { activeSheet = PlayerSheetType.None },
        )
        PlayerSheetType.VersionsAndDisc -> PlayerVersionsAndZoomSheet(
            state = pState,
            onSelectZoom = { playerSession.setZoomMode(it) },
            onSelectSource = { playerSession.selectMediaSource(it); activeSheet = PlayerSheetType.None },
            onDismiss = { activeSheet = PlayerSheetType.None },
        )
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerQualitySheet(
    current: PlaybackQuality,
    onSelect: (PlaybackQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Surface) {
        LazyColumn(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text("画质与服务器转码（换新片自动恢复默认）", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary)
                Spacer(Modifier.height(10.dp))
            }
            items(PlaybackQuality.All) { q ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(q) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(q.label, color = if (q == current) LocalOsmTheme.current.accent else OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                    if (q == current) Icon(Icons.Rounded.Check, contentDescription = null, tint = LocalOsmTheme.current.accent)
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerTracksSheet(
    state: PlayerUiState,
    onSelectAudio: (Int, Boolean) -> Unit,
    onClearAudioLock: () -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onAdjustOffset: (Int) -> Unit,
    onSubtitleSize: (Int) -> Unit,
    onToggleLibass: (Boolean) -> Unit,
    onToggleAiTranslate: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val accent = LocalOsmTheme.current.accent
    var lockAudioForSeason by remember { mutableStateOf(state.lockedSeasonAudioOrdinal != null) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Surface) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("音轨", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                    if (state.lockedSeasonAudioOrdinal != null) {
                        TextButton(onClick = onClearAudioLock) { Text("解除分季锁定") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = lockAudioForSeason, onCheckedChange = { lockAudioForSeason = it })
                    Text("按当前分季锁定第 N 音轨序号", style = MaterialTheme.typography.bodySmall, color = OsmTokens.TextSecondary)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.audioStreams, key = { it.index }) { stream ->
                        FilterChip(
                            selected = state.selectedAudioIndex == stream.index,
                            onClick = { onSelectAudio(stream.index, lockAudioForSeason) },
                            label = { Text(stream.formattedLabel) },
                        )
                    }
                }
            }
            item {
                Text("字幕轨道", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = state.selectedSubtitleIndex == null,
                            onClick = { onSelectSubtitle(null) },
                            label = { Text("关闭") },
                        )
                    }
                    items(state.subtitleStreams, key = { it.index }) { stream ->
                        FilterChip(
                            selected = state.selectedSubtitleIndex == stream.index,
                            onClick = { onSelectSubtitle(stream.index) },
                            label = { Text(stream.formattedLabel) },
                        )
                    }
                }
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("libass 特效字幕渲染", color = OsmTokens.TextPrimary)
                        Text("按 ASS/SSA 原始字体与特效渲染（含思源黑体兜底）", style = MaterialTheme.typography.labelSmall, color = OsmTokens.TextSecondary)
                    }
                    Switch(checked = state.libassEnabled, onCheckedChange = onToggleLibass)
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("OSM AI 实时字幕翻译", color = OsmTokens.TextPrimary)
                        Text("由服务器提取并实时推送中文字幕", style = MaterialTheme.typography.labelSmall, color = OsmTokens.TextSecondary)
                    }
                    Switch(checked = state.aiTranslationEnabled, onCheckedChange = onToggleAiTranslate)
                }
            }
            item {
                Text("字幕时间偏移：${"%.1f".format(state.subtitleOffsetMs / 1000.0)} 秒", color = OsmTokens.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onAdjustOffset(-500) }) { Text("-0.5s") }
                    OutlinedButton(onClick = { onAdjustOffset(-100) }) { Text("-0.1s") }
                    OutlinedButton(onClick = { onAdjustOffset(-state.subtitleOffsetMs) }) { Text("归零") }
                    OutlinedButton(onClick = { onAdjustOffset(100) }) { Text("+0.1s") }
                    OutlinedButton(onClick = { onAdjustOffset(500) }) { Text("+0.5s") }
                }
            }
            item {
                Text("字幕字号：${state.subtitleSizePercent}%", color = OsmTokens.TextPrimary)
                Slider(
                    value = state.subtitleSizePercent.toFloat(),
                    onValueChange = { onSubtitleSize(it.toInt()) },
                    valueRange = 50f..200f,
                )
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerDanmakuSheet(
    enabled: Boolean,
    settings: DanmakuSettings,
    onToggle: (Boolean) -> Unit,
    onChangeSettings: (DanmakuSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Surface) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("开启弹幕（与服务端同步）", color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = onToggle)
            }
            Text("字号：${settings.fontSizeSp.toInt()}sp", color = OsmTokens.TextSecondary)
            Slider(value = settings.fontSizeSp, onValueChange = { onChangeSettings(settings.copy(fontSizeSp = it)) }, valueRange = 12f..32f)
            Text("透明度：${(settings.opacity * 100).toInt()}%", color = OsmTokens.TextSecondary)
            Slider(value = settings.opacity, onValueChange = { onChangeSettings(settings.copy(opacity = it)) }, valueRange = 0.2f..1.0f)
            Text("显示区域：${(settings.displayAreaFraction * 100).toInt()}%", color = OsmTokens.TextSecondary)
            Slider(value = settings.displayAreaFraction, onValueChange = { onChangeSettings(settings.copy(displayAreaFraction = it)) }, valueRange = 0.25f..1.0f)
            Text("弹幕速度：${"%.1f".format(settings.speedMultiplier)}×", color = OsmTokens.TextSecondary)
            Slider(value = settings.speedMultiplier, onValueChange = { onChangeSettings(settings.copy(speedMultiplier = it)) }, valueRange = 0.5f..2.0f)
            Text("密度等级：${settings.densityLevel} / 5", color = OsmTokens.TextSecondary)
            Slider(value = settings.densityLevel.toFloat(), onValueChange = { onChangeSettings(settings.copy(densityLevel = it.toInt())) }, valueRange = 1f..5f, steps = 3)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerVersionsAndZoomSheet(
    state: PlayerUiState,
    onSelectZoom: (VideoZoomMode) -> Unit,
    onSelectSource: (MediaSource) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Surface) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("画面缩放与黑边裁切", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VideoZoomMode.entries.forEach { mode ->
                    FilterChip(selected = state.zoomMode == mode, onClick = { onSelectZoom(mode) }, label = { Text(mode.label) })
                }
            }
            if (state.mediaSources.isNotEmpty()) {
                Text("片源版本 / 蓝光原盘播放列表", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary)
                state.mediaSources.forEach { src ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onSelectSource(src) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val title = buildString {
                            if (src.isBlurayIso) append("[蓝光 ISO] ")
                            append(src.name ?: src.container?.uppercase() ?: src.id)
                            if (src.blurayPlaylist != null) append(" (MPLS #${src.blurayPlaylist})")
                        }
                        Text(title, color = if (src.id == state.activeSource?.id) LocalOsmTheme.current.accent else OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                        if (src.id == state.activeSource?.id) Icon(Icons.Rounded.Check, contentDescription = null, tint = LocalOsmTheme.current.accent)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%02d:%02d", m, s)
}
