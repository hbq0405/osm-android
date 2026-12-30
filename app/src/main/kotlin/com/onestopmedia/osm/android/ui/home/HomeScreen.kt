package com.onestopmedia.osm.android.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import com.onestopmedia.osm.core.model.CardSize
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class HomeLatestSection(
    val library: MediaItem,
    val items: List<MediaItem>,
)

@Composable
fun HomeScreen(
    appState: OsmAppState,
    onOpenItem: (MediaItem) -> Unit,
    onOpenLibrary: (MediaItem) -> Unit,
    onOpenPhotos: (MediaItem) -> Unit,
    onOpenMusic: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var heroItems by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var resumeItems by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var libraryViews by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var latestSections by remember { mutableStateOf<List<HomeLatestSection>>(emptyList()) }

    val cardWidth = when (ui.preferences?.cardSize ?: CardSize.Medium) {
        CardSize.Small -> 106.dp
        CardSize.Medium -> 124.dp
        CardSize.Large -> 146.dp
    }

    suspend fun loadHome() {
        isLoading = heroItems.isEmpty() && resumeItems.isEmpty()
        errorMsg = null
        try {
            val api = session.api
            val recTask = scope.async { runCatching { api.fetchPersonalRecommendations(8) }.getOrDefault(emptyList()) }
            val resumeTask = scope.async { runCatching { api.fetchResumeItems(20) }.getOrDefault(emptyList()) }
            val viewsTask = scope.async { runCatching { api.fetchLibraryViews() }.getOrDefault(emptyList()) }

            val recs = recTask.await()
            val resumes = resumeTask.await()
            val views = viewsTask.await()

            val videoLibs = views.filterNot {
                val ct = it.collectionType?.lowercase().orEmpty()
                ct == "music" || ct == "photos" || ct == "homevideos"
            }
            val latestList = videoLibs.take(6).map { lib ->
                scope.async {
                    val items = runCatching { api.fetchLatestItems(lib.id, 16) }.getOrDefault(emptyList())
                    HomeLatestSection(lib, items)
                }
            }.awaitAll().filter { it.items.isNotEmpty() }

            heroItems = recs.ifEmpty { latestList.firstOrNull()?.items?.take(6).orEmpty() }
            resumeItems = resumes
            libraryViews = views
            latestSections = latestList
        } catch (e: Exception) {
            errorMsg = e.message ?: "首页加载失败"
        } finally {
            isLoading = false
        }
    }

    LaunchedEffect(session.id, ui.homeRefreshRevision) {
        loadHome()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Top header bar
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsmBrandReelIcon(size = 34.dp, tint = accent)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        session.account.serverName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = OsmTokens.TextPrimary,
                    )
                    Text(
                        session.account.username,
                        style = MaterialTheme.typography.labelSmall,
                        color = OsmTokens.TextSecondary,
                    )
                }
                IconButton(onClick = { scope.launch { loadHome() } }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = OsmTokens.TextSecondary)
                }
                IconButton(onClick = { appState.setAccountSwitcherVisible(true) }) {
                    Icon(Icons.Rounded.SwitchAccount, contentDescription = "切换账号", tint = accent)
                }
            }
        }

        if (isLoading) {
            item(key = "loading") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    OsmShimmerBox(modifier = Modifier.fillMaxWidth().height(230.dp), cornerRadius = 22.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        repeat(3) {
                            OsmShimmerBox(modifier = Modifier.weight(1f).height(165.dp), cornerRadius = 14.dp)
                        }
                    }
                }
            }
            return@LazyColumn
        }

        if (!errorMsg.isNullOrBlank()) {
            item(key = "error") {
                OsmGlassSurface(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(errorMsg!!, color = OsmTokens.Crimson)
                        Button(onClick = { scope.launch { loadHome() } }) { Text("重新加载") }
                    }
                }
            }
        }

        // Hero Carousel
        if ((ui.preferences?.homeCarousel ?: true) && heroItems.isNotEmpty()) {
            item(key = "hero") {
                val pagerState = rememberPagerState(pageCount = { heroItems.size })
                LaunchedEffect(heroItems.size) {
                    if (heroItems.size > 1) {
                        while (true) {
                            delay(6_500L)
                            pagerState.animateScrollToPage((pagerState.currentPage + 1) % heroItems.size)
                        }
                    }
                }
                HorizontalPager(
                    state = pagerState,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    pageSpacing = 12.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) { page ->
                    val item = heroItems[page]
                    val backdrop = PlaybackAddressResolver.itemImageUrl(
                        item,
                        session.resolvedEndpoint,
                        session.accessToken,
                        imageType = "Backdrop",
                        maxWidth = 1080,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(236.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .clickable { onOpenItem(item) },
                    ) {
                        OsmRemoteImage(
                            url = backdrop,
                            scope = session.scope,
                            contentDescription = item.name,
                            modifier = Modifier.fillMaxSize(),
                            maxSizePx = 1080,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!item.overview.isNullOrBlank()) {
                                Text(
                                    text = item.overview!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OsmTokens.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = {
                                        if (item.isPlayable) appState.openVideoPlayer(item.id) else onOpenItem(item)
                                    },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (item.isPlayable) "立即播放" else "查看详情", fontWeight = FontWeight.Bold)
                                }
                                item.ratings.take(2).forEach { OsmRatingChip(it) }
                            }
                        }
                    }
                }
            }
        }

        // Continue Watching
        if (resumeItems.isNotEmpty()) {
            item(key = "resume") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsmSectionHeader(title = "继续观看", subtitle = "${resumeItems.size} 部待续播")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(resumeItems, key = { it.id }) { item ->
                            val thumb = PlaybackAddressResolver.itemImageUrl(
                                item,
                                session.resolvedEndpoint,
                                session.accessToken,
                                imageType = "Backdrop",
                                maxWidth = 640,
                            )
                            OsmResumeCard(
                                item = item,
                                imageUrl = thumb,
                                scope = session.scope,
                                onClick = { appState.openVideoPlayer(item.id) },
                            )
                        }
                    }
                }
            }
        }

        // Quick Library Entry Shelf
        if ((ui.preferences?.showHomeLibraries ?: true) && libraryViews.isNotEmpty()) {
            item(key = "libraries") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsmSectionHeader(title = "我的媒体库")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(libraryViews, key = { it.id }) { lib ->
                            val ct = lib.collectionType?.lowercase().orEmpty()
                            val icon = when (ct) {
                                "movies" -> Icons.Rounded.Movie
                                "tvshows" -> Icons.Rounded.Tv
                                "music" -> Icons.Rounded.LibraryMusic
                                "photos", "homevideos" -> Icons.Rounded.PhotoLibrary
                                else -> Icons.Rounded.VideoLibrary
                            }
                            OsmGlassSurface(
                                modifier = Modifier
                                    .width(134.dp)
                                    .clickable {
                                        when (ct) {
                                            "music" -> onOpenMusic(lib)
                                            "photos", "homevideos" -> onOpenPhotos(lib)
                                            else -> onOpenLibrary(lib)
                                        }
                                    },
                                cornerRadius = 16.dp,
                                tint = accent,
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(icon, contentDescription = null, tint = accent)
                                    Text(
                                        lib.name,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = OsmTokens.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Latest Additions per Library
        items(latestSections, key = { "latest-${it.library.id}" }) { section ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OsmSectionHeader(
                    title = "最新入库 · ${section.library.name}",
                    actionLabel = "全部",
                    onActionClick = { onOpenLibrary(section.library) },
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(section.items, key = { it.id }) { item ->
                        val poster = PlaybackAddressResolver.itemImageUrl(
                            item,
                            session.resolvedEndpoint,
                            session.accessToken,
                            maxWidth = 420,
                        )
                        OsmPosterCard(
                            item = item,
                            imageUrl = poster,
                            scope = session.scope,
                            width = cardWidth,
                            onClick = { onOpenItem(item) },
                        )
                    }
                }
            }
        }
    }
}
