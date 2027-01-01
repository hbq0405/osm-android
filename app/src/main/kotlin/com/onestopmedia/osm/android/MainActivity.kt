package com.onestopmedia.osm.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.android.ui.admin.PreferencesScreen
import com.onestopmedia.osm.android.ui.admin.ProfileAndManageScreen
import com.onestopmedia.osm.android.ui.auth.AccountSwitcherSheet
import com.onestopmedia.osm.android.ui.auth.LoginScreen
import com.onestopmedia.osm.android.ui.detail.MediaDetailScreen
import com.onestopmedia.osm.android.ui.detail.PersonDetailScreen
import com.onestopmedia.osm.android.ui.discover.CloudResourcesScreen
import com.onestopmedia.osm.android.ui.discover.DiscoverScreen
import com.onestopmedia.osm.android.ui.discover.DiscoveryPersonScreen
import com.onestopmedia.osm.android.ui.discover.DiscoveryTitleScreen
import com.onestopmedia.osm.android.ui.discover.GlobalSearchSheet
import com.onestopmedia.osm.android.ui.home.HomeScreen
import com.onestopmedia.osm.android.ui.library.LibraryBrowserScreen
import com.onestopmedia.osm.android.ui.library.LibraryGroupScreen
import com.onestopmedia.osm.android.ui.library.LibraryHubScreen
import com.onestopmedia.osm.android.ui.library.PhotosLibraryScreen
import com.onestopmedia.osm.android.ui.music.MusicLibraryScreen
import com.onestopmedia.osm.android.ui.music.MusicMiniPlayerBar
import com.onestopmedia.osm.android.ui.music.MusicNowPlayingSheet
import com.onestopmedia.osm.android.ui.player.FullScreenPlayerScreen
import com.onestopmedia.osm.android.ui.update.AppUpdateDialog
import com.onestopmedia.osm.android.ui.webbridge.AdminWebBridgeScreen
import com.onestopmedia.osm.core.model.DiscoveryItem
import com.onestopmedia.osm.core.model.DiscoveryPerson
import com.onestopmedia.osm.core.network.OsmApiClient
import com.onestopmedia.osm.designsystem.*
import com.onestopmedia.osm.player.OsmPipController
import com.onestopmedia.osm.player.OsmPlayerSession
import kotlinx.coroutines.delay
import java.net.URLDecoder
import java.net.URLEncoder

class MainActivity : ComponentActivity() {
    private lateinit var appState: OsmAppState
    private val inPipMode = mutableStateOf(false)
    private var activePipSession: OsmPlayerSession? = null

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != OsmPipController.ACTION_PIP_CONTROL) return
            when (intent.getIntExtra(OsmPipController.EXTRA_CONTROL_TYPE, 0)) {
                OsmPipController.CONTROL_TOGGLE_PLAY -> activePipSession?.togglePlayPause()
                OsmPipController.CONTROL_NEXT -> activePipSession?.playNextEpisode()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        appState = OsmAppState(applicationContext).also { it.bootstrap() }

        ContextCompat.registerReceiver(
            this,
            pipControlReceiver,
            IntentFilter(OsmPipController.ACTION_PIP_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        setContent {
            val ui by appState.uiState.collectAsState()
            val pip by inPipMode

            OsmTheme(accentColor = ui.accentColor, pureBlack = ui.pureBlackMode) {
                OsmAmbientBackdrop {
                    when {
                        ui.isBootstrapping -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                OsmBrandReelIcon(size = 56.dp, tint = ui.accentColor)
                                CircularProgressIndicator(color = ui.accentColor)
                                Text("正在连接 OSM 媒体中心…", color = OsmTokens.TextSecondary)
                            }
                        }
                        !ui.isLoggedIn -> LoginScreen(
                            appState = appState,
                            initialServerUrl = ui.addAccountInitialServer,
                            initialUsername = ui.addAccountInitialUsername,
                        )
                        else -> key(ui.sessionNonce) {
                            OsmMainShell(
                                appState = appState,
                                isInPipMode = pip,
                                onRequestPip = { playerSession ->
                                    activePipSession = playerSession
                                    enterPipForSession(playerSession)
                                },
                            )
                        }
                    }

                    // Global OTA self-update dialog
                    AppUpdateDialog(appState = appState)

                    // Global action notice toast banner
                    ui.actionNotice?.let { notice ->
                        OsmGlassSurface(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 12.dp),
                            cornerRadius = 20.dp,
                            strongBorder = true,
                        ) {
                            Text(
                                notice,
                                color = OsmTokens.TextPrimary,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::appState.isInitialized) {
            appState.onHostResumed(this)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val session = activePipSession
        if (appState.uiState.value.activeVideoLaunch != null && session != null && session.state.value.isPlaying) {
            enterPipForSession(session)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode.value = isInPictureInPictureMode
    }

    private fun enterPipForSession(session: OsmPlayerSession) {
        val st = session.state.value
        val params = OsmPipController.buildParams(
            activity = this,
            videoWidth = st.diagnostic.width,
            videoHeight = st.diagnostic.height,
            isPlaying = st.isPlaying,
            hasNextEpisode = st.hasNextEpisode,
            autoEnter = true,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPictureInPictureMode(params)
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipControlReceiver) }
        super.onDestroy()
    }
}

@Composable
private fun OsmMainShell(
    appState: OsmAppState,
    isInPipMode: Boolean,
    onRequestPip: (OsmPlayerSession) -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: "home"
    val config = LocalConfiguration.current
    val isTabletOrWide = config.screenWidthDp >= 600

    val canShowDiscoverTab = ui.session?.user?.canDiscover == true
    val destinations = remember(canShowDiscoverTab) {
        buildList {
            add(OsmNavDestination("home", "首页", Icons.Rounded.Home))
            add(OsmNavDestination("library", "媒体库", Icons.Rounded.VideoLibrary))
            if (canShowDiscoverTab) {
                add(OsmNavDestination("discover", "探索", Icons.Rounded.Explore))
            }
            add(OsmNavDestination("profile", "我的", Icons.Rounded.Person))
        }
    }

    LaunchedEffect(Unit) {
        appState.checkAppUpdateOnStartup()
    }

    val isTopLevelRoute = currentRoute in destinations.map { it.route }

    fun navigateToItem(itemId: String) {
        navController.navigate("detail/${encodeArg(itemId)}")
    }

    fun navigateToDiscoveryTitle(item: DiscoveryItem, posterUrl: String? = null) {
        val token = appState.stashDiscoveryTitle(item, posterUrl)
        navController.navigate("discovery_title/${encodeArg(token)}")
    }

    fun navigateToDiscoveryResources(item: DiscoveryItem, season: Int?) {
        val token = appState.stashDiscoveryTitle(item, null)
        navController.navigate("discovery_resources/${encodeArg(token)}/${season ?: -1}")
    }

    fun navigateToDiscoveryPerson(person: DiscoveryPerson) {
        val token = appState.stashDiscoveryPerson(person)
        navController.navigate("discovery_person/${encodeArg(token)}")
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (isTabletOrWide) {
                OsmAdaptiveNavigationRail(
                    destinations = destinations,
                    currentRoute = currentRoute,
                    onSelect = { dest ->
                        navController.navigate(dest.route) {
                            popUpTo("home") { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onSearchClick = { appState.setSearchSheetVisible(true) },
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                NavHost(navController = navController, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
                            appState = appState,
                            onOpenItem = { navigateToItem(it.id) },
                            onOpenLibrary = { lib ->
                                navController.navigate("library_browse/${encodeArg(lib.id)}/${encodeArg(lib.name)}/false")
                            },
                            onOpenLibraryGroup = { lib ->
                                navController.navigate("library_group/${encodeArg(lib.id)}/${encodeArg(lib.name)}")
                            },
                            onOpenPhotos = { lib ->
                                val numId = OsmApiClient.numericLibraryId(lib.id) ?: -1
                                navController.navigate("photos/$numId/${encodeArg(lib.name)}")
                            },
                            onOpenMusic = { lib ->
                                navController.navigate("music/${encodeArg(lib.id)}/${encodeArg(lib.name)}")
                            },
                        )
                    }
                    composable("library") {
                        LibraryHubScreen(
                            appState = appState,
                            onOpenLibrary = { lib ->
                                navController.navigate("library_browse/${encodeArg(lib.id)}/${encodeArg(lib.name)}/false")
                            },
                            onOpenLibraryGroup = { lib ->
                                navController.navigate("library_group/${encodeArg(lib.id)}/${encodeArg(lib.name)}")
                            },
                            onOpenFavorites = {
                                navController.navigate("library_browse/favorites/${encodeArg("我的收藏")}/true")
                            },
                            onOpenPhotos = { lib ->
                                val numId = OsmApiClient.numericLibraryId(lib.id) ?: -1
                                navController.navigate("photos/$numId/${encodeArg(lib.name)}")
                            },
                            onOpenMusic = { lib ->
                                navController.navigate("music/${encodeArg(lib.id)}/${encodeArg(lib.name)}")
                            },
                        )
                    }
                    composable(
                        route = "library_group/{groupId}/{title}",
                        arguments = listOf(
                            navArgument("groupId") { type = NavType.StringType },
                            navArgument("title") { type = NavType.StringType },
                        ),
                    ) { entry ->
                        val groupId = decodeArg(entry.arguments?.getString("groupId").orEmpty())
                        val title = decodeArg(entry.arguments?.getString("title").orEmpty())
                        LibraryGroupScreen(
                            appState = appState,
                            groupId = groupId,
                            groupTitle = title,
                            onBack = { navController.popBackStack() },
                            onOpenLibrary = { lib ->
                                navController.navigate("library_browse/${encodeArg(lib.id)}/${encodeArg(lib.name)}/false")
                            },
                            onOpenLibraryGroup = { lib ->
                                navController.navigate("library_group/${encodeArg(lib.id)}/${encodeArg(lib.name)}")
                            },
                            onOpenPhotos = { lib ->
                                val numId = OsmApiClient.numericLibraryId(lib.id) ?: -1
                                navController.navigate("photos/$numId/${encodeArg(lib.name)}")
                            },
                            onOpenMusic = { lib ->
                                navController.navigate("music/${encodeArg(lib.id)}/${encodeArg(lib.name)}")
                            },
                        )
                    }
                    composable("discover") {
                        DiscoverScreen(
                            appState = appState,
                            onOpenLocalItem = { navigateToItem(it) },
                            onOpenDiscoveryTitle = { navigateToDiscoveryTitle(it) },
                        )
                    }
                    composable(
                        route = "discovery_title/{token}",
                        arguments = listOf(navArgument("token") { type = NavType.StringType }),
                    ) { entry ->
                        val token = decodeArg(entry.arguments?.getString("token").orEmpty())
                        val stashed = remember(token) { appState.discoveryTitleByToken(token) }
                        if (stashed != null) {
                            DiscoveryTitleScreen(
                                appState = appState,
                                item = stashed.first,
                                overridePosterUrl = stashed.second,
                                onBack = { navController.popBackStack() },
                                onOpenLocalItem = { navigateToItem(it) },
                                onOpenResources = { disc, season -> navigateToDiscoveryResources(disc, season) },
                                onOpenPerson = { person -> navigateToDiscoveryPerson(person) },
                            )
                        } else {
                            LaunchedEffect(Unit) { navController.popBackStack() }
                        }
                    }
                    composable(
                        route = "discovery_resources/{token}/{season}",
                        arguments = listOf(
                            navArgument("token") { type = NavType.StringType },
                            navArgument("season") { type = NavType.IntType },
                        ),
                    ) { entry ->
                        val token = decodeArg(entry.arguments?.getString("token").orEmpty())
                        val rawSeason = entry.arguments?.getInt("season") ?: -1
                        val stashed = remember(token) { appState.discoveryTitleByToken(token) }
                        if (stashed != null) {
                            CloudResourcesScreen(
                                appState = appState,
                                item = stashed.first,
                                season = rawSeason.takeIf { it >= 0 },
                                onBack = { navController.popBackStack() },
                            )
                        } else {
                            LaunchedEffect(Unit) { navController.popBackStack() }
                        }
                    }
                    composable(
                        route = "discovery_person/{token}",
                        arguments = listOf(navArgument("token") { type = NavType.StringType }),
                    ) { entry ->
                        val token = decodeArg(entry.arguments?.getString("token").orEmpty())
                        val person = remember(token) { appState.discoveryPersonByToken(token) }
                        if (person != null) {
                            DiscoveryPersonScreen(
                                appState = appState,
                                person = person,
                                onBack = { navController.popBackStack() },
                                onOpenLocalItem = { navigateToItem(it) },
                                onOpenDiscoveryTitle = { navigateToDiscoveryTitle(it) },
                            )
                        } else {
                            LaunchedEffect(Unit) { navController.popBackStack() }
                        }
                    }
                    composable("profile") {
                        ProfileAndManageScreen(
                            appState = appState,
                            onOpenPreferences = { navController.navigate("preferences") },
                        )
                    }
                    composable("preferences") {
                        PreferencesScreen(
                            appState = appState,
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        route = "library_browse/{libId}/{title}/{favOnly}",
                        arguments = listOf(
                            navArgument("libId") { type = NavType.StringType },
                            navArgument("title") { type = NavType.StringType },
                            navArgument("favOnly") { type = NavType.BoolType },
                        ),
                    ) { entry ->
                        val libId = decodeArg(entry.arguments?.getString("libId").orEmpty())
                        val title = decodeArg(entry.arguments?.getString("title").orEmpty())
                        val favOnly = entry.arguments?.getBoolean("favOnly") ?: false
                        LibraryBrowserScreen(
                            appState = appState,
                            libraryId = if (favOnly) null else libId,
                            libraryTitle = title,
                            favoritesOnly = favOnly,
                            onBack = { navController.popBackStack() },
                            onOpenItem = { navigateToItem(it.id) },
                        )
                    }
                    composable(
                        route = "photos/{libId}/{title}",
                        arguments = listOf(
                            navArgument("libId") { type = NavType.IntType },
                            navArgument("title") { type = NavType.StringType },
                        ),
                    ) { entry ->
                        val rawId = entry.arguments?.getInt("libId") ?: -1
                        val title = decodeArg(entry.arguments?.getString("title").orEmpty())
                        PhotosLibraryScreen(
                            appState = appState,
                            libraryId = rawId.takeIf { it > 0 },
                            title = title,
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        route = "music/{libId}/{title}",
                        arguments = listOf(
                            navArgument("libId") { type = NavType.StringType },
                            navArgument("title") { type = NavType.StringType },
                        ),
                    ) { entry ->
                        val libId = decodeArg(entry.arguments?.getString("libId").orEmpty())
                        val title = decodeArg(entry.arguments?.getString("title").orEmpty())
                        MusicLibraryScreen(
                            appState = appState,
                            libraryId = libId,
                            libraryTitle = title,
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        route = "detail/{itemId}",
                        arguments = listOf(navArgument("itemId") { type = NavType.StringType }),
                    ) { entry ->
                        val itemId = decodeArg(entry.arguments?.getString("itemId").orEmpty())
                        MediaDetailScreen(
                            appState = appState,
                            itemId = itemId,
                            onBack = { navController.popBackStack() },
                            onOpenItem = { navigateToItem(it.id) },
                            onOpenPerson = { pid -> navController.navigate("person/${encodeArg(pid)}") },
                            onOpenDiscovery = { disc, posterUrl -> navigateToDiscoveryTitle(disc, posterUrl) },
                        )
                    }
                    composable(
                        route = "person/{personId}",
                        arguments = listOf(navArgument("personId") { type = NavType.StringType }),
                    ) { entry ->
                        val pid = decodeArg(entry.arguments?.getString("personId").orEmpty())
                        PersonDetailScreen(
                            appState = appState,
                            personId = pid,
                            onBack = { navController.popBackStack() },
                            onOpenItem = { navigateToItem(it.id) },
                        )
                    }
                }

                // Floating Mini Music Player + Phone 4+1 Capsule Dock
                Column(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MusicMiniPlayerBar(appState = appState)
                    if (!isTabletOrWide && isTopLevelRoute) {
                        OsmFloatingGlassBottomDock(
                            destinations = destinations,
                            currentRoute = currentRoute,
                            onSelect = { dest ->
                                navController.navigate(dest.route) {
                                    popUpTo("home") { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            onSearchClick = { appState.setSearchSheetVisible(true) },
                        )
                    } else {
                        Spacer(Modifier.navigationBarsPadding().height(8.dp))
                    }
                }
            }
        }

        // Full-Screen Video Player Cover (survives search/detail navigation cleanly)
        ui.activeVideoLaunch?.let { launch ->
            FullScreenPlayerScreen(
                appState = appState,
                launch = launch,
                isInPipMode = isInPipMode,
                onRequestPip = onRequestPip,
                onClose = { appState.closeVideoPlayer() },
            )
        }

        // Strictly Isolated Admin WebBridge Cover
        ui.activeWebBridge?.let { dest ->
            AdminWebBridgeScreen(
                appState = appState,
                destination = dest,
                onClose = { appState.closeWebBridge() },
            )
        }

        // Global Sheets
        if (ui.showSearchSheet) {
            GlobalSearchSheet(
                appState = appState,
                onDismiss = { appState.setSearchSheetVisible(false) },
                onOpenItem = { navigateToItem(it.id) },
                onOpenLocalItemId = { navigateToItem(it) },
                onOpenDiscoveryTitle = { navigateToDiscoveryTitle(it) },
            )
        }

        // Ingest Notice Banner (click to open ingested item or auto-dismiss)
        val activeIngestNotice = if (ui.activeVideoLaunch == null && ui.activeWebBridge == null) {
            ui.ingestNotices.firstOrNull()
        } else {
            null
        }
        activeIngestNotice?.let { notice ->
            LaunchedEffect(notice.id) {
                delay(6_000L)
                appState.dismissIngestNotice(notice.id)
            }
            OsmGlassSurface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .fillMaxWidth()
                    .clickable {
                        appState.dismissIngestNotice(notice.id)
                        notice.itemId?.let { navigateToItem(it) }
                    },
                cornerRadius = 18.dp,
                tint = if (notice.isFailure) OsmTokens.Crimson else ui.accentColor,
                strongBorder = true,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (notice.isFailure) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (notice.isFailure) OsmTokens.Crimson else ui.accentColor,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            notice.title,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = OsmTokens.TextPrimary,
                        )
                        if (notice.message.isNotBlank()) {
                            Text(
                                notice.message,
                                style = MaterialTheme.typography.labelSmall,
                                color = OsmTokens.TextSecondary,
                            )
                        }
                    }
                    IconButton(
                        onClick = { appState.dismissIngestNotice(notice.id) },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭通知", tint = OsmTokens.TextSecondary)
                    }
                }
            }
        }
        if (ui.showAccountSwitcher) {
            AccountSwitcherSheet(
                appState = appState,
                onDismiss = { appState.setAccountSwitcherVisible(false) },
            )
        }
        if (ui.showAddAccountSheet) {
            Surface(modifier = Modifier.fillMaxSize(), color = OsmTokens.Canvas) {
                LoginScreen(
                    appState = appState,
                    initialServerUrl = ui.addAccountInitialServer,
                    initialUsername = ui.addAccountInitialUsername,
                    isModalSheet = true,
                    onDismissModal = { appState.closeAddAccountModal() },
                )
            }
        }
        if (ui.showMusicNowPlaying) {
            MusicNowPlayingSheet(
                appState = appState,
                onDismiss = { appState.setMusicNowPlayingVisible(false) },
            )
        }
    }
}

private fun encodeArg(raw: String): String = URLEncoder.encode(raw, "UTF-8")
private fun decodeArg(raw: String): String = URLDecoder.decode(raw, "UTF-8")
