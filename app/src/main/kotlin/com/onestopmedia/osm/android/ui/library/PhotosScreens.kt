package com.onestopmedia.osm.android.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.PhotoAsset
import com.onestopmedia.osm.core.model.PhotoDetailResponse
import com.onestopmedia.osm.core.model.PhotoPerson
import com.onestopmedia.osm.core.model.PhotoPlace
import com.onestopmedia.osm.core.model.PhotoTimelineMonth
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.delay

private enum class PhotoTab(val label: String) {
    All("全部照片"),
    Timeline("时间轴"),
    People("人物"),
    Places("地点"),
}

@Composable
fun PhotosLibraryScreen(
    appState: OsmAppState,
    libraryId: Int?,
    title: String,
    onBack: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent

    var activeTab by remember { mutableStateOf(PhotoTab.All) }
    var photos by remember { mutableStateOf<List<PhotoAsset>>(emptyList()) }
    var timeline by remember { mutableStateOf<List<PhotoTimelineMonth>>(emptyList()) }
    var people by remember { mutableStateOf<List<PhotoPerson>>(emptyList()) }
    var places by remember { mutableStateOf<List<PhotoPlace>>(emptyList()) }
    var filterMonth by remember { mutableStateOf<PhotoTimelineMonth?>(null) }
    var filterPerson by remember { mutableStateOf<PhotoPerson?>(null) }
    var filterPlace by remember { mutableStateOf<PhotoPlace?>(null) }
    var loading by remember { mutableStateOf(true) }
    var viewerStartIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(libraryId, activeTab, filterMonth, filterPerson, filterPlace) {
        loading = true
        when (activeTab) {
            PhotoTab.All -> {
                val range = filterMonth?.dateRange()
                photos = runCatching {
                    session.api.fetchPhotos(
                        libraryId = libraryId,
                        personId = filterPerson?.id,
                        country = filterPlace?.country,
                        admin1 = filterPlace?.admin1,
                        place = filterPlace?.city ?: filterPlace?.name?.takeIf { it.isNotBlank() },
                        dateFrom = range?.first,
                        dateTo = range?.second,
                        limit = 120,
                    ).items
                }.getOrDefault(emptyList())
            }
            PhotoTab.Timeline -> {
                timeline = runCatching { session.api.fetchPhotoTimeline(libraryId).resolvedMonths }.getOrDefault(emptyList())
            }
            PhotoTab.People -> {
                people = runCatching { session.api.fetchPhotoPeople(libraryId).resolvedPeople }.getOrDefault(emptyList())
            }
            PhotoTab.Places -> {
                places = runCatching { session.api.fetchPhotoPlaces(libraryId).resolvedPlaces }.getOrDefault(emptyList())
            }
        }
        loading = false
    }

    if (viewerStartIndex != null && photos.isNotEmpty()) {
        PhotoFullScreenViewer(
            appState = appState,
            photos = photos,
            initialIndex = viewerStartIndex!!,
            onClose = { viewerStartIndex = null },
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = OsmTokens.TextPrimary)
                val activeSub = filterMonth?.month ?: filterPerson?.displayName ?: filterPlace?.displayTitle
                if (!activeSub.isNullOrBlank()) {
                    Text(activeSub, style = MaterialTheme.typography.labelSmall, color = accent)
                }
            }
            if (filterMonth != null || filterPerson != null || filterPlace != null) {
                TextButton(onClick = { filterMonth = null; filterPerson = null; filterPlace = null }) {
                    Text("清除筛选")
                }
            }
            if (photos.isNotEmpty()) {
                IconButton(onClick = { viewerStartIndex = 0 }) {
                    Icon(Icons.Rounded.Slideshow, contentDescription = "幻灯片播放", tint = accent)
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(PhotoTab.entries) { tab ->
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(tab.label) },
                )
            }
        }

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = accent)
            }
        } else {
            when (activeTab) {
                PhotoTab.All -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(110.dp),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(photos, key = { _, p -> p.id }) { idx, photo ->
                        val url = PlaybackAddressResolver.photoImageUrl(
                            photoId = photo.id,
                            serverEndpoint = session.resolvedEndpoint,
                            accessToken = session.accessToken,
                            userId = session.user.id,
                            size = "small",
                        )
                        OsmRemoteImage(
                            url = url,
                            scope = session.scope,
                            contentDescription = photo.displayFilename,
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { viewerStartIndex = idx },
                            maxSizePx = 360,
                        )
                    }
                }

                PhotoTab.Timeline -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(timeline, key = { it.month }) { month ->
                        OsmGlassSurface(
                            modifier = Modifier.fillMaxWidth().clickable {
                                filterMonth = month
                                filterPerson = null
                                filterPlace = null
                                activeTab = PhotoTab.All
                            },
                            cornerRadius = 16.dp,
                        ) {
                            Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                val cover = month.coverAssetId?.let {
                                    PlaybackAddressResolver.photoImageUrl(
                                        photoId = it,
                                        serverEndpoint = session.resolvedEndpoint,
                                        accessToken = session.accessToken,
                                        userId = session.user.id,
                                        size = "small",
                                    )
                                }
                                OsmRemoteImage(
                                    url = cover,
                                    scope = session.scope,
                                    contentDescription = month.month,
                                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)),
                                    maxSizePx = 240,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(month.month, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold)
                                    Text("${month.count} 张照片", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                            }
                        }
                    }
                }

                PhotoTab.People -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(116.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(people, key = { _, p -> p.id }) { _, person ->
                        Column(
                            modifier = Modifier.clickable {
                                filterPerson = person
                                filterMonth = null
                                filterPlace = null
                                activeTab = PhotoTab.All
                            },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val cover = PlaybackAddressResolver.photoPersonAvatarUrl(
                                person = person,
                                serverEndpoint = session.resolvedEndpoint,
                                accessToken = session.accessToken,
                                userId = session.user.id,
                            )
                            OsmRemoteImage(
                                url = cover,
                                scope = session.scope,
                                contentDescription = person.displayName,
                                placeholderIcon = Icons.Rounded.Person,
                                modifier = Modifier.size(96.dp).clip(RoundedCornerShape(48.dp)),
                                maxSizePx = 280,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(person.displayName, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodySmall)
                            Text("${person.photoCount} 张", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                PhotoTab.Places -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(places, key = { "${it.country.orEmpty()}|${it.admin1.orEmpty()}|${it.city.orEmpty()}|${it.name}" }) { place ->
                        OsmGlassSurface(
                            modifier = Modifier.fillMaxWidth().clickable {
                                filterPlace = place
                                filterMonth = null
                                filterPerson = null
                                activeTab = PhotoTab.All
                            },
                            cornerRadius = 16.dp,
                        ) {
                            Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                val cover = place.coverAssetId?.let {
                                    PlaybackAddressResolver.photoImageUrl(
                                        photoId = it,
                                        serverEndpoint = session.resolvedEndpoint,
                                        accessToken = session.accessToken,
                                        userId = session.user.id,
                                        size = "small",
                                    )
                                }
                                if (cover != null) {
                                    OsmRemoteImage(
                                        url = cover,
                                        scope = session.scope,
                                        contentDescription = place.displayTitle,
                                        placeholderIcon = Icons.Rounded.LocationOn,
                                        modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),
                                        maxSizePx = 240,
                                    )
                                } else {
                                    Icon(Icons.Rounded.LocationOn, contentDescription = null, tint = accent)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(place.displayTitle, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold)
                                    val sub = listOfNotNull(place.displaySubtitle, "${place.count} 张照片").joinToString(" · ")
                                    Text(sub, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PhotoFullScreenViewer(
    appState: OsmAppState,
    photos: List<PhotoAsset>,
    initialIndex: Int,
    onClose: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val pagerState = rememberPagerState(initialPage = initialIndex.coerceIn(0, photos.lastIndex)) { photos.size }
    var useOriginal by remember { mutableStateOf(false) }
    var slideshowPlaying by remember { mutableStateOf(false) }
    var showExif by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<PhotoDetailResponse?>(null) }

    val currentPhoto = photos[pagerState.currentPage]

    LaunchedEffect(slideshowPlaying, pagerState.currentPage) {
        if (slideshowPlaying && photos.size > 1) {
            delay(4_000L)
            pagerState.animateScrollToPage((pagerState.currentPage + 1) % photos.size)
        }
    }

    LaunchedEffect(currentPhoto.id, showExif) {
        if (showExif) {
            detail = runCatching { session.api.fetchPhotoDetail(currentPhoto.id) }.getOrNull()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val asset = photos[page]
            var scale by remember(page) { mutableFloatStateOf(1f) }
            val url = PlaybackAddressResolver.photoImageUrl(
                photoId = asset.id,
                serverEndpoint = session.resolvedEndpoint,
                accessToken = session.accessToken,
                userId = session.user.id,
                size = if (useOriginal) "original" else "preview",
            )
            OsmRemoteImage(
                url = url,
                scope = session.scope,
                contentDescription = asset.displayFilename,
                contentScale = ContentScale.Fit,
                maxSizePx = if (useOriginal) null else 1600,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(page) {
                        detectTransformGestures { _, _, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                        }
                    }
                    .graphicsLayer(scaleX = scale, scaleY = scale),
            )
        }

        // Top controls
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .background(Color.Black.copy(alpha = 0.52f))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "关闭", tint = Color.White)
            }
            Text(
                "${pagerState.currentPage + 1} / ${photos.size}",
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { useOriginal = !useOriginal }) {
                Text(if (useOriginal) "原图" else "查看原图", color = LocalOsmTheme.current.accent)
            }
            IconButton(onClick = { slideshowPlaying = !slideshowPlaying }) {
                Icon(
                    if (slideshowPlaying) Icons.Rounded.Pause else Icons.Rounded.Slideshow,
                    contentDescription = "幻灯片",
                    tint = Color.White,
                )
            }
            IconButton(onClick = { showExif = !showExif }) {
                Icon(Icons.Rounded.Info, contentDescription = "EXIF", tint = Color.White)
            }
        }

        if (showExif) {
            val asset = detail?.asset ?: currentPhoto
            OsmGlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
                cornerRadius = 18.dp,
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(asset.displayFilename, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold)
                    asset.takenAt?.let { Text("拍摄时间：$it", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall) }
                    asset.locationDisplay?.let { Text("拍摄地点：$it", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall) }
                    val camera = listOfNotNull(asset.cameraMake, asset.cameraModel, asset.lensModel).joinToString(" ")
                    if (camera.isNotBlank()) Text("相机：$camera", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                    val spec = listOfNotNull(
                        asset.focalLength?.let { "${it}mm" },
                        asset.aperture?.let { "f/$it" },
                        asset.exposureTime?.let { "${it}s" },
                        asset.iso?.let { "ISO $it" },
                    ).joinToString(" · ")
                    if (spec.isNotBlank()) Text("参数：$spec", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
