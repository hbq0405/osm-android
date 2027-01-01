package com.onestopmedia.osm.android.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val TrackPillShape = RoundedCornerShape(999.dp)
private val DetailBackdropScrim = Brush.verticalGradient(
    listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent, OsmTokens.Canvas),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaDetailScreen(
    appState: OsmAppState,
    itemId: String,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onOpenPerson: (String) -> Unit,
    onOpenDiscovery: ((DiscoveryItem, String?) -> Unit)? = null,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var item by remember(itemId) { mutableStateOf<MediaItem?>(null) }
    var seasons by remember(itemId) { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedSeasonId by remember(itemId) { mutableStateOf<String?>(null) }
    var episodes by remember(itemId) { mutableStateOf<List<MediaItem>>(emptyList()) }
    var similar by remember(itemId) { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedSourceId by remember(itemId) { mutableStateOf<String?>(null) }
    var pickedAudioIndex by remember(itemId) { mutableStateOf<Int?>(null) }
    var pickedSubtitleSelection by remember(itemId) { mutableStateOf<SubtitleSelection?>(null) }
    var defaultAudioIndex by remember(itemId) { mutableStateOf<Int?>(null) }
    var defaultSubtitleSelection by remember(itemId) { mutableStateOf<SubtitleSelection?>(null) }
    var isAudioLocked by remember(itemId) { mutableStateOf(false) }
    var prefRefreshTick by remember(itemId) { mutableIntStateOf(0) }
    var loading by remember(itemId) { mutableStateOf(true) }
    var showRefreshDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showAdminMenu by remember { mutableStateOf(false) }

    LaunchedEffect(itemId, session.id, ui.userStateRevision) {
        if (item == null) loading = true
        val fetched = runCatching { session.api.fetchItemDetail(itemId) }.getOrNull()
        item = fetched
        if (fetched != null) {
            selectedSourceId = selectedSourceId?.takeIf { sid ->
                fetched.mediaSources?.any { it.id == sid } == true
            } ?: fetched.mediaSources?.firstOrNull()?.id

            coroutineScope {
                val seasonsJob: kotlinx.coroutines.Deferred<List<MediaItem>>? = if (fetched.type.equals("Series", ignoreCase = true)) {
                    async { runCatching { session.api.fetchSeasons(fetched.id) }.getOrDefault(emptyList()) }
                } else {
                    null
                }
                val similarJob = async { runCatching { session.api.fetchSimilarItems(fetched.id, 12) }.getOrDefault(emptyList()) }

                if (seasonsJob != null) {
                    val sList = seasonsJob.await()
                    seasons = sList
                    if (selectedSeasonId == null || sList.none { it.id == selectedSeasonId }) {
                        selectedSeasonId = sList.firstOrNull()?.id
                    }
                }
                similar = similarJob.await()
            }
        }
        loading = false
    }

    LaunchedEffect(item?.id, selectedSeasonId, ui.userStateRevision) {
        val current = item ?: return@LaunchedEffect
        val sid = selectedSeasonId ?: return@LaunchedEffect
        if (current.type.equals("Series", ignoreCase = true)) {
            episodes = runCatching { session.api.fetchEpisodes(current.id, sid).items }.getOrDefault(emptyList())
        }
    }

    val activeSourceForEffect = item?.let { d ->
        d.mediaSources?.firstOrNull { it.id == selectedSourceId } ?: d.mediaSources?.firstOrNull()
    }

    LaunchedEffect(activeSourceForEffect?.id, item?.id, ui.userStateRevision, ui.preferences, prefRefreshTick) {
        val detailItem = item ?: return@LaunchedEffect
        val src = activeSourceForEffect ?: return@LaunchedEffect
        val seasonKey = detailItem.seasonId ?: detailItem.seriesId
        val lockedOrdinal = seasonKey?.let { appState.prefsStore.seasonAudioLock(session.scope, it) }
        isAudioLocked = lockedOrdinal != null
        defaultAudioIndex = TrackPreselector.selectAudioStreamIndex(
            source = src,
            lockedAudioOrdinal = lockedOrdinal,
            audioLangPriority = ui.preferences?.playback?.effectiveAudioPriority.orEmpty(),
        )
        val titleId = detailItem.seriesId ?: detailItem.id
        val savedChoice = appState.prefsStore.subtitleChoice(session.scope, titleId)
        defaultSubtitleSelection = src.initialSubtitle(
            choice = savedChoice,
            subtitlePriority = ui.preferences?.playback?.effectiveSubtitlePriority.orEmpty(),
        )
    }

    if (loading || item == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator(color = accent)
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("无法加载媒体详情", color = OsmTokens.TextSecondary)
                TextButton(onClick = onBack) { Text("返回") }
            }
        }
        return
    }

    val detail = item!!
    val activeSource = detail.mediaSources?.firstOrNull { it.id == selectedSourceId } ?: detail.mediaSources?.firstOrNull()
    val effectiveAudioIndex = pickedAudioIndex ?: defaultAudioIndex
    val effectiveSubtitleSelection = pickedSubtitleSelection ?: defaultSubtitleSelection
    val isFav = detail.userData?.isFavorite == true
    val isPlayed = detail.userData?.played == true

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Backdrop Hero
        item {
            Box(modifier = Modifier.fillMaxWidth().height(280.dp)) {
                val backdrop = remember(detail.id, session.resolvedEndpoint, session.accessToken) {
                    PlaybackAddressResolver.itemImageUrl(
                        detail,
                        session.resolvedEndpoint,
                        session.accessToken,
                        imageType = "Backdrop",
                        maxWidth = 960,
                    ) ?: PlaybackAddressResolver.itemImageUrl(
                        detail,
                        session.resolvedEndpoint,
                        session.accessToken,
                        imageType = "Primary",
                        maxWidth = 720,
                    )
                }
                OsmRemoteImage(
                    url = backdrop,
                    scope = session.scope,
                    contentDescription = detail.name,
                    modifier = Modifier.fillMaxSize(),
                    maxSizePx = 960,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(DetailBackdropScrim),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    if (session.user.canRefreshMetadata || session.user.canDeleteMedia) {
                        Box {
                            IconButton(onClick = { showAdminMenu = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "管理操作", tint = Color.White)
                            }
                            DropdownMenu(expanded = showAdminMenu, onDismissRequest = { showAdminMenu = false }) {
                                if (session.user.canRefreshMetadata) {
                                    DropdownMenuItem(
                                        text = { Text("刷新元数据 / 重处理") },
                                        leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                        onClick = { showAdminMenu = false; showRefreshDialog = true },
                                    )
                                }
                                if (session.user.canDeleteMedia) {
                                    DropdownMenuItem(
                                        text = { Text("删除条目 / 当前版本", color = OsmTokens.Crimson) },
                                        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = OsmTokens.Crimson) },
                                        onClick = { showAdminMenu = false; showDeleteDialog = true },
                                    )
                                }
                            }
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val detailLogoUrl = remember(detail.id, detail.useLogoAsTitle, detail.imageTags, session.resolvedEndpoint, session.accessToken) {
                        PlaybackAddressResolver.detailTitleLogoUrl(
                            item = detail,
                            serverEndpoint = session.resolvedEndpoint,
                            accessToken = session.accessToken,
                            maxWidth = 720,
                        )
                    }
                    OsmTitleLogo(
                        logoUrl = detailLogoUrl,
                        title = detail.name,
                        scope = session.scope,
                        textStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        textColor = OsmTokens.TextPrimary,
                        maxLogoHeight = 56.dp,
                        maxLogoWidth = 260.dp,
                    )
                    val meta = buildList {
                        detail.productionYear?.let { add(it.toString()) }
                        detail.officialRating?.let { add(it) }
                        if (detail.durationSeconds > 60) add("${(detail.durationSeconds / 60).toInt()} 分钟")
                        detail.genres?.take(3)?.let { addAll(it) }
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = OsmTokens.TextSecondary)
                    }
                    if (detail.ratings.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            detail.ratings.forEach { OsmRatingChip(it) }
                        }
                    }
                }
            }
        }

        // Primary Actions (Play / Favorite / Played)
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val targetId = if (detail.type.equals("Series", ignoreCase = true)) {
                                runCatching { session.api.fetchPlaybackTarget(detail.id, selectedSeasonId)?.id }.getOrNull()
                                    ?: episodes.firstOrNull { it.isPlayable }?.id
                                    ?: detail.id
                            } else {
                                detail.id
                            }
                            appState.openVideoPlayer(
                                itemId = targetId,
                                preferredSourceId = activeSource?.id ?: selectedSourceId,
                                preselectedAudioIndex = effectiveAudioIndex,
                                preselectedSubtitleIndex = (effectiveSubtitleSelection as? SubtitleSelection.Stream)?.index,
                                preselectedSubtitleSelection = effectiveSubtitleSelection,
                            )
                        }
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (detail.resumePositionSeconds > 15) "继续播放" else "立即播放",
                        fontWeight = FontWeight.Bold,
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        scope.launch {
                            val next = !isFav
                            item = detail.copy(userData = (detail.userData ?: UserData()).copy(isFavorite = next))
                            runCatching { session.api.setFavorite(detail.id, next) }
                                .onSuccess { appState.bumpUserState() }
                                .onFailure { item = detail; appState.showNotice("收藏状态更新失败") }
                        }
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "收藏",
                        tint = if (isFav) OsmTokens.Crimson else OsmTokens.TextPrimary,
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        scope.launch {
                            val next = !isPlayed
                            item = detail.copy(userData = (detail.userData ?: UserData()).copy(played = next))
                            runCatching { session.api.setPlayed(detail.id, next) }
                                .onSuccess { appState.bumpUserState() }
                                .onFailure { item = detail; appState.showNotice("已看状态更新失败") }
                        }
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        if (isPlayed) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline,
                        contentDescription = "标记已看",
                        tint = if (isPlayed) accent else OsmTokens.TextPrimary,
                    )
                }
                val discoveryItem = remember(detail) { DiscoveryItem.fromMediaItem(detail) }
                if (session.user.hasDiscoveryAccess && discoveryItem != null && onOpenDiscovery != null) {
                    FilledTonalIconButton(
                        onClick = {
                            val poster = PlaybackAddressResolver.itemImageUrl(
                                item = detail,
                                serverEndpoint = session.resolvedEndpoint,
                                accessToken = session.accessToken,
                                maxWidth = 360,
                            )
                            onOpenDiscovery(discoveryItem, poster)
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Rounded.CloudDownload,
                            contentDescription = "订阅与找资源",
                            tint = OsmTokens.TextPrimary,
                        )
                    }
                }
            }
        }

        // Compact Version / Audio / Subtitle Dropdown Capsules (1:1 with osm-ios OSMTrackPreselection)
        if (!detail.mediaSources.isNullOrEmpty() && activeSource != null) {
            val sources = detail.mediaSources!!
            val audioStreams = activeSource.audioStreams
            val subtitleStreams = activeSource.subtitleStreams
            val translationPlan = activeSource.subtitleTranslation?.takeIf { it.key.isNotBlank() }
            val hasVersionMenu = sources.size > 1
            val hasAudioMenu = audioStreams.isNotEmpty()
            val hasSubtitleMenu = subtitleStreams.isNotEmpty() || translationPlan != null

            if (hasVersionMenu || hasAudioMenu || hasSubtitleMenu) {
                item(key = "track_preselection") {
                    var showVersionMenu by remember(activeSource.id) { mutableStateOf(false) }
                    var showAudioMenu by remember(activeSource.id) { mutableStateOf(false) }
                    var showSubtitleMenu by remember(activeSource.id) { mutableStateOf(false) }

                    val seasonKey = detail.seasonId ?: detail.seriesId
                    val titleId = detail.seriesId ?: detail.id

                    val versionLabel = remember(activeSource) {
                        val raw = activeSource.name?.takeIf { it.isNotBlank() }
                            ?: activeSource.container?.uppercase()
                            ?: activeSource.id
                        if (activeSource.isBlurayIso) "ISO · $raw" else raw
                    }
                    val audioLabel = audioStreams.firstOrNull { it.index == effectiveAudioIndex }?.formattedLabel ?: "自动"
                    val subtitleLabel = when (effectiveSubtitleSelection) {
                        SubtitleSelection.Off -> "关闭"
                        SubtitleSelection.Translation -> translationPlan?.displayLabel ?: "自动"
                        is SubtitleSelection.Stream -> subtitleStreams.firstOrNull { it.index == effectiveSubtitleSelection.index }?.formattedLabel ?: "自动"
                        null -> "自动"
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasVersionMenu) {
                            Box {
                                TrackDropdownCapsule(
                                    title = "版本",
                                    value = versionLabel,
                                    onClick = { showVersionMenu = true },
                                )
                                DropdownMenu(
                                    expanded = showVersionMenu,
                                    onDismissRequest = { showVersionMenu = false },
                                    containerColor = OsmTokens.SurfaceRaised,
                                ) {
                                    sources.forEach { src ->
                                        val srcName = src.name?.takeIf { it.isNotBlank() } ?: src.container?.uppercase() ?: src.id
                                        val label = if (src.isBlurayIso) "ISO · $srcName" else srcName
                                        val selected = src.id == activeSource.id
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    label,
                                                    color = if (selected) accent else OsmTokens.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                            trailingIcon = if (selected) {
                                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)) }
                                            } else null,
                                            onClick = {
                                                showVersionMenu = false
                                                if (src.id != activeSource.id) {
                                                    selectedSourceId = src.id
                                                    pickedAudioIndex = null
                                                    pickedSubtitleSelection = null
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (hasAudioMenu) {
                            Box {
                                TrackDropdownCapsule(
                                    title = "音轨",
                                    value = audioLabel,
                                    onClick = { showAudioMenu = true },
                                )
                                DropdownMenu(
                                    expanded = showAudioMenu,
                                    onDismissRequest = { showAudioMenu = false },
                                    containerColor = OsmTokens.SurfaceRaised,
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (isAudioLocked) "自动选择，解除本季锁定" else "自动选择",
                                                color = OsmTokens.TextPrimary,
                                            )
                                        },
                                        onClick = {
                                            showAudioMenu = false
                                            pickedAudioIndex = null
                                            if (!seasonKey.isNullOrBlank()) {
                                                appState.prefsStore.setSeasonAudioLock(session.scope, seasonKey, null)
                                            }
                                            prefRefreshTick++
                                        },
                                    )
                                    audioStreams.forEach { stream ->
                                        val selected = effectiveAudioIndex == stream.index
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stream.formattedLabel,
                                                    color = if (selected) accent else OsmTokens.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                            trailingIcon = if (selected) {
                                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)) }
                                            } else null,
                                            onClick = {
                                                showAudioMenu = false
                                                pickedAudioIndex = stream.index
                                                if (!seasonKey.isNullOrBlank()) {
                                                    val ordinal = TrackPreselector.audioOrdinalForIndex(activeSource, stream.index)
                                                    appState.prefsStore.setSeasonAudioLock(session.scope, seasonKey, ordinal)
                                                }
                                                prefRefreshTick++
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (hasSubtitleMenu) {
                            Box {
                                TrackDropdownCapsule(
                                    title = "字幕",
                                    value = subtitleLabel,
                                    onClick = { showSubtitleMenu = true },
                                )
                                DropdownMenu(
                                    expanded = showSubtitleMenu,
                                    onDismissRequest = { showSubtitleMenu = false },
                                    containerColor = OsmTokens.SurfaceRaised,
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("自动选择", color = OsmTokens.TextPrimary) },
                                        onClick = {
                                            showSubtitleMenu = false
                                            pickedSubtitleSelection = null
                                            appState.prefsStore.setSubtitleChoice(session.scope, titleId, null)
                                            prefRefreshTick++
                                        },
                                    )
                                    val isOff = effectiveSubtitleSelection == SubtitleSelection.Off
                                    DropdownMenuItem(
                                        text = {
                                            Text("关闭字幕", color = if (isOff) accent else OsmTokens.TextPrimary)
                                        },
                                        trailingIcon = if (isOff) {
                                            { Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)) }
                                        } else null,
                                        onClick = {
                                            showSubtitleMenu = false
                                            pickedSubtitleSelection = SubtitleSelection.Off
                                            appState.prefsStore.setSubtitleChoice(session.scope, titleId, SubtitleChoice.Off)
                                            prefRefreshTick++
                                        },
                                    )
                                    if (translationPlan != null) {
                                        val isTrans = effectiveSubtitleSelection == SubtitleSelection.Translation
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    translationPlan.displayLabel,
                                                    color = if (isTrans) accent else OsmTokens.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                            trailingIcon = if (isTrans) {
                                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)) }
                                            } else null,
                                            onClick = {
                                                showSubtitleMenu = false
                                                pickedSubtitleSelection = SubtitleSelection.Translation
                                                appState.prefsStore.setSubtitleChoice(session.scope, titleId, SubtitleChoice.Translation)
                                                prefRefreshTick++
                                            },
                                        )
                                    }
                                    subtitleStreams.forEach { stream ->
                                        val selected = effectiveSubtitleSelection == SubtitleSelection.Stream(stream.index)
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stream.formattedLabel,
                                                    color = if (selected) accent else OsmTokens.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                            trailingIcon = if (selected) {
                                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)) }
                                            } else null,
                                            onClick = {
                                                showSubtitleMenu = false
                                                pickedSubtitleSelection = SubtitleSelection.Stream(stream.index)
                                                appState.prefsStore.setSubtitleChoice(
                                                    session.scope,
                                                    titleId,
                                                    SubtitleChoice.Track(language = stream.language, label = stream.formattedLabel),
                                                )
                                                prefRefreshTick++
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Overview
        if (!detail.overview.isNullOrBlank()) {
            item {
                Text(
                    detail.overview!!,
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsmTokens.TextSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        // Seasons & Episodes
        if (seasons.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OsmSectionHeader(title = "选集", subtitle = "${episodes.size} 集")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(seasons, key = { it.id }) { season ->
                            FilterChip(
                                selected = selectedSeasonId == season.id,
                                onClick = { selectedSeasonId = season.id },
                                label = { Text(season.name) },
                            )
                        }
                    }
                }
            }
            items(episodes, key = { it.id }) { ep ->
                OsmGlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clickable {
                            if (ep.isPlayable) appState.openVideoPlayer(ep.id) else onOpenItem(ep)
                        },
                    cornerRadius = 16.dp,
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val thumb = PlaybackAddressResolver.itemImageUrl(ep, session.resolvedEndpoint, session.accessToken, maxWidth = 320)
                        OsmRemoteImage(
                            url = thumb,
                            scope = session.scope,
                            contentDescription = ep.name,
                            modifier = Modifier.width(116.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "${ep.episodeCodeLabel ?: ""} ${ep.name}".trim(),
                                color = OsmTokens.TextPrimary,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!ep.overview.isNullOrBlank()) {
                                Text(
                                    ep.overview!!,
                                    color = OsmTokens.TextSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (ep.userData?.played == true) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = "已看", tint = accent, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Cast & Crew
        if (!detail.people.isNullOrEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsmSectionHeader(title = "演职员表")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(detail.people!!.take(20), key = { it.id }) { person ->
                            Column(
                                modifier = Modifier
                                    .width(78.dp)
                                    .clickable(enabled = !person.rawId.isNullOrBlank()) {
                                        person.rawId?.let(onOpenPerson)
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                val avatar = person.rawId?.let {
                                    PlaybackAddressResolver.itemPrimaryImageUrlById(
                                        it,
                                        person.primaryImageTag,
                                        session.resolvedEndpoint,
                                        session.accessToken,
                                        200,
                                    )
                                }
                                OsmRemoteImage(
                                    url = avatar,
                                    scope = session.scope,
                                    contentDescription = person.name,
                                    placeholderIcon = Icons.Rounded.Person,
                                    modifier = Modifier.size(66.dp).clip(CircleShape),
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(person.name, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!person.role.isNullOrBlank()) {
                                    Text(person.role!!, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Similar Items
        if (similar.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsmSectionHeader(title = "相似推荐")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(similar, key = { it.id }) { sim ->
                            val poster = PlaybackAddressResolver.itemImageUrl(sim, session.resolvedEndpoint, session.accessToken, maxWidth = 360)
                            OsmPosterCard(item = sim, imageUrl = poster, scope = session.scope, onClick = { onOpenItem(sim) })
                        }
                    }
                }
            }
        }
    }

    if (showRefreshDialog) {
        AlertDialog(
            onDismissRequest = { showRefreshDialog = false },
            title = { Text("刷新元数据与图片") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MetadataRefreshAction.entries.forEach { action ->
                        TextButton(
                            onClick = {
                                showRefreshDialog = false
                                scope.launch {
                                    runCatching {
                                        val req = session.api.refreshMetadata(detail.id, action)
                                        appState.showNotice("已提交：${action.label}")
                                        if (req.runId > 0) {
                                            repeat(12) {
                                                delay(2_000L)
                                                val status = session.api.fetchRefreshStatus(detail.id, req.runId)
                                                if (status.finished || status.failed) {
                                                    appState.showNotice(if (status.failed) "刷新失败" else "元数据刷新完成")
                                                    appState.bumpUserState()
                                                    return@repeat
                                                }
                                            }
                                        }
                                    }.onFailure { appState.showNotice(it.message ?: "刷新请求失败") }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(action.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRefreshDialog = false }) { Text("关闭") } },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("确认删除") },
            text = { Text("确定要从服务器删除「${detail.name}」吗？该操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        scope.launch {
                            runCatching { session.api.deleteItem(detail.id) }
                                .onSuccess {
                                    appState.showNotice("已提交删除")
                                    appState.bumpHomeRefresh()
                                    onBack()
                                }
                                .onFailure { appState.showNotice(it.message ?: "删除失败") }
                        }
                    },
                ) { Text("删除", color = OsmTokens.Crimson) }
            },
            dismissButton = { TextButton(onClick = { showDeleteDialog = false }) { Text("取消") } },
        )
    }
}

@Composable
fun PersonDetailScreen(
    appState: OsmAppState,
    personId: String,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent

    var person by remember { mutableStateOf<MediaItem?>(null) }
    var works by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(personId) {
        loading = true
        person = runCatching { session.api.fetchPerson(personId) }.getOrNull()
        works = runCatching { session.api.fetchPersonItems(personId).items }.getOrDefault(emptyList())
        loading = false
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                }
                Text(person?.name ?: "演职员详情", style = MaterialTheme.typography.titleLarge, color = OsmTokens.TextPrimary)
            }
        }
        if (loading) {
            item { Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) } }
        } else {
            person?.let { p ->
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        val img = PlaybackAddressResolver.itemImageUrl(p, session.resolvedEndpoint, session.accessToken, maxWidth = 320)
                        OsmRemoteImage(
                            url = img,
                            scope = session.scope,
                            contentDescription = p.name,
                            placeholderIcon = Icons.Rounded.Person,
                            modifier = Modifier.size(92.dp).clip(CircleShape),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleLarge, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold)
                            if (!p.overview.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(p.overview!!, style = MaterialTheme.typography.bodySmall, color = OsmTokens.TextSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (works.isNotEmpty()) {
                item { OsmSectionHeader(title = "库内作品", subtitle = "${works.size} 部") }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(works, key = { it.id }) { work ->
                            val poster = PlaybackAddressResolver.itemImageUrl(work, session.resolvedEndpoint, session.accessToken, maxWidth = 360)
                            OsmPosterCard(item = work, imageUrl = poster, scope = session.scope, onClick = { onOpenItem(work) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackDropdownCapsule(
    title: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(TrackPillShape)
            .background(Color.White.copy(alpha = 0.08f), TrackPillShape)
            .border(0.8.dp, OsmTokens.Hairline, TrackPillShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "$title · $value",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = OsmTokens.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp),
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = OsmTokens.TextSecondary,
            modifier = Modifier.size(16.dp),
        )
    }
}
