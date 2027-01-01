package com.onestopmedia.osm.android.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.OsmApiException
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

private sealed interface PendingSubscription {
    data object Movie : PendingSubscription
    data class Seasons(val seasons: List<DiscoverySeason>) : PendingSubscription
}

private data class AcquireOutcome(val title: String, val message: String)

// ==================== Discovery Title Detail Screen (1:1 with iOS OSMDiscoveryTitleView) ====================

@Composable
fun DiscoveryTitleScreen(
    appState: OsmAppState,
    item: DiscoveryItem,
    overridePosterUrl: String?,
    onBack: () -> Unit,
    onOpenLocalItem: (String) -> Unit,
    onOpenResources: (DiscoveryItem, Int?) -> Unit,
    onOpenPerson: (DiscoveryPerson) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    val shownItem = remember(item, ui.discoveryStates) {
        ui.discoveryStates[item.id]?.let { item.copy(state = it) } ?: item
    }

    var series by remember(item.id) { mutableStateOf<DiscoverySeries?>(null) }
    var seasons by remember(item.id) { mutableStateOf<List<DiscoverySeason>>(emptyList()) }
    var seriesError by remember(item.id) { mutableStateOf<String?>(null) }
    var credits by remember(item.id) { mutableStateOf<DiscoveryCredits?>(null) }
    var creditsError by remember(item.id) { mutableStateOf<String?>(null) }

    var pendingConfirmation by remember { mutableStateOf<PendingSubscription?>(null) }
    var isSubscribing by remember { mutableStateOf(false) }
    var subscribeFailure by remember { mutableStateOf<String?>(null) }

    val missingSeasons = remember(seasons) { seasons.filter { it.state.isMissing } }

    suspend fun loadSeries() {
        try {
            val loaded = session.api.fetchDiscoverySeries(item.tmdbId)
            series = loaded
            seasons = loaded.seasons
            seriesError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (series == null) seriesError = e.message ?: "季度加载失败"
        }
    }

    suspend fun loadCredits() {
        try {
            credits = session.api.fetchDiscoveryCredits(item)
            creditsError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            creditsError = e.message ?: "演员加载失败"
        }
    }

    suspend fun performSubscribe(sub: PendingSubscription) {
        if (isSubscribing) return
        val activeSessionId = session.id
        isSubscribing = true
        var done = 0
        try {
            when (sub) {
                PendingSubscription.Movie -> {
                    session.api.subscribe(item)
                    if (appState.uiState.value.session?.id != activeSessionId) return
                    appState.didSubscribeDiscovery(item)
                }
                is PendingSubscription.Seasons -> {
                    for (season in sub.seasons) {
                        session.api.subscribe(item, season)
                        if (appState.uiState.value.session?.id != activeSessionId) return
                        done++
                        seasons = seasons.map { s ->
                            if (s.number == season.number) s.copy(state = s.state.copy(status = SubscriptionStatus.WANTED)) else s
                        }
                        appState.didSubscribeDiscovery(item)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val suffix = if (done > 0) "（前 $done 季已提交）" else ""
            subscribeFailure = "${e.message ?: "提交订阅失败"}$suffix"
        } finally {
            isSubscribing = false
        }
    }

    LaunchedEffect(item.id, ui.discoveryRevision) {
        if (item.kind == DiscoveryKind.Series) loadSeries()
    }

    LaunchedEffect(item.id) {
        if (credits == null) loadCredits()
    }

    val backdropUrl = remember(credits?.backdropPath, session.resolvedEndpoint) {
        PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = credits?.backdropPath,
            serverEndpoint = session.resolvedEndpoint,
            size = "w1280",
            maxWidth = 1280,
        )
    }

    val effectivePosterUrl = remember(overridePosterUrl, item.posterPath, series?.posterPath, session.resolvedEndpoint) {
        overridePosterUrl ?: PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = item.posterPath.ifEmpty { series?.posterPath.orEmpty() },
            serverEndpoint = session.resolvedEndpoint,
            size = "w342",
            maxWidth = 360,
        )
    }

    val resolvedOverview = remember(item.overview, series?.overview, credits?.overview) {
        listOf(item.overview, series?.overview.orEmpty(), credits?.overview.orEmpty())
            .firstOrNull { it.isNotBlank() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Backdrop behind top bar and header
        if (backdropUrl != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
            ) {
                OsmRemoteImage(
                    url = backdropUrl,
                    scope = session.scope,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().alpha(0.45f),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to OsmTokens.Canvas.copy(alpha = 0.25f),
                                    0.55f to OsmTokens.Canvas.copy(alpha = 0.55f),
                                    1.0f to OsmTokens.Canvas,
                                ),
                            ),
                        ),
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Top bar
            item(key = "topbar") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                    }
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = OsmTokens.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Header (Poster + Meta + Overview)
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .width(120.dp)
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(14.dp))
                            .border(0.8.dp, OsmTokens.Hairline, RoundedCornerShape(14.dp))
                            .background(OsmTokens.Surface),
                    ) {
                        OsmRemoteImage(
                            url = effectivePosterUrl,
                            scope = session.scope,
                            contentDescription = item.title,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = OsmTokens.TextPrimary,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (item.year.isEmpty()) item.kind.label else "${item.kind.label} · ${item.year}",
                                style = MaterialTheme.typography.labelMedium,
                                color = OsmTokens.TextSecondary,
                            )
                            item.voteAverage?.let { vote ->
                                Text(
                                    text = String.format(Locale.ROOT, "TMDb %.1f", vote),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = OsmTokens.Amber,
                                )
                            }
                        }
                        shownItem.state.label?.let { label ->
                            DiscoveryStateLabel(
                                label = label,
                                isInLibrary = shownItem.state.isInLibrary,
                                accent = accent,
                            )
                        }
                        if (!resolvedOverview.isNullOrBlank()) {
                            Text(
                                text = resolvedOverview,
                                style = MaterialTheme.typography.bodySmall,
                                color = OsmTokens.TextSecondary,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Action Buttons (Open in Library / Subscribe Movie / Find Resources)
            item(key = "actions") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // When opened from library detail, overridePosterUrl != null so back goes there
                    val localMediaId = shownItem.state.mediaItemId
                    if (overridePosterUrl == null && localMediaId != null) {
                        DiscoveryActionButton(
                            title = "在媒体库中打开",
                            icon = Icons.Rounded.PlayCircle,
                            isProminent = true,
                            enabled = true,
                            accent = accent,
                            onClick = { onOpenLocalItem(localMediaId) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (item.kind == DiscoveryKind.Movie && !shownItem.state.isInLibrary) {
                            val missing = shownItem.state.isMissing
                            DiscoveryActionButton(
                                title = if (missing) "订阅" else shownItem.state.label.orEmpty(),
                                icon = if (missing) Icons.Rounded.Add else Icons.Rounded.Check,
                                isProminent = missing,
                                enabled = !isSubscribing && missing,
                                accent = accent,
                                onClick = { pendingConfirmation = PendingSubscription.Movie },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        DiscoveryActionButton(
                            title = if (item.kind == DiscoveryKind.Movie) "找资源" else "找全剧资源",
                            icon = Icons.Rounded.CloudDownload,
                            isProminent = false,
                            enabled = true,
                            accent = accent,
                            onClick = { onOpenResources(item, null) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Cast Row
            if (creditsError != null || credits == null || credits!!.cast.isNotEmpty()) {
                item(key = "cast_row") {
                    if (creditsError != null) {
                        DiscoveryErrorRow(
                            message = "演员加载失败：$creditsError",
                            onRetry = { scope.launch { loadCredits() } },
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "演员",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = OsmTokens.TextPrimary,
                            )
                            Box(
                                modifier = Modifier.fillMaxWidth().height(114.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val cast = credits?.cast
                                if (cast == null) {
                                    CircularProgressIndicator(color = accent, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                } else {
                                    LazyRow(
                                        modifier = Modifier.fillMaxSize(),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        items(cast, key = { it.id }) { person ->
                                            val avatarUrl = PlaybackAddressResolver.discoveryImageUrl(
                                                rawPathOrUrl = person.profilePath,
                                                serverEndpoint = session.resolvedEndpoint,
                                                size = "w185",
                                                maxWidth = 180,
                                            )
                                            Column(
                                                modifier = Modifier
                                                    .width(78.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable { onOpenPerson(person) },
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                DiscoveryPersonAvatar(
                                                    url = avatarUrl,
                                                    scope = session.scope,
                                                    name = person.name,
                                                    size = 68.dp,
                                                )
                                                Text(
                                                    person.name,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = OsmTokens.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (person.character.isNotEmpty()) {
                                                    Text(
                                                        person.character,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = OsmTokens.TextSecondary,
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
                    }
                }
            }

            // Series Seasons List
            if (item.kind == DiscoveryKind.Series) {
                item(key = "seasons_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "季度",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = OsmTokens.TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        if (missingSeasons.size > 1) {
                            TextButton(
                                onClick = { pendingConfirmation = PendingSubscription.Seasons(missingSeasons) },
                                enabled = !isSubscribing,
                            ) {
                                Text("订阅全部缺失季", color = accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                when {
                    seriesError != null -> item(key = "seasons_error") {
                        DiscoveryErrorRow(
                            message = seriesError!!,
                            onRetry = { scope.launch { loadSeries() } },
                        )
                    }
                    series == null -> item(key = "seasons_loading") {
                        Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp)
                        }
                    }
                    seasons.isEmpty() -> item(key = "seasons_empty") {
                        Text("暂无可订阅的季度", style = MaterialTheme.typography.bodySmall, color = OsmTokens.TextSecondary)
                    }
                    else -> items(seasons, key = { "season-${it.number}" }) { season ->
                        DiscoverySeasonRow(
                            season = season,
                            serverEndpoint = session.resolvedEndpoint,
                            scope = session.scope,
                            accent = accent,
                            isSubscribing = isSubscribing,
                            onSubscribe = { pendingConfirmation = PendingSubscription.Seasons(listOf(season)) },
                            onFindResources = { onOpenResources(item, season.number) },
                        )
                    }
                }
            }
        }
    }

    // Subscription Confirmation Alert
    pendingConfirmation?.let { sub ->
        val message = when (sub) {
            PendingSubscription.Movie -> "订阅《${item.title}》，服务器会按订阅规则自动获取资源。"
            is PendingSubscription.Seasons -> {
                val list = sub.seasons.joinToString("、") { "第 ${it.number} 季" }
                "订阅《${item.title}》$list，服务器会按订阅规则自动获取资源。"
            }
        }
        AlertDialog(
            onDismissRequest = { pendingConfirmation = null },
            containerColor = OsmTokens.SurfaceRaised,
            title = { Text("确认订阅", color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(message, color = OsmTokens.TextSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirmation = null
                        scope.launch { performSubscribe(sub) }
                    },
                ) {
                    Text("订阅", color = accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirmation = null }) { Text("取消") }
            },
        )
    }

    // Subscription Failure Alert
    subscribeFailure?.let { msg ->
        AlertDialog(
            onDismissRequest = { subscribeFailure = null },
            containerColor = OsmTokens.SurfaceRaised,
            title = { Text("订阅失败", color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(msg, color = OsmTokens.TextSecondary) },
            confirmButton = {
                TextButton(onClick = { subscribeFailure = null }) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun DiscoveryActionButton(
    title: String,
    icon: ImageVector,
    isProminent: Boolean,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentAlpha = if (enabled) 1f else 0.55f
    OsmGlassSurface(
        modifier = modifier
            .alpha(contentAlpha)
            .clickable(enabled = enabled, onClick = onClick),
        cornerRadius = 999.dp,
        tint = if (isProminent) accent else null,
        strongBorder = isProminent,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isProminent) Modifier.background(accent) else Modifier)
                .padding(horizontal = 16.dp, vertical = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isProminent) Color(0xFF061612) else OsmTokens.TextPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (isProminent) Color(0xFF061612) else OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DiscoverySeasonRow(
    season: DiscoverySeason,
    serverEndpoint: String,
    scope: OsmPreferenceScope,
    accent: Color,
    isSubscribing: Boolean,
    onSubscribe: () -> Unit,
    onFindResources: () -> Unit,
) {
    val posterUrl = remember(season.posterPath, serverEndpoint) {
        PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = season.posterPath,
            serverEndpoint = serverEndpoint,
            size = "w185",
            maxWidth = 180,
        )
    }

    OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(OsmTokens.Surface),
            ) {
                OsmRemoteImage(
                    url = posterUrl,
                    scope = scope,
                    contentDescription = season.name,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = season.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${season.episodeCount?.toString() ?: "?"} 集 · ${season.airDate.ifEmpty { "日期待定" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OsmTokens.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                season.state.label?.let { label ->
                    DiscoveryStateLabel(
                        label = label,
                        isInLibrary = season.state.isInLibrary,
                        accent = accent,
                    )
                }
            }
            if (season.state.isMissing) {
                OutlinedButton(
                    onClick = onSubscribe,
                    enabled = !isSubscribing,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("订阅", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
                }
            }
            OsmGlassSurface(
                modifier = Modifier.size(38.dp).clickable(onClick = onFindResources),
                cornerRadius = 999.dp,
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = "找第 ${season.number} 季的资源",
                        tint = OsmTokens.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun DiscoveryPersonAvatar(
    url: String?,
    scope: OsmPreferenceScope,
    name: String,
    size: Dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(OsmTokens.SurfaceRaised)
            .border(1.dp, OsmTokens.Hairline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name.take(1).uppercase(),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = OsmTokens.TextSecondary,
        )
        if (!url.isNullOrBlank()) {
            OsmRemoteImage(
                url = url,
                scope = scope,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

// ==================== Discovery Person Works Screen (1:1 with iOS OSMDiscoveryPersonView) ====================

@Composable
fun DiscoveryPersonScreen(
    appState: OsmAppState,
    person: DiscoveryPerson,
    onBack: () -> Unit,
    onOpenLocalItem: (String) -> Unit,
    onOpenDiscoveryTitle: (DiscoveryItem) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var loaded by remember(person.id) { mutableStateOf<DiscoveryPersonWorks?>(null) }
    var errorMessage by remember(person.id) { mutableStateOf<String?>(null) }
    var isBioExpanded by remember(person.id) { mutableStateOf(false) }

    suspend fun loadWorks() {
        try {
            val found = session.api.fetchDiscoveryWorks(person.id)
            appState.didLoadDiscovery(found.works)
            loaded = found
            errorMessage = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorMessage = e.message ?: "作品加载失败"
        }
    }

    LaunchedEffect(person.id) {
        if (loaded == null) loadWorks()
    }

    val avatarPath = person.profilePath.ifEmpty { loaded?.profilePath.orEmpty() }
    val avatarUrl = remember(avatarPath, session.resolvedEndpoint) {
        PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = avatarPath,
            serverEndpoint = session.resolvedEndpoint,
            size = "h632",
            maxWidth = 360,
        )
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 112.dp),
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 108.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "topbar") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                }
                Text(
                    person.name,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }, key = "profile_header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                DiscoveryPersonAvatar(
                    url = avatarUrl,
                    scope = session.scope,
                    name = person.name,
                    size = 96.dp,
                )
                Text(
                    person.name,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                )
            }
        }

        val bio = loaded?.biography.orEmpty()
        if (bio.isNotBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "bio") {
                Text(
                    text = bio,
                    style = MaterialTheme.typography.bodySmall,
                    color = OsmTokens.TextSecondary,
                    maxLines = if (isBioExpanded) Int.MAX_VALUE else 5,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { isBioExpanded = !isBioExpanded }
                        .padding(vertical = 2.dp),
                )
            }
        }

        when {
            errorMessage != null -> item(span = { GridItemSpan(maxLineSpan) }, key = "err") {
                DiscoveryErrorRow(
                    message = errorMessage!!,
                    onRetry = { scope.launch { loadWorks() } },
                )
            }
            loaded == null -> item(span = { GridItemSpan(maxLineSpan) }, key = "loading") {
                Box(modifier = Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent)
                }
            }
            loaded!!.works.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                DiscoveryEmptyState(icon = Icons.Rounded.MovieFilter, title = "没有找到作品")
            }
            else -> items(loaded!!.works, key = { it.id }) { raw ->
                val displayed = ui.discoveryStates[raw.id]?.let { raw.copy(state = it) } ?: raw
                DiscoveryCard(
                    item = displayed,
                    serverEndpoint = session.resolvedEndpoint,
                    scope = session.scope,
                    accent = accent,
                    onClick = {
                        val localId = displayed.state.mediaItemId
                        if (localId != null) onOpenLocalItem(localId) else onOpenDiscoveryTitle(displayed)
                    },
                    onOpenDiscoveryMenu = { onOpenDiscoveryTitle(displayed) },
                )
            }
        }
    }
}

// ==================== Cloud Resources Screen (1:1 with iOS OSMCloudResourcesView) ====================

private const val RESOURCE_PREVIEW_COUNT = 5

@Composable
fun CloudResourcesScreen(
    appState: OsmAppState,
    item: DiscoveryItem,
    season: Int?,
    onBack: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var results by remember(item.id, season) { mutableStateOf<Map<ResourceSource, ResourceResults>>(emptyMap()) }
    var errors by remember(item.id, season) { mutableStateOf<Map<ResourceSource, String>>(emptyMap()) }
    var expandedSources by remember(item.id, season) { mutableStateOf<Set<ResourceSource>>(emptySet()) }
    var showsRejected by remember(item.id, season) { mutableStateOf(false) }

    var chosen by remember { mutableStateOf<CloudResource?>(null) }
    var submittingId by remember { mutableStateOf<String?>(null) }
    var submittedIds by remember(item.id, season) { mutableStateOf<Set<String>>(emptySet()) }
    var outcome by remember { mutableStateOf<AcquireOutcome?>(null) }

    suspend fun loadSource(source: ResourceSource) {
        errors = errors - source
        try {
            val loaded = session.api.fetchResources(source, item, season)
            results = results + (source to loaded)
            errors = errors - source
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors = errors + (source to (e.message ?: "搜索失败"))
        }
    }

    suspend fun acquire(resource: CloudResource) {
        if (submittingId != null || resource.id in submittedIds) return
        val activeSessionId = session.id
        submittingId = resource.id
        try {
            val acq = session.api.acquireResource(resource, item, season)
            if (appState.uiState.value.session?.id != activeSessionId) return
            submittedIds = submittedIds + resource.id
            val runId = acq.runId
            outcome = when {
                runId != null && runId > 0 -> {
                    appState.trackAcquireRun(runId, item)
                    AcquireOutcome(
                        title = "已提交",
                        message = "服务器正在获取，入库或失败时会在 App 内提醒。",
                    )
                }
                resource.source == ResourceSource.Pt -> {
                    val dl = acq.downloader?.takeIf { it.isNotBlank() }?.let { "「$it」" }.orEmpty()
                    AcquireOutcome(
                        title = "已推送到下载器$dl",
                        message = "下载完成后自动整理入库。",
                    )
                }
                else -> AcquireOutcome(
                    title = "已提交",
                    message = "服务器正在获取。",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OsmApiException.TransportError) {
            // Transport timeout/disconnect: request may have arrived; do not call it a failure.
            outcome = AcquireOutcome(
                title = "没有收到服务器的答复",
                message = "${e.message ?: "连接中断"}\n任务可能已经提交，重试前请先确认。",
            )
        } catch (e: Exception) {
            outcome = AcquireOutcome(
                title = "获取失败",
                message = e.message ?: "请求失败",
            )
        } finally {
            submittingId = null
        }
    }

    // Concurrently query all 4 sources on entry
    LaunchedEffect(item.id, season, session.id) {
        coroutineScope {
            for (source in ResourceSource.entries) {
                if (results[source] == null) {
                    launch { loadSource(source) }
                }
            }
        }
    }

    val pageTitle = season?.let { "${item.title} 第 $it 季" } ?: item.title

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "topbar") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                }
                Text(
                    text = pageTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        for (source in ResourceSource.entries) {
            val resResult = results[source]
            val err = errors[source]
            val all = resResult?.resources.orEmpty()
            val rejectedCount = all.count { it.rejection != null }
            val visibleResources = if (showsRejected) all else all.filter { it.rejection == null }
            val shown = if (source in expandedSources) visibleResources else visibleResources.take(RESOURCE_PREVIEW_COUNT)

            item(key = "header_${source.rawValue}") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = source.label,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = OsmTokens.TextPrimary,
                    )
                    if (resResult != null && visibleResources.isNotEmpty()) {
                        Text(
                            text = "${visibleResources.size} 个",
                            style = MaterialTheme.typography.labelSmall,
                            color = OsmTokens.TextSecondary,
                        )
                    }
                }
            }

            when {
                err != null -> item(key = "err_${source.rawValue}") {
                    DiscoveryErrorRow(
                        message = err,
                        onRetry = { scope.launch { loadSource(source) } },
                    )
                }
                resResult == null -> item(key = "loading_${source.rawValue}") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 6.dp),
                    ) {
                        CircularProgressIndicator(color = accent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("正在搜索…", style = MaterialTheme.typography.bodySmall, color = OsmTokens.TextSecondary)
                    }
                }
                visibleResources.isEmpty() -> item(key = "empty_${source.rawValue}") {
                    Text(
                        text = resResult.disabledReason ?: "没有找到资源",
                        style = MaterialTheme.typography.bodySmall,
                        color = OsmTokens.TextSecondary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }

            items(shown, key = { it.id }) { resource ->
                CloudResourceCard(
                    resource = resource,
                    accent = accent,
                    isSubmitting = submittingId == resource.id,
                    isSubmitted = resource.id in submittedIds,
                    enabled = submittingId == null && resource.id !in submittedIds,
                    onClick = { chosen = resource },
                )
            }

            if (shown.size < visibleResources.size) {
                item(key = "expand_${source.rawValue}") {
                    TextButton(onClick = { expandedSources = expandedSources + source }) {
                        Text("显示全部 ${visibleResources.size} 个", color = accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (rejectedCount > 0) {
                item(key = "rejected_${source.rawValue}") {
                    TextButton(
                        onClick = {
                            showsRejected = !showsRejected
                            if (showsRejected) expandedSources = expandedSources + source
                        },
                    ) {
                        Text(
                            if (showsRejected) "隐藏被规则过滤的种子" else "显示被规则过滤的 $rejectedCount 个种子",
                            color = OsmTokens.TextSecondary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }

    // Acquire Confirmation Dialog
    chosen?.let { resource ->
        val confirmationText = remember(resource) {
            buildList {
                add(resource.title)
                if (resource.tags.isNotEmpty()) {
                    add(resource.tags.joinToString(" · ") { it.text })
                }
                addAll(resource.warnings)
                resource.rejection?.let { add("服务器的规则过滤了它：$it。") }
                add(
                    if (resource.source == ResourceSource.Pt) {
                        "将推送到服务器的下载器，下载完成后自动入库。"
                    } else {
                        "服务器会获取并入库，可能消耗资源积分。"
                    },
                )
            }.joinToString("\n")
        }
        AlertDialog(
            onDismissRequest = { chosen = null },
            containerColor = OsmTokens.SurfaceRaised,
            title = { Text("确认获取", color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(confirmationText, color = OsmTokens.TextSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        chosen = null
                        scope.launch { acquire(resource) }
                    },
                ) {
                    Text("获取", color = accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { chosen = null }) { Text("取消") }
            },
        )
    }

    // Outcome Dialog
    outcome?.let { out ->
        AlertDialog(
            onDismissRequest = { outcome = null },
            containerColor = OsmTokens.SurfaceRaised,
            title = { Text(out.title, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(out.message, color = OsmTokens.TextSecondary) },
            confirmButton = {
                TextButton(onClick = { outcome = null }) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun CloudResourceCard(
    resource: CloudResource,
    accent: Color,
    isSubmitting: Boolean,
    isSubmitted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tagsAnnotated = remember(resource.tags) {
        buildAnnotatedString {
            resource.tags.forEachIndexed { idx, tag ->
                if (idx > 0) {
                    withStyle(SpanStyle(color = OsmTokens.TextSecondary)) { append(" · ") }
                }
                val color = when (tag.tone) {
                    CloudResource.Tone.Plain -> OsmTokens.TextSecondary
                    CloudResource.Tone.Good -> OsmTokens.Emerald
                    CloudResource.Tone.Info -> OsmTokens.Sky
                    CloudResource.Tone.Warning -> OsmTokens.Amber
                }
                withStyle(SpanStyle(color = color)) { append(tag.text) }
            }
        }
    }

    OsmGlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
        cornerRadius = 16.dp,
    ) {
        Row(
            modifier = Modifier.padding(13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = resource.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = OsmTokens.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (resource.tags.isNotEmpty()) {
                    Text(
                        text = tagsAnnotated,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (resource.detail.isNotEmpty()) {
                    Text(
                        text = resource.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = OsmTokens.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                resource.rejection?.let { rej ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Rounded.FilterAltOff,
                            contentDescription = null,
                            tint = OsmTokens.Crimson,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "已过滤：$rej",
                            style = MaterialTheme.typography.labelSmall,
                            color = OsmTokens.Crimson,
                        )
                    }
                }
            }
            when {
                isSubmitting -> CircularProgressIndicator(color = accent, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                isSubmitted -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                    Text("已提交", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = accent)
                }
                else -> Icon(
                    Icons.Rounded.CloudDownload,
                    contentDescription = "获取资源",
                    tint = OsmTokens.TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
