package com.onestopmedia.osm.android.ui.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
fun DiscoverScreen(
    appState: OsmAppState,
    onOpenLocalItem: (String) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var filter by remember { mutableStateOf(DiscoveryFilter()) }
    var options by remember { mutableStateOf(DiscoveryOptions()) }
    var items by remember { mutableStateOf<List<DiscoveryItem>>(emptyList()) }
    var currentPage by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var selectedItem by remember { mutableStateOf<DiscoveryItem?>(null) }

    LaunchedEffect(filter.kind) {
        options = runCatching { session.api.fetchDiscoveryOptions(filter.kind) }.getOrDefault(DiscoveryOptions())
    }

    LaunchedEffect(filter) {
        loading = true
        val page = runCatching { session.api.fetchDiscoveryPage(filter, 1) }.getOrDefault(DiscoveryPage())
        items = page.items
        currentPage = 1
        hasMore = page.hasMore
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "影视探索",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = OsmTokens.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            SingleChoiceSegmentedButtonRow {
                DiscoveryKind.entries.forEachIndexed { idx, kind ->
                    SegmentedButton(
                        selected = filter.kind == kind,
                        onClick = { filter = DiscoveryFilter(kind = kind) },
                        shape = SegmentedButtonDefaults.itemShape(idx, DiscoveryKind.entries.size),
                    ) { Text(kind.label) }
                }
            }
        }

        if (options.genres.isNotEmpty() || options.sorts.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(options.sorts, key = { "sort-${it.value}" }) { sort ->
                    FilterChip(
                        selected = filter.sort == sort.value,
                        onClick = { filter = filter.copy(sort = sort.value) },
                        label = { Text(sort.label) },
                    )
                }
                items(options.genres.take(12), key = { "genre-${it.value}" }) { genre ->
                    FilterChip(
                        selected = filter.genre == genre.value,
                        onClick = {
                            filter = filter.copy(genre = if (filter.genre == genre.value) "" else genre.value)
                        },
                        label = { Text(genre.label) },
                    )
                }
            }
        }

        if (!session.user.canDiscover) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("当前账号未开启影视探索与订阅权限，请联系管理员在 OSM 后台授权。", color = OsmTokens.TextSecondary)
            }
        } else if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = accent)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(112.dp),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 128.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.id }) { idx, discItem ->
                    if (idx >= items.lastIndex - 4 && hasMore) {
                        LaunchedEffect(currentPage) {
                            val next = runCatching { session.api.fetchDiscoveryPage(filter, currentPage + 1) }.getOrNull()
                            if (next != null) {
                                currentPage = next.page
                                hasMore = next.hasMore
                                items = (items + next.items).distinctBy { it.id }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.clickable {
                            if (discItem.inLibrary && !discItem.localItemId.isNullOrBlank()) {
                                onOpenLocalItem(discItem.localItemId!!)
                            } else {
                                selectedItem = discItem
                            }
                        },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(14.dp)),
                        ) {
                            val posterUrl = PlaybackAddressResolver.discoveryImageUrl(
                                rawPathOrUrl = discItem.posterUrl,
                                serverEndpoint = session.resolvedEndpoint,
                                size = "w342",
                            )
                            OsmRemoteImage(
                                url = posterUrl,
                                scope = session.scope,
                                contentDescription = discItem.title,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (discItem.inLibrary) {
                                Surface(
                                    color = accent,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                                ) {
                                    Text("已入库", color = OsmTokens.Canvas, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            } else if (discItem.subscribed) {
                                Surface(
                                    color = OsmTokens.Amber,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                                ) {
                                    Text("已订阅", color = OsmTokens.Canvas, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(discItem.title, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(discItem.year, discItem.rating?.let { "★ %.1f".format(it) }).joinToString(" · "),
                            color = OsmTokens.TextSecondary,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }

    selectedItem?.let { disc ->
        DiscoveryDetailAndResourcesSheet(
            appState = appState,
            item = disc,
            onDismiss = { selectedItem = null },
            onSubscribed = {
                items = items.map { if (it.id == disc.id) it.copy(subscribed = true) else it }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoveryDetailAndResourcesSheet(
    appState: OsmAppState,
    item: DiscoveryItem,
    onDismiss: () -> Unit,
    onSubscribed: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var seriesInfo by remember { mutableStateOf<DiscoverySeries?>(null) }
    var selectedSeason by remember { mutableStateOf<DiscoverySeason?>(null) }
    var resourceSource by remember { mutableStateOf(ResourceSource.SharedPool) }
    var resources by remember { mutableStateOf<List<CloudResource>>(emptyList()) }
    var loadingResources by remember { mutableStateOf(false) }
    var acquireMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(item.id) {
        if (item.discoveryKind == DiscoveryKind.Series) {
            seriesInfo = runCatching { session.api.fetchDiscoverySeries(item.tmdbId) }.getOrNull()
            selectedSeason = seriesInfo?.seasons?.firstOrNull()
        }
    }

    LaunchedEffect(item.id, resourceSource, selectedSeason?.seasonNumber) {
        loadingResources = true
        resources = runCatching {
            session.api.fetchCloudResources(resourceSource, item, selectedSeason?.seasonNumber)
        }.getOrDefault(emptyList())
        loadingResources = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Surface) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item {
                val detailPosterUrl = PlaybackAddressResolver.discoveryImageUrl(
                    rawPathOrUrl = selectedSeason?.resolvedPosterUrl ?: item.posterUrl ?: seriesInfo?.resolvedPosterUrl,
                    serverEndpoint = session.resolvedEndpoint,
                    size = "w342",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (detailPosterUrl != null) {
                        OsmRemoteImage(
                            url = detailPosterUrl,
                            scope = session.scope,
                            contentDescription = item.title,
                            modifier = Modifier
                                .size(width = 84.dp, height = 126.dp)
                                .clip(RoundedCornerShape(12.dp)),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(item.title, style = MaterialTheme.typography.titleLarge, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold)
                        val meta = listOfNotNull(
                            item.discoveryKind.label,
                            item.year,
                            item.rating?.let { "★ %.1f".format(it) },
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(meta, style = MaterialTheme.typography.labelMedium, color = OsmTokens.TextSecondary)
                        }
                        val overviewText = item.overview?.takeIf { it.isNotBlank() }
                            ?: seriesInfo?.overview?.takeIf { it.isNotBlank() }
                        if (overviewText != null) {
                            Text(
                                overviewText,
                                style = MaterialTheme.typography.bodySmall,
                                color = OsmTokens.TextSecondary,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (!seriesInfo?.seasons.isNullOrEmpty()) {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seriesInfo!!.seasons, key = { it.seasonNumber }) { s ->
                            FilterChip(
                                selected = selectedSeason?.seasonNumber == s.seasonNumber,
                                onClick = { selectedSeason = s },
                                label = { Text("第 ${s.seasonNumber} 季") },
                            )
                        }
                    }
                }
            }
            item {
                Button(
                    onClick = {
                        scope.launch {
                            runCatching { session.api.subscribe(item, selectedSeason) }
                                .onSuccess {
                                    onSubscribed()
                                    appState.showNotice("已添加订阅：${item.title}")
                                }
                                .onFailure { appState.showNotice(it.message ?: "订阅失败") }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Rounded.NotificationsActive, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("一键订阅自动洗版入库", fontWeight = FontWeight.Bold)
                }
            }
            item {
                Text("云盘 / 共享池 / PT 资源转存", style = MaterialTheme.typography.titleSmall, color = OsmTokens.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ResourceSource.entries.forEach { src ->
                        FilterChip(
                            selected = resourceSource == src,
                            onClick = { resourceSource = src },
                            label = { Text(src.label) },
                        )
                    }
                }
            }
            if (!acquireMessage.isNullOrBlank()) {
                item { Text(acquireMessage!!, color = accent, style = MaterialTheme.typography.bodySmall) }
            }
            if (loadingResources) {
                item { Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent) } }
            } else if (resources.isEmpty()) {
                item { Text("当前来源暂未搜到可用资源", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.bodySmall) }
            } else {
                items(resources.take(20), key = { it.id }) { res ->
                    OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(res.title, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val meta = listOfNotNull(
                                    res.resolution.takeIf { it.isNotBlank() },
                                    res.sizeText.takeIf { it.isNotBlank() },
                                    if (res.seeders > 0) "做种 ${res.seeders}" else null,
                                ).joinToString(" · ")
                                if (meta.isNotBlank()) Text(meta, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        acquireMessage = "正在提交转存…"
                                        runCatching {
                                            val acq = session.api.acquireCloudResource(res, item, selectedSeason?.seasonNumber)
                                            acquireMessage = "已开始转存（任务 #${acq.runId}）"
                                            if (acq.runId > 0) {
                                                repeat(15) {
                                                    delay(2_500L)
                                                    val st = session.api.fetchAcquireStatus(acq.runId)
                                                    if (st.finished || st.failed) {
                                                        acquireMessage = if (st.failed) "转存失败：${st.message.orEmpty()}" else "转存完成，入库 ${st.ingestedCount} 项"
                                                        appState.bumpHomeRefresh()
                                                        return@repeat
                                                    }
                                                }
                                            }
                                        }.onFailure { acquireMessage = it.message ?: "转存失败" }
                                    }
                                },
                            ) { Text("转存") }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalSearchSheet(
    appState: OsmAppState,
    onDismiss: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var history by remember(session.scope) { mutableStateOf(appState.prefsStore.searchHistory(session.scope)) }
    var localResults by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var discoveryResults by remember { mutableStateOf<List<DiscoveryItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }

    fun executeSearch(term: String) {
        val clean = term.trim()
        if (clean.isEmpty()) return
        query = clean
        history = appState.prefsStore.recordSearch(session.scope, clean)
        scope.launch {
            searching = true
            localResults = runCatching {
                session.api.fetchLibraryItems(searchTerm = clean, limit = 30).items
            }.getOrDefault(emptyList())
            discoveryResults = if (session.user.canDiscover) {
                runCatching { session.api.searchDiscovery(clean) }.getOrDefault(emptyList())
            } else emptyList()
            searching = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 420.dp, max = 680.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索电影、剧集、演员、音乐或影视资源…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = { executeSearch(query) }) {
                        Icon(Icons.Rounded.Search, contentDescription = "搜索", tint = accent)
                    }
                },
            )

            if (history.isNotEmpty() && localResults.isEmpty() && discoveryResults.isEmpty() && !searching) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索历史（当前账号独立）", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        appState.prefsStore.clearSearchHistory(session.scope)
                        history = emptyList()
                    }) { Text("清空") }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(history) { item ->
                        AssistChip(onClick = { executeSearch(item) }, label = { Text(item) })
                    }
                }
            }

            if (searching) {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent)
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (localResults.isNotEmpty()) {
                        item { Text("本地媒体库 (${localResults.size})", style = MaterialTheme.typography.titleSmall, color = accent) }
                        items(localResults, key = { it.id }) { item ->
                            OsmGlassSurface(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    onDismiss()
                                    onOpenItem(item)
                                },
                                cornerRadius = 14.dp,
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val poster = PlaybackAddressResolver.itemImageUrl(item, session.resolvedEndpoint, session.accessToken, maxWidth = 180)
                                    OsmRemoteImage(url = poster, scope = session.scope, contentDescription = item.name, modifier = Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(8.dp)))
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.name, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            listOfNotNull(item.type, item.productionYear?.toString()).joinToString(" · "),
                                            color = OsmTokens.TextSecondary,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                                }
                            }
                        }
                    }
                    if (discoveryResults.isNotEmpty()) {
                        item { Text("影视探索 (${discoveryResults.size})", style = MaterialTheme.typography.titleSmall, color = OsmTokens.Sky) }
                        items(discoveryResults.take(15), key = { it.id }) { disc ->
                            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val discPoster = PlaybackAddressResolver.discoveryImageUrl(
                                        rawPathOrUrl = disc.posterUrl,
                                        serverEndpoint = session.resolvedEndpoint,
                                        size = "w185",
                                    )
                                    OsmRemoteImage(
                                        url = discPoster,
                                        scope = session.scope,
                                        contentDescription = disc.title,
                                        modifier = Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(8.dp)),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(disc.title, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            listOfNotNull(disc.discoveryKind.label, disc.year, if (disc.inLibrary) "已入库" else "可订阅").joinToString(" · "),
                                            color = OsmTokens.TextSecondary,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    TextButton(onClick = {
                                        scope.launch {
                                            runCatching { session.api.subscribe(disc) }
                                                .onSuccess { appState.showNotice("已订阅：${disc.title}") }
                                        }
                                    }) { Text("订阅") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
