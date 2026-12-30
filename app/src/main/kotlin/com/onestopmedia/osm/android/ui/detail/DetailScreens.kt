package com.onestopmedia.osm.android.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun MediaDetailScreen(
    appState: OsmAppState,
    itemId: String,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onOpenPerson: (String) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var item by remember { mutableStateOf<MediaItem?>(null) }
    var seasons by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedSeasonId by remember { mutableStateOf<String?>(null) }
    var episodes by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var similar by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedSourceId by remember { mutableStateOf<String?>(null) }
    var selectedAudioIndex by remember { mutableStateOf<Int?>(null) }
    var selectedSubtitleIndex by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(true) }
    var showRefreshDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showAdminMenu by remember { mutableStateOf(false) }

    LaunchedEffect(itemId, ui.userStateRevision) {
        loading = true
        val fetched = runCatching { session.api.fetchItemDetail(itemId) }.getOrNull()
        item = fetched
        if (fetched != null) {
            val firstSource = fetched.mediaSources?.firstOrNull()
            selectedSourceId = selectedSourceId ?: firstSource?.id
            if (firstSource != null) {
                val seasonKey = fetched.seasonId ?: fetched.seriesId
                val locked = seasonKey?.let { appState.prefsStore.seasonAudioLock(session.scope, it) }
                selectedAudioIndex = TrackPreselector.selectAudioStreamIndex(
                    firstSource,
                    locked,
                    ui.preferences?.playback?.effectiveAudioPriority.orEmpty(),
                )
                selectedSubtitleIndex = TrackPreselector.selectSubtitleStreamIndex(
                    firstSource,
                    ui.preferences?.playback?.effectiveSubtitlePriority.orEmpty(),
                )
            }
            if (fetched.type.equals("Series", ignoreCase = true)) {
                val sList = runCatching { session.api.fetchSeasons(fetched.id) }.getOrDefault(emptyList())
                seasons = sList
                val initialSeason = selectedSeasonId ?: sList.firstOrNull()?.id
                selectedSeasonId = initialSeason
                if (initialSeason != null) {
                    episodes = runCatching { session.api.fetchEpisodes(fetched.id, initialSeason).items }.getOrDefault(emptyList())
                }
            }
            similar = runCatching { session.api.fetchSimilarItems(fetched.id, 12) }.getOrDefault(emptyList())
        }
        loading = false
    }

    LaunchedEffect(selectedSeasonId) {
        val current = item ?: return@LaunchedEffect
        val sid = selectedSeasonId ?: return@LaunchedEffect
        if (current.type.equals("Series", ignoreCase = true)) {
            episodes = runCatching { session.api.fetchEpisodes(current.id, sid).items }.getOrDefault(emptyList())
        }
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
                val backdrop = PlaybackAddressResolver.itemImageUrl(
                    detail,
                    session.resolvedEndpoint,
                    session.accessToken,
                    imageType = "Backdrop",
                    maxWidth = 1080,
                )
                OsmRemoteImage(
                    url = backdrop,
                    scope = session.scope,
                    contentDescription = detail.name,
                    modifier = Modifier.fillMaxSize(),
                    maxSizePx = 1080,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent, OsmTokens.Canvas),
                            ),
                        ),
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
                    Text(
                        detail.name,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = OsmTokens.TextPrimary,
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                preferredSourceId = selectedSourceId,
                                preselectedAudioIndex = selectedAudioIndex,
                                preselectedSubtitleIndex = selectedSubtitleIndex,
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
            }
        }

        // Multi-version & Pre-play Track Selection
        if (!detail.mediaSources.isNullOrEmpty()) {
            item {
                OsmGlassSurface(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), cornerRadius = 18.dp) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (detail.mediaSources!!.size > 1) {
                            Text("版本切换", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(detail.mediaSources!!, key = { it.id }) { src ->
                                    FilterChip(
                                        selected = src.id == activeSource?.id,
                                        onClick = { selectedSourceId = src.id },
                                        label = {
                                            val label = src.name ?: src.container?.uppercase() ?: src.id
                                            Text(if (src.isBlurayIso) "ISO · $label" else label, maxLines = 1)
                                        },
                                    )
                                }
                            }
                        }
                        activeSource?.audioStreams?.takeIf { it.isNotEmpty() }?.let { audios ->
                            Text("音轨预选", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(audios, key = { it.index }) { stream ->
                                    FilterChip(
                                        selected = selectedAudioIndex == stream.index,
                                        onClick = { selectedAudioIndex = stream.index },
                                        label = { Text(stream.formattedLabel, maxLines = 1) },
                                    )
                                }
                            }
                        }
                        activeSource?.subtitleStreams?.takeIf { it.isNotEmpty() }?.let { subs ->
                            Text("字幕预选", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    FilterChip(
                                        selected = selectedSubtitleIndex == null,
                                        onClick = { selectedSubtitleIndex = null },
                                        label = { Text("关闭") },
                                    )
                                }
                                items(subs, key = { it.index }) { stream ->
                                    FilterChip(
                                        selected = selectedSubtitleIndex == stream.index,
                                        onClick = { selectedSubtitleIndex = stream.index },
                                        label = { Text(stream.formattedLabel, maxLines = 1) },
                                    )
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
