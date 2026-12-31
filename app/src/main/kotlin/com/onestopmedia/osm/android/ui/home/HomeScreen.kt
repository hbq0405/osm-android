package com.onestopmedia.osm.android.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.CardSize
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MusicGroup
import com.onestopmedia.osm.core.model.OsmPreferenceScope
import com.onestopmedia.osm.core.model.PhotoAsset
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val HeroCardShape = RoundedCornerShape(22.dp)
private val HeroPlayBtnShape = RoundedCornerShape(12.dp)
private val PhotoCardShape = RoundedCornerShape(14.dp)
private val PlaceholderShape = RoundedCornerShape(16.dp)
private val HeroBottomScrim = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to Color.Black.copy(alpha = 0.16f),
        0.38f to Color.Transparent,
        0.78f to Color.Black.copy(alpha = 0.72f),
        1.0f to Color.Black.copy(alpha = 0.90f),
    ),
)

@Composable
fun HomeScreen(
    appState: OsmAppState,
    onOpenItem: (MediaItem) -> Unit,
    onOpenLibrary: (MediaItem) -> Unit,
    onOpenLibraryGroup: (MediaItem) -> Unit,
    onOpenPhotos: (MediaItem) -> Unit,
    onOpenMusic: (MediaItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val feed by appState.homeFeed.state.collectAsState()
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    val cardWidth = when (ui.preferences?.cardSize ?: CardSize.Medium) {
        CardSize.Small -> 106.dp
        CardSize.Medium -> 124.dp
        CardSize.Large -> 146.dp
    }

    LaunchedEffect(session.id, ui.homeRefreshRevision) {
        appState.homeFeed.syncForScreen(session, ui.homeRefreshRevision)
    }

    fun openLibraryTarget(lib: MediaItem) {
        val ct = lib.collectionType?.lowercase().orEmpty()
        when {
            lib.isLibraryGroup -> onOpenLibraryGroup(lib)
            ct == "music" -> onOpenMusic(lib)
            ct == "photos" -> onOpenPhotos(lib)
            else -> onOpenLibrary(lib)
        }
    }

    val showsHero = (ui.preferences?.homeCarousel ?: true) && feed.heroItems?.isEmpty() != true

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Top header bar
        item(key = "header", contentType = "header") {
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        session.account.username,
                        style = MaterialTheme.typography.labelSmall,
                        color = OsmTokens.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (feed.isRefreshing) {
                    CircularProgressIndicator(
                        color = accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.padding(end = 8.dp).size(20.dp),
                    )
                } else {
                    IconButton(onClick = { scope.launch { appState.homeFeed.loadAll(session, showRefreshing = true) } }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = OsmTokens.TextSecondary)
                    }
                }
                IconButton(onClick = { appState.setAccountSwitcherVisible(true) }) {
                    Icon(Icons.Rounded.SwitchAccount, contentDescription = "切换账号", tint = accent)
                }
            }
        }

        // Total failure state (only when every primary section failed with nothing to show)
        val totalFailure = feed.totalFailure
        if (totalFailure != null) {
            item(key = "total_failure", contentType = "error") {
                OsmGlassSurface(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.WifiOff, contentDescription = null, tint = OsmTokens.Crimson, modifier = Modifier.size(32.dp))
                        Text("首页加载失败", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary)
                        Text(totalFailure, style = MaterialTheme.typography.bodySmall, color = OsmTokens.TextSecondary, textAlign = TextAlign.Center)
                        Button(onClick = { scope.launch { appState.homeFeed.loadAll(session, showRefreshing = true) } }) {
                            Text("重试")
                        }
                    }
                }
            }
            return@LazyColumn
        }

        // 1. Hero Carousel (PersonalRecommendations, falling back to Resume items)
        if (showsHero) {
            item(key = "hero", contentType = "hero") {
                val heroItems = feed.heroItems
                if (heroItems == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .height(236.dp)
                            .clip(HeroCardShape)
                            .background(OsmTokens.Surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        val recErr = feed.recommendations.error
                        if (recErr != null) {
                            HomeInlineFailure(message = recErr) {
                                scope.launch { appState.homeFeed.loadRecommendations(session) }
                            }
                        } else {
                            CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp)
                        }
                    }
                } else {
                    val pagerState = rememberPagerState(pageCount = { heroItems.size })
                    LaunchedEffect(heroItems.size) {
                        if (heroItems.size > 1) {
                            while (true) {
                                delay(6_500L)
                                if (!pagerState.isScrollInProgress) {
                                    pagerState.animateScrollToPage((pagerState.currentPage + 1) % heroItems.size)
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalPager(
                            state = pagerState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            pageSpacing = 12.dp,
                            beyondViewportPageCount = 1,
                            modifier = Modifier.fillMaxWidth(),
                        ) { page ->
                            val item = heroItems[page]
                            val backdrop = remember(item.id, session.resolvedEndpoint, session.accessToken) {
                                PlaybackAddressResolver.itemImageUrl(
                                    item,
                                    session.resolvedEndpoint,
                                    session.accessToken,
                                    imageType = "Backdrop",
                                    maxWidth = 960,
                                ) ?: PlaybackAddressResolver.itemImageUrl(
                                    item,
                                    session.resolvedEndpoint,
                                    session.accessToken,
                                    imageType = "Primary",
                                    maxWidth = 720,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(236.dp)
                                    .clip(HeroCardShape)
                                    .border(0.8.dp, OsmTokens.Hairline, HeroCardShape)
                                    .clickable { onOpenItem(item) },
                            ) {
                                OsmRemoteImage(
                                    url = backdrop,
                                    scope = session.scope,
                                    contentDescription = item.name,
                                    modifier = Modifier.fillMaxSize(),
                                    maxSizePx = 960,
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(HeroBottomScrim),
                                )
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    val displayTitle = if (item.type.equals("Episode", ignoreCase = true) && !item.seriesName.isNullOrBlank()) {
                                        item.seriesName!!
                                    } else {
                                        item.name
                                    }
                                    val heroLogoUrl = remember(item.id, item.useLogoAsTitle, item.imageTags, session.resolvedEndpoint, session.accessToken) {
                                        PlaybackAddressResolver.heroTitleLogoUrl(
                                            item = item,
                                            serverEndpoint = session.resolvedEndpoint,
                                            accessToken = session.accessToken,
                                            maxWidth = 720,
                                        )
                                    }
                                    OsmTitleLogo(
                                        logoUrl = heroLogoUrl,
                                        title = displayTitle,
                                        scope = session.scope,
                                        textStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        textColor = Color.White,
                                        maxLogoHeight = 46.dp,
                                        maxLogoWidth = 220.dp,
                                        maxLines = 1,
                                    )
                                    val metaLine = remember(item.id, item.genres, item.productionYear, item.episodeCodeLabel) {
                                        buildList {
                                            if (item.type.equals("Episode", ignoreCase = true)) {
                                                listOfNotNull(item.episodeCodeLabel, item.name).joinToString(" ").takeIf { it.isNotBlank() }?.let { add(it) }
                                            }
                                            item.genres?.take(3)?.takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
                                            item.productionYear?.let { add(it.toString()) }
                                        }.joinToString(" · ")
                                    }
                                    if (metaLine.isNotBlank()) {
                                        Text(
                                            text = metaLine,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White.copy(alpha = 0.85f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (!item.overview.isNullOrBlank()) {
                                        Text(
                                            text = item.overview!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.76f),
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
                                            shape = HeroPlayBtnShape,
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
                        if (heroItems.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                repeat(heroItems.size) { idx ->
                                    val selected = pagerState.currentPage == idx
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 3.dp)
                                            .height(5.dp)
                                            .width(if (selected) 16.dp else 5.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(if (selected) accent else Color.White.copy(alpha = 0.28f)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Continue Watching Shelf
        val resumeSection = feed.resume
        val resumeItems = resumeSection.items
        if (resumeSection.isUnknown || resumeItems.isNotEmpty()) {
            item(key = "resume", contentType = "resume_shelf") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeShelfHeader(
                        title = "继续观看",
                        subtitle = if (resumeItems.isNotEmpty()) "${resumeItems.size} 项未播完" else null,
                        updateFailed = resumeItems.isNotEmpty() && resumeSection.error != null,
                        onRetry = { scope.launch { appState.homeFeed.loadResume(session) } },
                    )
                    if (resumeItems.isEmpty()) {
                        HomeShelfPlaceholder(
                            cardWidth = 232.dp,
                            aspectRatio = 16f / 9f,
                            error = resumeSection.error,
                            onRetry = { scope.launch { appState.homeFeed.loadResume(session) } },
                        )
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(resumeItems, key = { it.id }, contentType = { "resume_card" }) { item ->
                                val thumb = remember(item.id, session.resolvedEndpoint, session.accessToken) {
                                    PlaybackAddressResolver.itemImageUrl(
                                        item,
                                        session.resolvedEndpoint,
                                        session.accessToken,
                                        imageType = "Backdrop",
                                        maxWidth = 480,
                                    ) ?: PlaybackAddressResolver.itemImageUrl(
                                        item,
                                        session.resolvedEndpoint,
                                        session.accessToken,
                                        imageType = "Primary",
                                        maxWidth = 480,
                                    )
                                }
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
        }

        // 3. My Libraries 16:9 Cover Strip
        val librariesSection = feed.libraries
        val libraryViews = librariesSection.items
        if ((ui.preferences?.showHomeLibraries ?: true) && (librariesSection.isUnknown || libraryViews.isNotEmpty())) {
            item(key = "libraries", contentType = "library_strip") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeShelfHeader(
                        title = "我的媒体库",
                        updateFailed = libraryViews.isNotEmpty() && librariesSection.error != null,
                        onRetry = { scope.launch { appState.homeFeed.loadLibraries(session) } },
                    )
                    if (libraryViews.isEmpty()) {
                        HomeShelfPlaceholder(
                            cardWidth = 176.dp,
                            aspectRatio = 16f / 9f,
                            error = librariesSection.error,
                            onRetry = { scope.launch { appState.homeFeed.loadLibraries(session) } },
                        )
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(libraryViews, key = { it.id }, contentType = { "library_card" }) { lib ->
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
                                    modifier = Modifier.width(176.dp),
                                    cornerRadius = 16.dp,
                                    showItemCountBadge = true,
                                    countOverride = feed.photoCounts[lib.id],
                                    maxSizePx = 480,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Per-Library Latest Shelves (expanded library groups + movies/tv/music/photos)
        val visibleLatestLibraries = feed.latestLibraries.filter { lib ->
            val sec = feed.latest[lib.id]
            sec != null && (sec.error != null || sec.items.isNotEmpty())
        }
        items(
            items = visibleLatestLibraries,
            key = { "latest-${it.id}" },
            contentType = { "latest_shelf" },
        ) { library ->
            val section = feed.latest[library.id] ?: HomeSectionState()
            val shelfItems = section.items
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeShelfHeader(
                    title = "最新 · ${library.name}",
                    updateFailed = shelfItems.isNotEmpty() && section.error != null,
                    actionLabel = "全部",
                    onActionClick = { openLibraryTarget(library) },
                    onRetry = { scope.launch { appState.homeFeed.loadLatest(library, session) } },
                )
                if (shelfItems.isEmpty()) {
                    HomeShelfPlaceholder(
                        cardWidth = cardWidth,
                        aspectRatio = 2f / 3f,
                        error = section.error,
                        onRetry = { scope.launch { appState.homeFeed.loadLatest(library, session) } },
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(shelfItems, key = { it.id }, contentType = { it::class.simpleName }) { latestItem ->
                            when (latestItem) {
                                is HomeLatestItem.Media -> {
                                    val media = latestItem.item
                                    val poster = remember(media.id, media.resolvedPrimaryImageTag, session.resolvedEndpoint, session.accessToken) {
                                        PlaybackAddressResolver.itemImageUrl(
                                            media,
                                            session.resolvedEndpoint,
                                            session.accessToken,
                                            imageType = "Primary",
                                            maxWidth = 360,
                                        )
                                    }
                                    OsmPosterCard(
                                        item = media,
                                        imageUrl = poster,
                                        scope = session.scope,
                                        width = cardWidth,
                                        onClick = { onOpenItem(media) },
                                    )
                                }
                                is HomeLatestItem.Album -> {
                                    HomeMusicAlbumCard(
                                        album = latestItem.group,
                                        imageUrl = remember(latestItem.id, session.resolvedEndpoint, session.accessToken) {
                                            PlaybackAddressResolver.musicArtworkUrl(
                                                latestItem.group,
                                                session.resolvedEndpoint,
                                                session.accessToken,
                                                maxWidth = 360,
                                            )
                                        },
                                        scope = session.scope,
                                        width = cardWidth,
                                        onClick = { onOpenMusic(library) },
                                    )
                                }
                                is HomeLatestItem.Photo -> {
                                    HomePhotoCard(
                                        photo = latestItem.photo,
                                        imageUrl = remember(latestItem.photo.id, session.resolvedEndpoint, session.accessToken, session.user.id) {
                                            PlaybackAddressResolver.photoImageUrl(
                                                photoId = latestItem.photo.id,
                                                serverEndpoint = session.resolvedEndpoint,
                                                accessToken = session.accessToken,
                                                userId = session.user.id,
                                                size = "small",
                                            )
                                        },
                                        scope = session.scope,
                                        width = cardWidth,
                                        onClick = { onOpenPhotos(library) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Progressive loading footer while per-library latest shelves are still arriving
        if (feed.hasPendingLatestFirstLoad) {
            item(key = "latest_loading", contentType = "spinner") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun HomeShelfHeader(
    title: String,
    subtitle: String? = null,
    updateFailed: Boolean = false,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    onRetry: () -> Unit,
) {
    val accent = LocalOsmTheme.current.accent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (updateFailed) {
                    Text(
                        text = "更新失败，重试",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = OsmTokens.Crimson,
                        modifier = Modifier.clickable(onClick = onRetry),
                    )
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = OsmTokens.TextSecondary,
                    maxLines = 1,
                )
            }
        }
        if (actionLabel != null && onActionClick != null) {
            TextButton(onClick = onActionClick, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Text(actionLabel, color = accent, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun HomeShelfPlaceholder(
    cardWidth: Dp,
    aspectRatio: Float,
    error: String?,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .width(cardWidth)
                        .aspectRatio(aspectRatio)
                        .clip(PlaceholderShape)
                        .background(OsmTokens.Surface.copy(alpha = if (error == null) 0.9f else 0.4f)),
                )
            }
        }
        if (error != null) {
            HomeInlineFailure(message = error, onRetry = onRetry)
        }
    }
}

@Composable
private fun HomeInlineFailure(
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(horizontal = 20.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = OsmTokens.Crimson,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            Text("重试")
        }
    }
}

@Composable
private fun HomeMusicAlbumCard(
    album: MusicGroup,
    imageUrl: String?,
    scope: OsmPreferenceScope,
    width: Dp,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(width)
            .clip(PhotoCardShape)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(PhotoCardShape)
                .border(0.8.dp, OsmTokens.Hairline, PhotoCardShape),
        ) {
            OsmRemoteImage(
                url = imageUrl,
                scope = scope,
                contentDescription = album.name,
                placeholderIcon = Icons.Rounded.Album,
                modifier = Modifier.fillMaxSize(),
                maxSizePx = 360,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = album.name,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = OsmTokens.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = album.resolvedSubtitle ?: if (album.resolvedCount > 0) "${album.resolvedCount} 首" else ""
        if (sub.isNotBlank()) {
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = OsmTokens.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomePhotoCard(
    photo: PhotoAsset,
    imageUrl: String?,
    scope: OsmPreferenceScope,
    width: Dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(width)
            .aspectRatio(3f / 4f)
            .clip(PhotoCardShape)
            .border(0.8.dp, OsmTokens.Hairline, PhotoCardShape)
            .clickable(onClick = onClick),
    ) {
        OsmRemoteImage(
            url = imageUrl,
            scope = scope,
            contentDescription = photo.filename,
            placeholderIcon = Icons.Rounded.Photo,
            modifier = Modifier.fillMaxSize(),
            maxSizePx = 360,
        )
    }
}
