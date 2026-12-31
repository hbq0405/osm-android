package com.onestopmedia.osm.android.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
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
import kotlinx.coroutines.launch

private enum class MusicTab(val raw: String, val label: String) {
    Recommended("recommended", "推荐"),
    Albums("albums", "专辑"),
    Artists("artists", "歌手"),
    Songs("songs", "歌曲"),
    Videos("videos", "MV"),
    Folders("folders", "文件夹"),
    Playlists("playlists", "歌单"),
}

private data class MusicSortState(
    val sortBy: String = "DateCreated",
    val sortOrder: String = "Descending",
    val shuffleSeed: String? = null,
)

private val MusicSortOptions = listOf(
    "DateCreated" to "最新入库",
    "SortName" to "名称",
    "Random" to "随机",
)

@Composable
fun MusicLibraryScreen(
    appState: OsmAppState,
    libraryId: String,
    libraryTitle: String = "音乐库",
    onBack: (() -> Unit)? = null,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableStateOf(MusicTab.Recommended) }
    var selectedGroup by remember { mutableStateOf<MusicGroup?>(null) }
    var recommended by remember { mutableStateOf<MusicRecommendedResponse?>(null) }
    var fallbackLatestAlbums by remember { mutableStateOf<List<MusicGroup>>(emptyList()) }
    var groups by remember { mutableStateOf<List<MusicGroup>>(emptyList()) }
    var tracks by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<MusicGroup>>(emptyList()) }
    val sortByTab = remember { mutableStateMapOf<MusicTab, MusicSortState>() }
    val currentSort = sortByTab[activeTab] ?: MusicSortState()
    var loading by remember { mutableStateOf(true) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var trackForPlaylist by remember { mutableStateOf<MediaItem?>(null) }

    suspend fun loadContent() {
        loading = true
        runCatching {
            val sort = sortByTab[activeTab] ?: MusicSortState()
            if (selectedGroup != null) {
                val grp = selectedGroup!!
                tracks = session.api.fetchMusicTracks(
                    MusicTrackQuery(
                        parentId = if (activeTab == MusicTab.Playlists) "" else libraryId,
                        tab = activeTab.raw,
                        key = grp.key,
                        sortBy = sort.sortBy,
                        sortOrder = sort.sortOrder,
                        shuffleSeed = sort.shuffleSeed,
                    ),
                ).items
            } else {
                when (activeTab) {
                    MusicTab.Recommended -> {
                        val rec = session.api.fetchMusicRecommended(libraryId)
                        recommended = rec
                        fallbackLatestAlbums = if (rec.resolvedLatestAlbums.isEmpty()) {
                            runCatching {
                                session.api.fetchMusicGroups(
                                    parentId = libraryId,
                                    tab = "albums",
                                    sortBy = "DateCreated",
                                    sortOrder = "Descending",
                                    limit = 16,
                                ).items
                            }.getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                    }
                    MusicTab.Albums, MusicTab.Artists, MusicTab.Folders -> {
                        val resp = session.api.fetchMusicGroups(
                            parentId = libraryId,
                            tab = activeTab.raw,
                            sortBy = sort.sortBy,
                            sortOrder = sort.sortOrder,
                            shuffleSeed = sort.shuffleSeed,
                        )
                        groups = if (activeTab == MusicTab.Folders) resp.resolvedFolders else resp.items
                    }
                    MusicTab.Songs, MusicTab.Videos -> {
                        val resp = session.api.fetchMusicTracks(
                            MusicTrackQuery(
                                parentId = libraryId,
                                tab = activeTab.raw,
                                sortBy = sort.sortBy,
                                sortOrder = sort.sortOrder,
                                shuffleSeed = sort.shuffleSeed,
                            ),
                        )
                        tracks = if (activeTab == MusicTab.Videos && resp.videos.isNotEmpty() && resp.items.isEmpty()) {
                            resp.videos
                        } else {
                            resp.items
                        }
                    }
                    MusicTab.Playlists -> {
                        val fetched = session.api.fetchMusicGroups(
                            parentId = libraryId,
                            tab = "playlists",
                            sortBy = sort.sortBy,
                            sortOrder = sort.sortOrder,
                            limit = 100,
                            shuffleSeed = sort.shuffleSeed,
                        ).resolvedPlaylists
                        playlists = when (sort.sortBy) {
                            "SortName" -> if (sort.sortOrder == "Ascending") {
                                fetched.sortedBy { it.name.lowercase() }
                            } else {
                                fetched.sortedByDescending { it.name.lowercase() }
                            }
                            "Random" -> fetched.shuffled(kotlin.random.Random(sort.shuffleSeed?.toIntOrNull() ?: 0))
                            else -> if (sort.sortOrder == "Ascending") fetched.reversed() else fetched
                        }
                    }
                }
            }
        }
        loading = false
    }

    LaunchedEffect(libraryId, activeTab, selectedGroup, currentSort, ui.homeRefreshRevision) {
        loadContent()
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectedGroup != null) {
                IconButton(onClick = { selectedGroup = null }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                }
            } else if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                }
            }
            Text(
                selectedGroup?.name ?: libraryTitle,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = OsmTokens.TextPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (activeTab == MusicTab.Playlists && selectedGroup == null) {
                IconButton(onClick = { showCreatePlaylist = true }) {
                    Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "新建歌单", tint = accent)
                }
            }
        }

        if (selectedGroup == null) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(MusicTab.entries) { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab; selectedGroup = null },
                        label = { Text(tab.label) },
                    )
                }
            }
        }

        if (selectedGroup == null && activeTab != MusicTab.Recommended) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item(key = "sort_label") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, tint = OsmTokens.TextSecondary, modifier = Modifier.size(16.dp))
                        Text("排序", style = MaterialTheme.typography.labelSmall, color = OsmTokens.TextSecondary)
                    }
                }
                items(MusicSortOptions, key = { it.first }) { (key, label) ->
                    val isSel = currentSort.sortBy == key
                    FilterChip(
                        selected = isSel,
                        onClick = {
                            val seed = if (key == "Random") kotlin.random.Random.nextInt(1, 999_999).toString() else null
                            sortByTab[activeTab] = currentSort.copy(sortBy = key, shuffleSeed = seed)
                        },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
                if (currentSort.sortBy != "Random") {
                    item(key = "sort_order") {
                        val isAsc = currentSort.sortOrder == "Ascending"
                        AssistChip(
                            onClick = {
                                sortByTab[activeTab] = currentSort.copy(
                                    sortOrder = if (isAsc) "Descending" else "Ascending",
                                )
                            },
                            label = {
                                Text(
                                    if (isAsc) "升序 ↑" else "降序 ↓",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accent,
                                )
                            },
                        )
                    }
                }
            }
        }

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = accent)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 156.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (selectedGroup != null || activeTab == MusicTab.Songs || activeTab == MusicTab.Videos) {
                    itemsIndexed(tracks, key = { _, t -> t.id }) { idx, track ->
                        MusicTrackRow(
                            track = track,
                            session = session,
                            onPlay = {
                                if (activeTab == MusicTab.Videos || track.musicVideo == true) {
                                    appState.openVideoPlayer(track.id)
                                } else {
                                    appState.musicController.playTracks(tracks, idx)
                                }
                            },
                            onAddToPlaylist = {
                                scope.launch {
                                    playlists = runCatching { session.api.fetchMusicPlaylists(libraryId) }.getOrDefault(emptyList())
                                    trackForPlaylist = track
                                }
                            },
                            onDelete = if (session.user.canDeleteMedia) {
                                {
                                    scope.launch {
                                        runCatching { session.api.deleteItem(track.id) }
                                            .onSuccess {
                                                appState.showNotice("已删除歌曲")
                                                loadContent()
                                            }
                                    }
                                }
                            } else null,
                        )
                    }
                } else if (activeTab == MusicTab.Recommended) {
                    val rec = recommended
                    val latestAlbums = rec?.resolvedLatestAlbums.orEmpty().ifEmpty { fallbackLatestAlbums }
                    if (latestAlbums.isNotEmpty()) {
                        item(key = "music_rec_latest_header") {
                            OsmSectionHeader(
                                title = "最新专辑",
                                actionLabel = "全部专辑",
                                onActionClick = { activeTab = MusicTab.Albums; selectedGroup = null },
                            )
                        }
                        item(key = "music_rec_latest_row") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(latestAlbums, key = { "latest-album-${it.key.ifBlank { it.name }}" }) { album ->
                                    MusicGroupCard(album, session) {
                                        activeTab = MusicTab.Albums
                                        selectedGroup = album
                                    }
                                }
                            }
                        }
                    }
                    if (rec != null) {
                        val recentTracks = rec.resolvedRecentTracks
                        if (recentTracks.isNotEmpty()) {
                            item(key = "music_rec_recent_header") { OsmSectionHeader(title = "最近听的") }
                            itemsIndexed(recentTracks, key = { _, t -> "recent-${t.id}" }) { idx, track ->
                                MusicTrackRow(
                                    track = track,
                                    session = session,
                                    onPlay = { appState.musicController.playTracks(recentTracks, idx) },
                                    onAddToPlaylist = {
                                        scope.launch {
                                            playlists = runCatching { session.api.fetchMusicPlaylists(libraryId) }.getOrDefault(emptyList())
                                            trackForPlaylist = track
                                        }
                                    },
                                    onDelete = null,
                                )
                            }
                        }
                        if (rec.frequent.isNotEmpty()) {
                            item(key = "music_rec_freq_header") { OsmSectionHeader(title = "常听单曲") }
                            itemsIndexed(rec.frequent, key = { _, t -> "freq-${t.id}" }) { idx, track ->
                                MusicTrackRow(
                                    track = track,
                                    session = session,
                                    onPlay = { appState.musicController.playTracks(rec.frequent, idx) },
                                    onAddToPlaylist = {
                                        scope.launch {
                                            playlists = runCatching { session.api.fetchMusicPlaylists(libraryId) }.getOrDefault(emptyList())
                                            trackForPlaylist = track
                                        }
                                    },
                                    onDelete = null,
                                )
                            }
                        }
                    }
                    if (latestAlbums.isEmpty() && rec?.resolvedRecentTracks.isNullOrEmpty() && rec?.frequent.isNullOrEmpty()) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                Text("暂无音乐推荐内容", color = OsmTokens.TextSecondary)
                            }
                        }
                    }
                } else if (activeTab == MusicTab.Playlists) {
                    items(playlists, key = { it.key }) { pl ->
                        OsmGlassSurface(
                            modifier = Modifier.fillMaxWidth().clickable { selectedGroup = pl },
                            cornerRadius = 16.dp,
                        ) {
                            Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = accent)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pl.name, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold)
                                    Text("${pl.resolvedCount} 首", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            runCatching { session.api.deleteMusicPlaylist(pl.key) }
                                                .onSuccess { loadContent() }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除歌单", tint = OsmTokens.TextSecondary)
                                }
                            }
                        }
                    }
                } else {
                    items(groups, key = { it.key.ifBlank { it.name } }) { group ->
                        OsmGlassSurface(
                            modifier = Modifier.fillMaxWidth().clickable { selectedGroup = group },
                            cornerRadius = 16.dp,
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                val cover = PlaybackAddressResolver.musicArtworkUrl(
                                    group = group,
                                    serverEndpoint = session.resolvedEndpoint,
                                    accessToken = session.accessToken,
                                    maxWidth = 240,
                                )
                                OsmRemoteImage(
                                    url = cover,
                                    scope = session.scope,
                                    contentDescription = group.name,
                                    placeholderIcon = if (activeTab == MusicTab.Artists) Icons.Rounded.Person else Icons.Rounded.Album,
                                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(group.name, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(group.resolvedSubtitle ?: "${group.resolvedCount} 首", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreatePlaylist) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("新建歌单") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("歌单名称") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newPlaylistName.trim()
                        if (name.isNotEmpty()) {
                            showCreatePlaylist = false
                            newPlaylistName = ""
                            scope.launch {
                                runCatching { session.api.createMusicPlaylist(name) }
                                    .onSuccess { loadContent() }
                            }
                        }
                    },
                ) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("取消") } },
        )
    }

    if (trackForPlaylist != null) {
        AlertDialog(
            onDismissRequest = { trackForPlaylist = null },
            title = { Text("添加到歌单") },
            text = {
                Column {
                    if (playlists.isEmpty()) Text("暂无歌单，请先在歌单页创建。")
                    playlists.forEach { pl ->
                        TextButton(
                            onClick = {
                                val t = trackForPlaylist!!
                                trackForPlaylist = null
                                scope.launch {
                                    runCatching { session.api.addToMusicPlaylist(pl.key, t.id) }
                                        .onSuccess { appState.showNotice("已添加到「${pl.name}」") }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(pl.name)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { trackForPlaylist = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun MusicGroupCard(
    group: MusicGroup,
    session: com.onestopmedia.osm.android.state.ActiveSession,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.width(124.dp).clickable(onClick = onClick)) {
        val cover = PlaybackAddressResolver.musicArtworkUrl(
            group = group,
            serverEndpoint = session.resolvedEndpoint,
            accessToken = session.accessToken,
            maxWidth = 320,
        )
        OsmRemoteImage(
            url = cover,
            scope = session.scope,
            contentDescription = group.name,
            placeholderIcon = Icons.Rounded.Album,
            modifier = Modifier.size(124.dp).clip(RoundedCornerShape(14.dp)),
        )
        Spacer(Modifier.height(6.dp))
        Text(group.name, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(group.resolvedSubtitle ?: "${group.resolvedCount} 首", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MusicTrackRow(
    track: MediaItem,
    session: com.onestopmedia.osm.android.state.ActiveSession,
    onPlay: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    OsmGlassSurface(modifier = Modifier.fillMaxWidth().clickable(onClick = onPlay), cornerRadius = 14.dp) {
        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val cover = PlaybackAddressResolver.itemImageUrl(track, session.resolvedEndpoint, session.accessToken, maxWidth = 180)
            OsmRemoteImage(
                url = cover,
                scope = session.scope,
                contentDescription = track.name,
                placeholderIcon = Icons.Rounded.MusicNote,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(track.name, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(track.artists?.joinToString(" / "), track.album).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(sub, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "更多", tint = OsmTokens.TextSecondary)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("添加到歌单") }, onClick = { menuOpen = false; onAddToPlaylist() })
                    if (onDelete != null) {
                        DropdownMenuItem(text = { Text("删除歌曲", color = OsmTokens.Crimson) }, onClick = { menuOpen = false; onDelete() })
                    }
                }
            }
        }
    }
}

@Composable
fun MusicMiniPlayerBar(
    appState: OsmAppState,
    modifier: Modifier = Modifier,
) {
    val ui by appState.uiState.collectAsState()
    val music by appState.musicController.state.collectAsState()
    val session = ui.session ?: return
    val current = music.queueState.currentTrack ?: return
    val accent = LocalOsmTheme.current.accent

    OsmGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clickable { appState.setMusicNowPlayingVisible(true) },
        cornerRadius = 18.dp,
        strongBorder = true,
        tint = accent,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cover = PlaybackAddressResolver.itemImageUrl(current, session.resolvedEndpoint, session.accessToken, maxWidth = 140)
            OsmRemoteImage(
                url = cover,
                scope = session.scope,
                contentDescription = current.name,
                placeholderIcon = Icons.Rounded.MusicNote,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(current.name, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    current.artists?.joinToString(" / ") ?: current.album.orEmpty(),
                    color = OsmTokens.TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { appState.musicController.togglePlayPause() }) {
                Icon(
                    if (music.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "播放/暂停",
                    tint = accent,
                )
            }
            IconButton(onClick = { appState.musicController.playNext() }) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", tint = OsmTokens.TextPrimary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicNowPlayingSheet(
    appState: OsmAppState,
    onDismiss: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val music by appState.musicController.state.collectAsState()
    val session = ui.session ?: return
    val current = music.queueState.currentTrack ?: return
    val accent = LocalOsmTheme.current.accent
    val activeLyricIdx = remember(music.lyrics, music.positionMs) {
        LrcParser.activeLineIndex(music.lyrics, music.positionMs)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = OsmTokens.Canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val cover = PlaybackAddressResolver.itemImageUrl(current, session.resolvedEndpoint, session.accessToken, maxWidth = 512)
            OsmRemoteImage(
                url = cover,
                scope = session.scope,
                contentDescription = current.name,
                placeholderIcon = Icons.Rounded.Album,
                modifier = Modifier.size(210.dp).clip(RoundedCornerShape(22.dp)),
            )
            Text(current.name, style = MaterialTheme.typography.titleLarge, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(current.artists?.joinToString(" / "), current.album).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = OsmTokens.TextSecondary,
            )
            if (music.usingFlacFallback) {
                Text("服务端 FLAC 转码输出中", style = MaterialTheme.typography.labelSmall, color = accent)
            }

            // Synced LRC lyrics view
            if (music.lyrics.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    itemsIndexed(music.lyrics) { idx, line ->
                        val active = idx == activeLyricIdx
                        Text(
                            text = line.text,
                            color = if (active) accent else OsmTokens.TextSecondary,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            style = if (active) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .clickable { appState.musicController.seekTo(line.timeMs) }
                                .padding(vertical = 4.dp),
                        )
                    }
                }
            }

            // Progress Slider
            val dur = music.durationMs.coerceAtLeast(1L)
            Slider(
                value = (music.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                onValueChange = { frac -> appState.musicController.seekTo((frac * dur).toLong()) },
                modifier = Modifier.fillMaxWidth(),
            )

            // Playback controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { appState.musicController.cycleRepeatMode() }) {
                    val icon = when (music.queueState.repeatMode) {
                        MusicRepeatMode.ListLoop -> Icons.Rounded.Repeat
                        MusicRepeatMode.SingleLoop -> Icons.Rounded.RepeatOne
                        MusicRepeatMode.Shuffle -> Icons.Rounded.Shuffle
                    }
                    Icon(icon, contentDescription = music.queueState.repeatMode.label, tint = accent)
                }
                IconButton(onClick = { appState.musicController.playPrevious() }) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一首", tint = OsmTokens.TextPrimary, modifier = Modifier.size(32.dp))
                }
                FloatingActionButton(
                    onClick = { appState.musicController.togglePlayPause() },
                    containerColor = accent,
                ) {
                    Icon(
                        if (music.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "播放/暂停",
                    )
                }
                IconButton(onClick = { appState.musicController.playNext() }) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", tint = OsmTokens.TextPrimary, modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = { appState.musicController.stopAndClear(); onDismiss() }) {
                    Icon(Icons.Rounded.Stop, contentDescription = "停止", tint = OsmTokens.TextSecondary)
                }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
