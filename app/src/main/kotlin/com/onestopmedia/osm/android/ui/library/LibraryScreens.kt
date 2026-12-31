package com.onestopmedia.osm.android.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.LibraryFacets
import com.onestopmedia.osm.core.model.LibraryFilter
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.launch

@Composable
fun LibraryHubScreen(
    appState: OsmAppState,
    onOpenLibrary: (MediaItem) -> Unit,
    onOpenLibraryGroup: (MediaItem) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenPhotos: (MediaItem) -> Unit,
    onOpenMusic: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val feed by appState.homeFeed.state.collectAsState()
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val gridCells = remember(config.screenWidthDp) {
        if (config.screenWidthDp >= 600) GridCells.Adaptive(minSize = 180.dp) else GridCells.Fixed(2)
    }

    LaunchedEffect(session.id, ui.homeRefreshRevision) {
        appState.homeFeed.syncForScreen(session, ui.homeRefreshRevision)
    }

    val librariesSection = feed.libraries
    val views = librariesSection.items
    val photoCounts = feed.photoCounts

    fun openLibraryTarget(lib: MediaItem) {
        val ct = lib.collectionType?.lowercase().orEmpty()
        when {
            lib.isLibraryGroup -> onOpenLibraryGroup(lib)
            ct == "music" -> onOpenMusic(lib)
            ct == "photos" -> onOpenPhotos(lib)
            else -> onOpenLibrary(lib)
        }
    }

    LazyVerticalGrid(
        columns = gridCells,
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "媒体库",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { scope.launch { appState.homeFeed.loadLibraries(session) } }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新媒体库", tint = OsmTokens.TextSecondary)
                }
            }
        }
        item(key = "favorites", span = { GridItemSpan(maxLineSpan) }, contentType = "favorites") {
            OsmGlassSurface(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenFavorites),
                cornerRadius = 18.dp,
                tint = OsmTokens.Crimson,
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Favorite, contentDescription = null, tint = OsmTokens.Crimson)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("我的收藏", color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold)
                        Text("电影、剧集、音乐与单集收藏汇总", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                }
            }
        }
        if (librariesSection.isLoadingFirst) {
            items(4, contentType = { "placeholder" }) {
                OsmGlassSurface(
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                    cornerRadius = 18.dp,
                ) {}
            }
        } else if (views.isEmpty() && librariesSection.error != null) {
            item(key = "error", span = { GridItemSpan(maxLineSpan) }, contentType = "error") {
                OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(librariesSection.error, color = OsmTokens.Crimson, style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { scope.launch { appState.homeFeed.loadLibraries(session) } }) { Text("重试") }
                    }
                }
            }
        } else {
            items(views, key = { it.id }, contentType = { "library_card" }) { lib ->
                val coverUrl = remember(lib.id, lib.resolvedPrimaryImageTag, session.resolvedEndpoint, session.accessToken) {
                    PlaybackAddressResolver.itemImageUrl(
                        lib,
                        session.resolvedEndpoint,
                        session.accessToken,
                        imageType = "Primary",
                        maxWidth = 640,
                    )
                }
                OsmLibraryCard(
                    library = lib,
                    imageUrl = coverUrl,
                    scope = session.scope,
                    onClick = { openLibraryTarget(lib) },
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    showItemCountBadge = true,
                    countOverride = photoCounts[lib.id],
                    maxSizePx = 640,
                )
            }
        }
    }
}

@Composable
fun LibraryGroupScreen(
    appState: OsmAppState,
    groupId: String,
    groupTitle: String,
    onBack: () -> Unit,
    onOpenLibrary: (MediaItem) -> Unit,
    onOpenLibraryGroup: (MediaItem) -> Unit,
    onOpenPhotos: (MediaItem) -> Unit,
    onOpenMusic: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val feed by appState.homeFeed.state.collectAsState()
    val config = LocalConfiguration.current
    val gridCells = remember(config.screenWidthDp) {
        if (config.screenWidthDp >= 600) GridCells.Adaptive(minSize = 180.dp) else GridCells.Fixed(2)
    }

    var children by remember(groupId) { mutableStateOf<List<MediaItem>>(emptyList()) }
    var loading by remember(groupId) { mutableStateOf(true) }

    LaunchedEffect(groupId, session.id, ui.homeRefreshRevision) {
        loading = children.isEmpty()
        val fetched = runCatching {
            session.api.fetchLibraryItems(
                parentId = groupId,
                sortBy = "SortName",
                sortOrder = "Ascending",
                limit = 100,
                recursive = false,
            ).items
        }.getOrNull()
        if (fetched != null) {
            children = fetched
        }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
            }
            Text(
                groupTitle,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = OsmTokens.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading && children.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = LocalOsmTheme.current.accent)
            }
        } else {
            LazyVerticalGrid(
                columns = gridCells,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(children, key = { it.id }, contentType = { "library_card" }) { child ->
                    val coverUrl = remember(child.id, child.resolvedPrimaryImageTag, session.resolvedEndpoint, session.accessToken) {
                        PlaybackAddressResolver.itemImageUrl(
                            child,
                            session.resolvedEndpoint,
                            session.accessToken,
                            imageType = "Primary",
                            maxWidth = 640,
                        )
                    }
                    OsmLibraryCard(
                        library = child,
                        imageUrl = coverUrl,
                        scope = session.scope,
                        onClick = {
                            val ct = child.collectionType?.lowercase().orEmpty()
                            when {
                                child.isLibraryGroup -> onOpenLibraryGroup(child)
                                ct == "music" -> onOpenMusic(child)
                                ct == "photos" -> onOpenPhotos(child)
                                else -> onOpenLibrary(child)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 18.dp,
                        showItemCountBadge = true,
                        countOverride = feed.photoCounts[child.id],
                        maxSizePx = 640,
                    )
                }
            }
        }
    }
}

private enum class LibraryBrowseTab(val label: String) {
    All("全部"),
    Folders("文件夹"),
    Collections("合集"),
}

@Composable
fun LibraryBrowserScreen(
    appState: OsmAppState,
    libraryId: String?,
    libraryTitle: String,
    favoritesOnly: Boolean = false,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(LibraryBrowseTab.All) }
    var currentFolderId by remember { mutableStateOf<String?>(null) }
    val folderStack = remember { mutableStateListOf<Pair<String?, String>>() }
    val savedSort = remember(libraryId, session.scope) {
        appState.prefsStore.librarySort(session.scope, libraryId ?: "favorites")
    }
    var sortBy by remember { mutableStateOf(savedSort.first) }
    var sortOrder by remember { mutableStateOf(savedSort.second) }
    var filter by remember { mutableStateOf(LibraryFilter()) }
    var facets by remember { mutableStateOf(LibraryFacets()) }
    var showFilterSheet by remember { mutableStateOf(false) }

    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var totalCount by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }

    suspend fun loadPage(startIndex: Int, reset: Boolean) {
        if (reset) loading = true else loadingMore = true
        runCatching {
            val page = when {
                favoritesOnly -> session.api.fetchFavoriteItems(startIndex, 40)
                tab == LibraryBrowseTab.Folders && !libraryId.isNullOrBlank() ->
                    session.api.fetchLibraryFolders(libraryId, currentFolderId, sortBy, sortOrder, startIndex, 60)
                tab == LibraryBrowseTab.Collections && !libraryId.isNullOrBlank() ->
                    session.api.fetchCollections(libraryId, startIndex, 60)
                else -> session.api.fetchLibraryItems(
                    parentId = libraryId,
                    sortBy = sortBy,
                    sortOrder = sortOrder,
                    filter = filter,
                    startIndex = startIndex,
                    limit = 40,
                )
            }
            totalCount = page.totalRecordCount
            items = if (reset) page.items else (items + page.items).distinctBy { it.id }
        }
        loading = false
        loadingMore = false
    }

    LaunchedEffect(libraryId, tab, currentFolderId, sortBy, sortOrder, filter, ui.userStateRevision) {
        loadPage(0, reset = true)
    }

    LaunchedEffect(libraryId) {
        if (!libraryId.isNullOrBlank() && !favoritesOnly) {
            val f = runCatching { session.api.fetchLibraryFacets(libraryId) }.getOrDefault(LibraryFacets())
            val years = f.years.ifEmpty {
                runCatching { session.api.fetchLibraryYears(libraryId) }.getOrDefault(emptyList())
            }
            facets = f.copy(years = years)
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (folderStack.isNotEmpty()) {
                        currentFolderId = folderStack.removeAt(folderStack.lastIndex).first
                    } else {
                        onBack()
                    }
                },
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    folderStack.lastOrNull()?.second ?: libraryTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text("共 $totalCount 项", style = MaterialTheme.typography.labelSmall, color = OsmTokens.TextSecondary)
            }
            if (!favoritesOnly) {
                IconButton(onClick = { showFilterSheet = true }) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = "筛选与排序",
                        tint = if (filter.isActive) accent else OsmTokens.TextSecondary,
                    )
                }
                if (session.user.isAdministrator && !libraryId.isNullOrBlank()) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                runCatching { session.api.scanLibrary(libraryId) }
                                    .onSuccess { appState.showNotice("已触发媒体库扫描") }
                                    .onFailure { appState.showNotice(it.message ?: "扫描失败") }
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "扫描媒体库", tint = OsmTokens.TextSecondary)
                    }
                }
            }
        }

        if (!favoritesOnly && !libraryId.isNullOrBlank()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(LibraryBrowseTab.entries) { candidate ->
                    FilterChip(
                        selected = tab == candidate,
                        onClick = {
                            tab = candidate
                            currentFolderId = null
                            folderStack.clear()
                        },
                        label = { Text(candidate.label) },
                    )
                }
            }
        }

        if (!favoritesOnly && filter.isActive) {
            val activeChips = buildList<Pair<String, () -> Unit>> {
                if (filter.status.isNotBlank()) {
                    val label = when (filter.status) {
                        "IsUnplayed" -> "未看"
                        "IsPlayed" -> "已看"
                        "IsFavorite" -> "收藏"
                        else -> filter.status
                    }
                    add("状态：$label" to { filter = filter.copy(status = "") })
                }
                filter.genres.forEach { g ->
                    add(g to { filter = filter.copy(genres = filter.genres - g) })
                }
                filter.years.forEach { y ->
                    add("${y}年" to { filter = filter.copy(years = filter.years - y) })
                }
                filter.tags.forEach { t ->
                    add("#$t" to { filter = filter.copy(tags = filter.tags - t) })
                }
                filter.networks.forEach { n ->
                    add("平台：$n" to { filter = filter.copy(networks = filter.networks - n) })
                }
                (filter.studios + filter.companies).distinct().forEach { s ->
                    add(s to { filter = filter.copy(studios = filter.studios - s, companies = filter.companies - s) })
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(activeChips, key = { it.first }) { (label, onRemove) ->
                    InputChip(
                        selected = true,
                        onClick = onRemove,
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        trailingIcon = {
                            Icon(Icons.Rounded.Close, contentDescription = "移除筛选", modifier = Modifier.size(14.dp))
                        },
                    )
                }
                item(key = "clear_all_filters") {
                    AssistChip(
                        onClick = { filter = LibraryFilter() },
                        label = { Text("清空筛选", style = MaterialTheme.typography.labelSmall, color = accent) },
                    )
                }
            }
        }

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = accent)
            }
        } else if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无内容", color = OsmTokens.TextSecondary)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 128.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.id }) { idx, item ->
                    if (idx >= items.lastIndex - 6 && items.size < totalCount && !loadingMore) {
                        LaunchedEffect(items.size) { loadPage(items.size, reset = false) }
                    }
                    val poster = PlaybackAddressResolver.itemImageUrl(
                        item,
                        session.resolvedEndpoint,
                        session.accessToken,
                        maxWidth = 380,
                    )
                    OsmPosterCard(
                        item = item,
                        imageUrl = poster,
                        scope = session.scope,
                        width = 124.dp,
                        onClick = {
                            if (tab == LibraryBrowseTab.Folders && item.isFolder) {
                                folderStack.add(currentFolderId to item.name)
                                currentFolderId = item.id
                            } else {
                                onOpenItem(item)
                            }
                        },
                    )
                }
            }
        }
    }

    if (showFilterSheet) {
        LibraryFilterSheet(
            facets = facets,
            filter = filter,
            sortBy = sortBy,
            sortOrder = sortOrder,
            onApply = { newFilter, newSortBy, newSortOrder ->
                filter = newFilter
                sortBy = newSortBy
                sortOrder = newSortOrder
                appState.prefsStore.setLibrarySort(session.scope, libraryId ?: "favorites", newSortBy, newSortOrder)
                showFilterSheet = false
            },
            onDismiss = { showFilterSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryFilterSheet(
    facets: LibraryFacets,
    filter: LibraryFilter,
    sortBy: String,
    sortOrder: String,
    onApply: (LibraryFilter, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var status by remember { mutableStateOf(filter.status) }
    var genres by remember { mutableStateOf(filter.genres) }
    var years by remember { mutableStateOf(filter.years) }
    var tags by remember { mutableStateOf(filter.tags) }
    var networks by remember { mutableStateOf(filter.networks) }
    var studios by remember { mutableStateOf((filter.studios + filter.companies).toSet()) }
    var selSortBy by remember { mutableStateOf(sortBy) }
    var selSortOrder by remember { mutableStateOf(sortOrder) }
    var facetSearch by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Surface) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("筛选与排序", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        status = ""
                        genres = emptySet()
                        years = emptySet()
                        tags = emptySet()
                        networks = emptySet()
                        studios = emptySet()
                        facetSearch = ""
                    }) { Text("重置") }
                }
            }
            item {
                Text("排序方式", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val options = listOf(
                        "DateCreated" to "最新入库",
                        "PremiereDate" to "发行日期",
                        "DoubanRating" to "豆瓣评分",
                        "IMDbRating" to "IMDb评分",
                        "TmdbRating" to "TMDb评分",
                        "CriticRating" to "烂番茄",
                        "CommunityRating" to "综合评分",
                        "SortName" to "名称",
                        "Random" to "随机",
                    )
                    items(options) { (key, label) ->
                        FilterChip(selected = selSortBy == key, onClick = { selSortBy = key }, label = { Text(label) })
                    }
                    if (selSortBy != "Random") {
                        item {
                            FilterChip(
                                selected = selSortOrder == "Ascending",
                                onClick = { selSortOrder = if (selSortOrder == "Ascending") "Descending" else "Ascending" },
                                label = { Text(if (selSortOrder == "Ascending") "升序 ↑" else "降序 ↓") },
                            )
                        }
                    }
                }
            }
            item {
                Text("观看状态", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("" to "全部", "IsUnplayed" to "未看", "IsPlayed" to "已看", "IsFavorite" to "收藏").forEach { (k, l) ->
                        FilterChip(selected = status == k, onClick = { status = k }, label = { Text(l) })
                    }
                }
            }
            val companyOrPlatformOptions = facets.resolvedStudios.filterNot { it in facets.networks }
            if (facets.tags.size > 10 || companyOrPlatformOptions.size > 10 || facets.genres.size > 10) {
                item {
                    OutlinedTextField(
                        value = facetSearch,
                        onValueChange = { facetSearch = it },
                        placeholder = { Text("快速检索类型 / 关键词 / 公司 / 平台…", style = MaterialTheme.typography.bodySmall) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = if (facetSearch.isNotBlank()) {
                            {
                                IconButton(onClick = { facetSearch = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "清除", modifier = Modifier.size(16.dp))
                                }
                            }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    )
                }
            }
            val query = facetSearch.trim()
            val filteredGenres = if (query.isBlank()) facets.genres else facets.genres.filter { it.contains(query, ignoreCase = true) }
            if (filteredGenres.isNotEmpty()) {
                item {
                    FacetChipRow("类型", filteredGenres, genres) { genres = it }
                }
            }
            val filteredYears = if (query.isBlank()) facets.years else facets.years.filter { it.contains(query, ignoreCase = true) }
            if (filteredYears.isNotEmpty()) {
                item {
                    FacetChipRow("年份", filteredYears, years) { years = it }
                }
            }
            val filteredTags = if (query.isBlank()) facets.tags else facets.tags.filter { it.contains(query, ignoreCase = true) }
            if (filteredTags.isNotEmpty()) {
                item {
                    FacetChipRow("关键词", filteredTags, tags) { tags = it }
                }
            }
            val filteredNetworks = if (query.isBlank()) facets.networks else facets.networks.filter { it.contains(query, ignoreCase = true) }
            if (filteredNetworks.isNotEmpty()) {
                item {
                    FacetChipRow("播出平台", filteredNetworks, networks) { networks = it }
                }
            }
            val filteredStudios = if (query.isBlank()) companyOrPlatformOptions else companyOrPlatformOptions.filter { it.contains(query, ignoreCase = true) }
            if (filteredStudios.isNotEmpty()) {
                item {
                    FacetChipRow(
                        title = if (facets.networks.isEmpty()) "公司 / 平台" else "出品公司",
                        options = filteredStudios,
                        selected = studios,
                    ) { studios = it }
                }
            }
            item {
                Button(
                    onClick = {
                        onApply(
                            LibraryFilter(
                                status = status,
                                genres = genres,
                                years = years,
                                tags = tags,
                                networks = networks,
                                studios = studios,
                            ),
                            selSortBy,
                            selSortOrder,
                        )
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("应用筛选", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FacetChipRow(
    title: String,
    options: List<String>,
    selected: Set<String>,
    onChange: (Set<String>) -> Unit,
) {
    var expanded by remember(title) { mutableStateOf(false) }
    val ordered = remember(options, selected) {
        val sel = options.filter { it in selected }
        val rest = options.filterNot { it in selected }
        sel + rest
    }
    val canExpand = ordered.size > 14
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (selected.isEmpty()) "$title（${options.size}）" else "$title（已选 ${selected.size}）",
                style = MaterialTheme.typography.labelLarge,
                color = OsmTokens.TextSecondary,
                modifier = Modifier.weight(1f),
            )
            if (canExpand) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(if (expanded) "收起" else "展开全部 (${ordered.size})", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (expanded) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ordered.forEach { opt ->
                    val isSel = opt in selected
                    FilterChip(
                        selected = isSel,
                        onClick = { onChange(if (isSel) selected - opt else selected + opt) },
                        label = { Text(opt) },
                    )
                }
            }
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ordered, key = { it }) { opt ->
                    val isSel = opt in selected
                    FilterChip(
                        selected = isSel,
                        onClick = { onChange(if (isSel) selected - opt else selected + opt) },
                        label = { Text(opt) },
                    )
                }
            }
        }
    }
}
