package com.onestopmedia.osm.android.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale

// ==================== Discover Hub Screen (1:1 with iOS DiscoverHubView + OSMDiscoveryBrowser) ====================

@Composable
fun DiscoverScreen(
    appState: OsmAppState,
    onOpenLocalItem: (String) -> Unit,
    onOpenDiscoveryTitle: (DiscoveryItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var filter by remember(session.id) { mutableStateOf(DiscoveryFilter()) }
    var optionsByKind by remember(session.id) { mutableStateOf<Map<DiscoveryKind, DiscoveryOptions>>(emptyMap()) }
    var optionsError by remember(session.id) { mutableStateOf<String?>(null) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    var items by remember(session.id) { mutableStateOf<List<DiscoveryItem>>(emptyList()) }
    var currentPage by remember(session.id) { mutableStateOf<DiscoveryPage?>(null) }
    var loadedFilter by remember(session.id) { mutableStateOf<DiscoveryFilter?>(null) }
    var isLoadingPage by remember(session.id) { mutableStateOf(false) }
    var errorMessage by remember(session.id) { mutableStateOf<String?>(null) }

    suspend fun loadOptionsFor(kind: DiscoveryKind) {
        if (optionsByKind[kind] != null) return
        optionsError = null
        try {
            val loaded = session.api.fetchDiscoveryOptions(kind)
            optionsByKind = optionsByKind + (kind to loaded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            optionsError = e.message ?: "筛选项加载失败"
        }
    }

    suspend fun loadNextPage(targetFilter: DiscoveryFilter, resetPage: Boolean) {
        if (isLoadingPage && !resetPage) return
        val nextNum = if (resetPage) 1 else (currentPage?.page ?: 0) + 1
        if (!resetPage && currentPage?.hasMore == false) return
        isLoadingPage = true
        errorMessage = null
        try {
            val next = session.api.fetchDiscoveryPage(targetFilter, nextNum)
            if (filter != targetFilter) return
            val isFirst = resetPage || loadedFilter != targetFilter || currentPage == null
            if (!isFirst && next.page == currentPage?.page) return
            val known = if (isFirst) emptySet() else items.mapTo(HashSet()) { it.id }
            val fresh = next.items.filter { it.id !in known }
            appState.didLoadDiscovery(fresh)
            items = if (isFirst) fresh else items + fresh
            currentPage = next
            loadedFilter = targetFilter
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (filter != targetFilter) return
            if (resetPage || currentPage == null) {
                items = emptyList()
            }
            errorMessage = e.message ?: "加载失败，请重试"
        } finally {
            isLoadingPage = false
        }
    }

    LaunchedEffect(session.id, filter.kind) {
        if (session.user.hasDiscoveryAccess) {
            loadOptionsFor(filter.kind)
        }
    }

    LaunchedEffect(session.id, filter) {
        if (!session.user.hasDiscoveryAccess) return@LaunchedEffect
        if (loadedFilter == filter && currentPage != null) return@LaunchedEffect
        currentPage = null
        errorMessage = null
        loadNextPage(filter, resetPage = true)
    }

    val gridState = rememberLazyGridState()
    val shouldLoadMore by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 0 && lastVisible >= total - 6
        }
    }

    LaunchedEffect(shouldLoadMore, currentPage?.page, currentPage?.hasMore, errorMessage, isLoadingPage) {
        if (shouldLoadMore &&
            session.user.hasDiscoveryAccess &&
            currentPage?.hasMore == true &&
            errorMessage == null &&
            !isLoadingPage
        ) {
            loadNextPage(filter, resetPage = false)
        }
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = 112.dp),
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "header") {
            Text(
                "探索",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = OsmTokens.TextPrimary,
            )
        }

        // Admin Shortcuts (only for administrators, matching iOS DiscoverHubView.shortcuts)
        if (session.user.isAdministrator) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "admin_shortcuts") {
                AdminDiscoveryShortcutsRow(
                    accent = accent,
                    onOpenShortcut = { label, path -> appState.openWebBridge(label, path) },
                )
            }
        }

        if (!session.user.hasDiscoveryAccess) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "no_access") {
                DiscoveryEmptyState(
                    icon = Icons.Rounded.Explore,
                    title = "暂时不能探索",
                    description = "影视探索需要服务器有 Plus / Pro 授权，并且你的账号有访问权限",
                )
            }
        } else {
            // Movie / Series Segmented Picker
            item(span = { GridItemSpan(maxLineSpan) }, key = "kind_picker") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    DiscoveryKind.entries.forEachIndexed { idx, kind ->
                        SegmentedButton(
                            selected = filter.kind == kind,
                            onClick = { filter = filter.switchingKind(kind) },
                            shape = SegmentedButtonDefaults.itemShape(idx, DiscoveryKind.entries.size),
                        ) {
                            Text(kind.label, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Filter Bar (Filter · N, Sort Menu, Hide In Library)
            item(span = { GridItemSpan(maxLineSpan) }, key = "filter_bar") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "btn_filter") {
                        val count = filter.conditionCount
                        DiscoveryGlassChip(
                            text = if (count > 0) "筛选 · $count" else "筛选",
                            icon = Icons.Rounded.FilterList,
                            isActive = count > 0,
                            accent = accent,
                            onClick = { showFilterSheet = true },
                        )
                    }
                    item(key = "btn_sort") {
                        Box {
                            DiscoveryGlassChip(
                                text = filter.sort.label,
                                icon = Icons.Rounded.KeyboardArrowDown,
                                isActive = filter.sort != DiscoverySort.Popularity,
                                accent = accent,
                                onClick = { showSortMenu = true },
                            )
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false },
                            ) {
                                DiscoverySort.entries.forEach { sortOption ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                sortOption.label,
                                                color = if (filter.sort == sortOption) accent else OsmTokens.TextPrimary,
                                                fontWeight = if (filter.sort == sortOption) FontWeight.Bold else FontWeight.Normal,
                                            )
                                        },
                                        trailingIcon = if (filter.sort == sortOption) {
                                            { Icon(Icons.Rounded.Check, contentDescription = null, tint = accent) }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            showSortMenu = false
                                            filter = filter.copy(sort = sortOption)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "btn_hide_lib") {
                        DiscoveryGlassChip(
                            text = "隐藏已入库",
                            icon = if (filter.hidesLibraryItems) Icons.Rounded.Check else null,
                            isActive = filter.hidesLibraryItems,
                            accent = accent,
                            onClick = { filter = filter.copy(hidesLibraryItems = !filter.hidesLibraryItems) },
                        )
                    }
                }
            }

            // Poster Grid Items
            items(items, key = { it.id }) { rawItem ->
                val displayed = ui.discoveryStates[rawItem.id]?.let { rawItem.copy(state = it) } ?: rawItem
                DiscoveryCard(
                    item = displayed,
                    serverEndpoint = session.resolvedEndpoint,
                    scope = session.scope,
                    accent = accent,
                    onClick = {
                        val localId = displayed.state.mediaItemId
                        if (localId != null) {
                            onOpenLocalItem(localId)
                        } else {
                            onOpenDiscoveryTitle(displayed)
                        }
                    },
                    onOpenDiscoveryMenu = { onOpenDiscoveryTitle(displayed) },
                )
            }

            // Footer: Error / Loading / Empty
            item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                val err = errorMessage
                when {
                    err != null -> DiscoveryErrorRow(
                        message = err,
                        onRetry = {
                            scope.launch { loadNextPage(filter, resetPage = currentPage == null) }
                        },
                    )
                    isLoadingPage || currentPage?.hasMore != false -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (items.isEmpty()) 220.dp else 64.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp)
                    }
                    items.isEmpty() -> DiscoveryEmptyState(
                        icon = Icons.Rounded.MovieFilter,
                        title = "没有符合条件的影视",
                        description = "换个条件试试",
                    )
                }
            }
        }
    }

    if (showFilterSheet) {
        DiscoveryFilterSheet(
            initialFilter = filter,
            options = optionsByKind[filter.kind],
            optionsError = optionsError,
            onRetryOptions = { scope.launch { loadOptionsFor(filter.kind) } },
            onDismiss = { showFilterSheet = false },
            onApply = { updated ->
                filter = updated
                showFilterSheet = false
            },
        )
    }
}

@Composable
private fun AdminDiscoveryShortcutsRow(
    accent: Color,
    onOpenShortcut: (label: String, path: String) -> Unit,
) {
    data class AdminShortcut(val label: String, val icon: ImageVector, val tint: Color, val path: String)

    val shortcuts = remember(accent) {
        listOf(
            AdminShortcut("PT 资源中心", Icons.Rounded.CellTower, accent, "/resources/pt"),
            AdminShortcut("共享池", Icons.Rounded.Cloud, OsmTokens.Sky, "/resources/shared-pool"),
            AdminShortcut("分享导入", Icons.Rounded.AddLink, OsmTokens.Amber, "/resources/share-import"),
            AdminShortcut("频道订阅", Icons.Rounded.Send, OsmTokens.Emerald, "/resources/channels"),
        )
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(shortcuts, key = { it.path }) { sc ->
            OsmGlassSurface(
                modifier = Modifier.clickable { onOpenShortcut(sc.label, sc.path) },
                cornerRadius = 16.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(sc.icon, contentDescription = null, tint = sc.tint, modifier = Modifier.size(18.dp))
                    Text(
                        sc.label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = OsmTokens.TextPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveryGlassChip(
    text: String,
    icon: ImageVector?,
    isActive: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    OsmGlassSurface(
        modifier = Modifier.clickable(onClick = onClick),
        cornerRadius = 999.dp,
        tint = if (isActive) accent else null,
        strongBorder = isActive,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (isActive) accent else OsmTokens.TextPrimary,
            )
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isActive) accent else OsmTokens.TextPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

// ==================== Discovery Card & Shared Building Blocks ====================

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiscoveryCard(
    item: DiscoveryItem,
    serverEndpoint: String,
    scope: OsmPreferenceScope,
    accent: Color,
    onClick: () -> Unit,
    onOpenDiscoveryMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showContextMenu by remember { mutableStateOf(false) }
    val posterUrl = remember(item.posterPath, serverEndpoint) {
        PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = item.posterPath,
            serverEndpoint = serverEndpoint,
            size = "w342",
            maxWidth = 360,
        )
    }

    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { showContextMenu = true },
                ),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(14.dp))
                    .border(0.8.dp, OsmTokens.Hairline, RoundedCornerShape(14.dp))
                    .background(OsmTokens.Surface),
            ) {
                OsmRemoteImage(
                    url = posterUrl,
                    scope = scope,
                    contentDescription = item.title,
                    modifier = Modifier.fillMaxSize(),
                )
                item.state.label?.let { statusLabel ->
                    DiscoveryStateLabel(
                        label = statusLabel,
                        isInLibrary = item.state.isInLibrary,
                        accent = accent,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(7.dp),
                    )
                }
                item.voteAverage?.let { vote ->
                    Text(
                        text = String.format(Locale.ROOT, "%.1f", vote),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = OsmTokens.Amber,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(7.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (item.year.isEmpty()) item.kind.label else "${item.kind.label} · ${item.year}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OsmTokens.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = { showContextMenu = false },
        ) {
            DropdownMenuItem(
                text = { Text("订阅与找资源") },
                leadingIcon = { Icon(Icons.Rounded.CloudDownload, contentDescription = null) },
                onClick = {
                    showContextMenu = false
                    onOpenDiscoveryMenu()
                },
            )
        }
    }
}

@Composable
fun DiscoveryStateLabel(
    label: String,
    isInLibrary: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
        color = Color(0xFF061612),
        modifier = modifier
            .clip(CircleShape)
            .background(if (isInLibrary) accent else OsmTokens.Sky)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

@Composable
fun DiscoveryErrorRow(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OsmGlassSurface(modifier = modifier.fillMaxWidth(), cornerRadius = 14.dp) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.WifiOff, contentDescription = null, tint = OsmTokens.TextSecondary, modifier = Modifier.size(18.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = OsmTokens.TextSecondary,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onRetry,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("重试", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

@Composable
fun DiscoveryEmptyState(
    icon: ImageVector,
    title: String,
    description: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = OsmTokens.TextSecondary, modifier = Modifier.size(44.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = OsmTokens.TextPrimary,
            textAlign = TextAlign.Center,
        )
        if (!description.isNullOrBlank()) {
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = OsmTokens.TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// ==================== Discovery Filter Sheet (1:1 with iOS OSMDiscoveryFilterSheet) ====================

private data class FilterPickerConfig(
    val title: String,
    val choices: List<Pair<String?, String>>, // value -> label (null value = "全部")
    val selectedValue: String?,
    val onSelect: (String?) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoveryFilterSheet(
    initialFilter: DiscoveryFilter,
    options: DiscoveryOptions?,
    optionsError: String?,
    onRetryOptions: () -> Unit,
    onDismiss: () -> Unit,
    onApply: (DiscoveryFilter) -> Unit,
) {
    val accent = LocalOsmTheme.current.accent
    var draft by remember(initialFilter) { mutableStateOf(initialFilter) }
    var activePicker by remember { mutableStateOf<FilterPickerConfig?>(null) }
    val periods = remember { DiscoveryPeriod.choices(LocalDate.now().year) }
    val ratingChoices = remember { listOf(6, 7, 8, 9) }

    LaunchedEffect(Unit) {
        if (options == null) onRetryOptions()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsmTokens.Surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("取消", color = OsmTokens.TextSecondary) }
                Text(
                    text = "筛选${draft.kind.label}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onApply(draft) }) {
                    Text("确定", color = accent, fontWeight = FontWeight.Bold)
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (options != null) {
                    if (options.genres.isNotEmpty()) {
                        item(key = "genre") {
                            FilterRowItem(
                                label = "风格",
                                value = draft.genre?.label ?: "全部",
                                accent = accent,
                                isSelected = draft.genre != null,
                                onClick = {
                                    activePicker = FilterPickerConfig(
                                        title = "风格",
                                        choices = listOf(null to "全部") + options.genres.map { it.value to it.label },
                                        selectedValue = draft.genre?.value,
                                        onSelect = { v -> draft = draft.copy(genre = options.genres.firstOrNull { it.value == v }) },
                                    )
                                },
                            )
                        }
                    }
                    if (options.countries.isNotEmpty()) {
                        item(key = "country") {
                            FilterRowItem(
                                label = "地区",
                                value = draft.country?.label ?: "全部",
                                accent = accent,
                                isSelected = draft.country != null,
                                onClick = {
                                    activePicker = FilterPickerConfig(
                                        title = "地区",
                                        choices = listOf(null to "全部") + options.countries.map { it.value to it.label },
                                        selectedValue = draft.country?.value,
                                        onSelect = { v -> draft = draft.copy(country = options.countries.firstOrNull { it.value == v }) },
                                    )
                                },
                            )
                        }
                    }
                    if (options.languages.isNotEmpty()) {
                        item(key = "language") {
                            FilterRowItem(
                                label = "语言",
                                value = draft.language?.label ?: "全部",
                                accent = accent,
                                isSelected = draft.language != null,
                                onClick = {
                                    activePicker = FilterPickerConfig(
                                        title = "语言",
                                        choices = listOf(null to "全部") + options.languages.map { it.value to it.label },
                                        selectedValue = draft.language?.value,
                                        onSelect = { v -> draft = draft.copy(language = options.languages.firstOrNull { it.value == v }) },
                                    )
                                },
                            )
                        }
                    }
                } else if (optionsError != null) {
                    item(key = "options_error") {
                        DiscoveryErrorRow(message = optionsError, onRetry = onRetryOptions)
                    }
                } else {
                    item(key = "options_loading") {
                        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = accent, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                }

                item(key = "period") {
                    FilterRowItem(
                        label = "年代",
                        value = draft.period?.label ?: "全部",
                        accent = accent,
                        isSelected = draft.period != null,
                        onClick = {
                            activePicker = FilterPickerConfig(
                                title = "年代",
                                choices = listOf(null to "全部") + periods.map { it.id to it.label },
                                selectedValue = draft.period?.id,
                                onSelect = { v -> draft = draft.copy(period = periods.firstOrNull { it.id == v }) },
                            )
                        },
                    )
                }

                item(key = "rating") {
                    FilterRowItem(
                        label = "评分",
                        value = draft.minimumRating?.let { "$it 分以上" } ?: "全部",
                        accent = accent,
                        isSelected = draft.minimumRating != null,
                        onClick = {
                            activePicker = FilterPickerConfig(
                                title = "评分",
                                choices = listOf(null to "全部") + ratingChoices.map { it.toString() to "$it 分以上" },
                                selectedValue = draft.minimumRating?.toString(),
                                onSelect = { v -> draft = draft.copy(minimumRating = v?.toIntOrNull()) },
                            )
                        },
                    )
                }

                if (options != null) {
                    if (options.certifications.isNotEmpty()) {
                        item(key = "certification") {
                            FilterRowItem(
                                label = "分级",
                                value = draft.certification?.label ?: "全部",
                                accent = accent,
                                isSelected = draft.certification != null,
                                onClick = {
                                    activePicker = FilterPickerConfig(
                                        title = "分级",
                                        choices = listOf(null to "全部") + options.certifications.map { it.value to it.label },
                                        selectedValue = draft.certification?.value,
                                        onSelect = { v ->
                                            draft = draft.copy(certification = options.certifications.firstOrNull { it.value == v })
                                        },
                                    )
                                },
                            )
                        }
                    }
                    if (options.studios.isNotEmpty()) {
                        val studioLabel = if (draft.kind == DiscoveryKind.Movie) "工作室" else "播出平台"
                        item(key = "studio") {
                            FilterRowItem(
                                label = studioLabel,
                                value = draft.studio?.label ?: "全部",
                                accent = accent,
                                isSelected = draft.studio != null,
                                onClick = {
                                    activePicker = FilterPickerConfig(
                                        title = studioLabel,
                                        choices = listOf(null to "全部") + options.studios.map { it.value to it.label },
                                        selectedValue = draft.studio?.value,
                                        onSelect = { v -> draft = draft.copy(studio = options.studios.firstOrNull { it.value == v }) },
                                    )
                                },
                            )
                        }
                    }
                }

                item(key = "clear_all") {
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = { draft = draft.clearingConditions() },
                        enabled = draft.conditionCount > 0,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = OsmTokens.Crimson),
                    ) {
                        Text("清除全部条件", fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    activePicker?.let { picker ->
        AlertDialog(
            onDismissRequest = { activePicker = null },
            containerColor = OsmTokens.SurfaceRaised,
            title = { Text(picker.title, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(picker.choices) { (value, label) ->
                        val selected = picker.selectedValue == value
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    picker.onSelect(value)
                                    activePicker = null
                                }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) accent else OsmTokens.TextPrimary,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { activePicker = null }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun FilterRowItem(
    label: String,
    value: String,
    accent: Color,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    OsmGlassSurface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        cornerRadius = 14.dp,
        tint = if (isSelected) accent else null,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                value,
                color = if (isSelected) accent else OsmTokens.TextSecondary,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

// ==================== Global Search Sheet (1:1 with iOS GlobalSearchSheet) ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalSearchSheet(
    appState: OsmAppState,
    onDismiss: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onOpenLocalItemId: (String) -> Unit,
    onOpenDiscoveryTitle: (DiscoveryItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var history by remember(session.scope) { mutableStateOf(appState.prefsStore.searchHistory(session.scope)) }
    var localResults by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var isSearchingLocal by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    var discovery by remember { mutableStateOf(DiscoverySearch()) }
    var isDiscovering by remember { mutableStateOf(false) }
    var discoveryError by remember { mutableStateOf<String?>(null) }
    var searchNonce by remember { mutableLongStateOf(0L) }

    fun recordHistory() {
        val clean = query.trim()
        if (clean.isEmpty()) return
        history = appState.prefsStore.recordSearch(session.scope, clean)
    }

    suspend fun runLocalSearch(term: String, reqNonce: Long) {
        isSearchingLocal = true
        localError = null
        try {
            val page = session.api.fetchLibraryItems(
                sortBy = "SortName",
                sortOrder = "Ascending",
                searchTerm = term,
                startIndex = 0,
                limit = 40,
            )
            if (searchNonce != reqNonce) return
            localResults = page.items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (searchNonce != reqNonce) return
            localResults = emptyList()
            localError = e.message ?: "搜索失败"
        } finally {
            if (searchNonce == reqNonce) isSearchingLocal = false
        }
    }

    suspend fun discoverMore(term: String, reqNonce: Long) {
        if (term.isBlank()) return
        isDiscovering = true
        discoveryError = null
        try {
            val prevCount = discovery.items.size
            val updated = session.api.searchDiscovery(term, continuing = discovery)
            if (searchNonce != reqNonce) return
            if (updated.items.size > prevCount) {
                appState.didLoadDiscovery(updated.items.drop(prevCount))
            }
            discovery = updated
            discoveryError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (searchNonce != reqNonce) return
            discoveryError = e.message ?: "探索搜索失败"
        } finally {
            if (searchNonce == reqNonce) isDiscovering = false
        }
    }

    LaunchedEffect(query, session.id) {
        val clean = query.trim()
        val reqNonce = searchNonce + 1
        searchNonce = reqNonce
        localError = null
        discoveryError = null
        discovery = DiscoverySearch()
        if (clean.isEmpty()) {
            localResults = emptyList()
            isSearchingLocal = false
            isDiscovering = false
            return@LaunchedEffect
        }
        isSearchingLocal = true
        if (session.user.hasDiscoveryAccess) isDiscovering = true

        launch {
            delay(260L)
            if (searchNonce == reqNonce) runLocalSearch(clean, reqNonce)
        }
        if (session.user.hasDiscoveryAccess) {
            launch {
                // Every search asks TMDb, so wait until typing settles (matching iOS delay * 3).
                delay(780L)
                if (searchNonce == reqNonce) discoverMore(clean, reqNonce)
            }
        }
    }

    val knownLocalIds = remember(localResults) { localResults.mapTo(HashSet()) { it.id } }
    val filteredDiscoveryItems = remember(discovery.items, knownLocalIds, ui.discoveryStates) {
        discovery.items
            .map { raw -> ui.discoveryStates[raw.id]?.let { raw.copy(state = it) } ?: raw }
            .filter { item -> item.state.mediaItemId == null || item.state.mediaItemId !in knownLocalIds }
    }

    val gridState = rememberLazyGridState()
    val shouldLoadMoreDiscovery by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 0 && lastVisible >= total - 4
        }
    }

    LaunchedEffect(shouldLoadMoreDiscovery, discovery.hasMore, isDiscovering, discoveryError, discovery.error) {
        val clean = query.trim()
        if (shouldLoadMoreDiscovery &&
            clean.isNotEmpty() &&
            session.user.hasDiscoveryAccess &&
            discovery.hasMore &&
            !isDiscovering &&
            discoveryError == null &&
            discovery.error == null
        ) {
            discoverMore(clean, searchNonce)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsmTokens.Canvas,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "全局搜索",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text("关闭") }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索电影、剧集、人物或音乐") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Clear, contentDescription = "清除") }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { recordHistory() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(14.dp),
            )

            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                if (history.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("搜索历史", style = MaterialTheme.typography.titleSmall, color = OsmTokens.TextSecondary, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                appState.prefsStore.clearSearchHistory(session.scope)
                                history = emptyList()
                            }) { Text("清空") }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(history) { term ->
                                AssistChip(onClick = { query = term }, label = { Text(term) })
                            }
                        }
                    }
                } else {
                    DiscoveryEmptyState(
                        icon = Icons.Rounded.Search,
                        title = "搜索媒体库",
                        description = "输入电影、剧集、人物或音乐名称",
                    )
                }
            } else if (isSearchingLocal && localResults.isEmpty() && !session.user.hasDiscoveryAccess) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent)
                }
            } else if (!session.user.hasDiscoveryAccess && localError != null) {
                Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    DiscoveryErrorRow(
                        message = localError!!,
                        onRetry = { scope.launch { runLocalSearch(trimmed, searchNonce) } },
                    )
                }
            } else if (!session.user.hasDiscoveryAccess && localResults.isEmpty()) {
                DiscoveryEmptyState(
                    icon = Icons.Rounded.MovieFilter,
                    title = "未找到匹配媒体",
                    description = "换个关键词试试，或前往「探索」全网搜片",
                )
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 106.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Section 1: Library Results
                    if (session.user.hasDiscoveryAccess) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "sec_library") {
                            Text(
                                "媒体库",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = OsmTokens.TextPrimary,
                            )
                        }
                    }

                    when {
                        isSearchingLocal && localResults.isEmpty() -> {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "lib_loading") {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = accent, strokeWidth = 2.dp)
                                }
                            }
                        }
                        localError != null -> {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "lib_err") {
                                DiscoveryErrorRow(
                                    message = localError!!,
                                    onRetry = { scope.launch { runLocalSearch(trimmed, searchNonce) } },
                                )
                            }
                        }
                        localResults.isEmpty() -> {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "lib_empty") {
                                Text(
                                    "媒体库中没有匹配的内容",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OsmTokens.TextSecondary,
                                )
                            }
                        }
                        else -> {
                            items(localResults, key = { "lib-${it.id}" }) { media ->
                                val poster = PlaybackAddressResolver.itemImageUrl(
                                    item = media,
                                    serverEndpoint = session.resolvedEndpoint,
                                    accessToken = session.accessToken,
                                    maxWidth = 360,
                                )
                                OsmPosterCard(
                                    item = media,
                                    imageUrl = poster,
                                    scope = session.scope,
                                    onClick = {
                                        recordHistory()
                                        onDismiss()
                                        if (media.type.equals("Audio", ignoreCase = true)) {
                                            appState.musicController.playTracks(listOf(media), 0)
                                            appState.setMusicNowPlayingVisible(true)
                                        } else {
                                            onOpenItem(media)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    // Section 2: Discovery Results (dual-stream paginated, deduplicated against local results)
                    if (session.user.hasDiscoveryAccess) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "sec_discovery") {
                            Text(
                                "探索",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = OsmTokens.TextPrimary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }

                        items(filteredDiscoveryItems, key = { "disc-${it.id}" }) { discItem ->
                            DiscoveryCard(
                                item = discItem,
                                serverEndpoint = session.resolvedEndpoint,
                                scope = session.scope,
                                accent = accent,
                                onClick = {
                                    recordHistory()
                                    onDismiss()
                                    val localId = discItem.state.mediaItemId
                                    if (localId != null) {
                                        onOpenLocalItemId(localId)
                                    } else {
                                        onOpenDiscoveryTitle(discItem)
                                    }
                                },
                                onOpenDiscoveryMenu = {
                                    recordHistory()
                                    onDismiss()
                                    onOpenDiscoveryTitle(discItem)
                                },
                            )
                        }

                        item(span = { GridItemSpan(maxLineSpan) }, key = "disc_footer") {
                            val combinedErr = discoveryError ?: discovery.error
                            when {
                                combinedErr != null -> DiscoveryErrorRow(
                                    message = combinedErr,
                                    onRetry = { scope.launch { discoverMore(trimmed, searchNonce) } },
                                )
                                isDiscovering || discovery.hasMore -> Box(
                                    modifier = Modifier.fillMaxWidth().height(72.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp)
                                }
                                filteredDiscoveryItems.isEmpty() -> Text(
                                    "没有其他结果",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OsmTokens.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
