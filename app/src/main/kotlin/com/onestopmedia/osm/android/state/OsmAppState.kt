package com.onestopmedia.osm.android.state

import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color
import com.onestopmedia.osm.android.BuildConfig
import com.onestopmedia.osm.android.service.MusicPlayerController
import com.onestopmedia.osm.android.ui.home.HomeFeedController
import com.onestopmedia.osm.android.update.OsmUpdateInstaller
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.HomeEventsStream
import com.onestopmedia.osm.core.network.OsmApiClient
import com.onestopmedia.osm.core.network.OsmHomeEvent
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import com.onestopmedia.osm.core.storage.EncryptedPrefsStorage
import com.onestopmedia.osm.core.storage.PlaybackPreferencesStore
import com.onestopmedia.osm.core.storage.SecureSessionStore
import com.onestopmedia.osm.core.update.OsmAppUpdater
import com.onestopmedia.osm.designsystem.OsmTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class ActiveSession(
    val id: String = UUID.randomUUID().toString(),
    val account: OsmSavedAccount,
    val user: OsmUser,
    val api: OsmApiClient,
    val resolvedEndpoint: String,
    val accessToken: String,
) {
    val scope: OsmPreferenceScope get() = account.scope
}

data class WebBridgeDestination(
    val title: String,
    val path: String,
)

data class VideoPlaybackLaunch(
    val launchId: String = UUID.randomUUID().toString(),
    val itemId: String,
    val preferredSourceId: String? = null,
    val startPositionMs: Long? = null,
    val preselectedAudioIndex: Int? = null,
    val preselectedSubtitleIndex: Int? = null,
    val preselectedSubtitleSelection: SubtitleSelection? = null,
)

enum class AppUpdatePhase {
    Idle,
    Checking,
    Available,
    Downloading,
    Verifying,
    AwaitingPermission,
    ReadyToInstall,
    UpToDate,
    Error,
}

data class AppUpdateState(
    val phase: AppUpdatePhase = AppUpdatePhase.Idle,
    val release: AppUpdateRelease? = null,
    val showDialog: Boolean = false,
    val isManualCheck: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedApkPath: String? = null,
    val awaitingInstallPermission: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

    val percent: Int
        get() = if (totalBytes > 0L) {
            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
}

data class AppUiState(
    val isBootstrapping: Boolean = true,
    val session: ActiveSession? = null,
    val sessionNonce: Long = 0L,
    val savedServers: List<OsmSavedServer> = emptyList(),
    val savedAccounts: List<OsmSavedAccount> = emptyList(),
    val savePasswordPreference: Boolean = false,
    val preferences: OsmClientPreferences? = null,
    val preferencesLocked: Boolean = false,
    val accentColor: Color = OsmTokens.Emerald,
    val pureBlackMode: Boolean = false,
    val homeRefreshRevision: Long = 0L,
    val userStateRevision: Long = 0L,
    val discoveryStates: Map<String, DiscoveryState> = emptyMap(),
    val discoveryRevision: Long = 0L,
    val ingestNotices: List<IngestNotice> = emptyList(),
    val actionNotice: String? = null,
    val authError: String? = null,
    val activeVideoLaunch: VideoPlaybackLaunch? = null,
    val activeWebBridge: WebBridgeDestination? = null,
    val showSearchSheet: Boolean = false,
    val showAccountSwitcher: Boolean = false,
    val showAddAccountSheet: Boolean = false,
    val showMusicNowPlaying: Boolean = false,
    val addAccountInitialServer: String? = null,
    val addAccountInitialUsername: String? = null,
    val appUpdate: AppUpdateState = AppUpdateState(),
) {
    val isLoggedIn: Boolean get() = session != null
    val scope: OsmPreferenceScope get() = session?.scope ?: OsmPreferenceScope.Global
}

/**
 * Single source of truth for OSM Android app state (1:1 port of `osm-ios`'s `OSMAppState`).
 * Guarantees atomic multi-account switching, SSE refresh, bidirectional preferences sync,
 * and account-scoped local persistence.
 */
class OsmAppState(
    val appContext: Context,
) {
    val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val sessionStore = SecureSessionStore(EncryptedPrefsStorage.create(appContext))
    val prefsStore = PlaybackPreferencesStore.create(appContext)
    val deviceId: String = sessionStore.getOrCreateDeviceId()

    val clientIdentity = OsmClientIdentity(
        clientName = "OSM Android",
        deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" },
        deviceId = deviceId,
        version = BuildConfig.VERSION_NAME,
    )

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    val musicController = MusicPlayerController(
        context = appContext,
        scope = coroutineScope,
        apiProvider = { _uiState.value.session?.api },
    )

    val homeFeed = HomeFeedController(coroutineScope)
    val appUpdater = OsmAppUpdater(userAgent = clientIdentity.userAgent)

    private var sseJob: Job? = null
    private var ingestJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var startupUpdateChecked: Boolean = false
    private var ingestState: IngestState = IngestState()
    private val discoveryTitleStash = LinkedHashMap<String, Pair<DiscoveryItem, String?>>()
    private val discoveryPersonStash = LinkedHashMap<String, DiscoveryPerson>()
    /** In-memory password for the current non-private login session (never persisted unless explicitly opted in). */
    private var inMemorySessionPassword: String? = null

    fun bootstrap() {
        coroutineScope.launch {
            val servers = sessionStore.loadServers()
            val accounts = sessionStore.loadAccounts()
            val savePwdPref = sessionStore.savePasswordPreference()
            _uiState.update {
                it.copy(
                    savedServers = servers,
                    savedAccounts = accounts,
                    savePasswordPreference = savePwdPref,
                )
            }

            val activeId = sessionStore.getActiveAccountId()
            val candidate = accounts.firstOrNull { it.id == activeId } ?: accounts.firstOrNull()
            if (candidate != null) {
                if (candidate.privateAccount) {
                    // Private accounts MUST always re-enter password on cold start; pre-fill server & username only.
                    sessionStore.clearToken(candidate.id)
                    sessionStore.clearPassword(candidate.id)
                    if (activeId == candidate.id) {
                        sessionStore.setActiveAccountId(null)
                    }
                    _uiState.update {
                        it.copy(
                            addAccountInitialServer = candidate.serverEntry,
                            addAccountInitialUsername = candidate.username,
                        )
                    }
                } else if (candidate.keepSignedIn) {
                    val token = sessionStore.getAccessToken(candidate.id)
                    if (!token.isNullOrBlank()) {
                        val ok = runCatching { verifyAndActivate(candidate, token) }.getOrDefault(false)
                        if (!ok) {
                            _uiState.update { it.copy(authError = "上次会话已过期，请重新登录") }
                        }
                    }
                }
            }
            _uiState.update { it.copy(isBootstrapping = false) }
        }
    }

    /**
     * Authenticates against `serverEntry` and atomically activates the new session.
     */
    suspend fun signIn(
        rawServerEntry: String,
        allowCleartextHttp: Boolean,
        username: String,
        password: String,
        keepSignedIn: Boolean,
        savePassword: Boolean,
    ): Result<ActiveSession> = runCatching {
        val normalizedEntry = OsmUrlNormalizer.normalizeBaseUrl(rawServerEntry, preferHttps = !allowCleartextHttp)
        if (!allowCleartextHttp && !OsmUrlNormalizer.isHttps(normalizedEntry)) {
            throw IllegalArgumentException("默认仅允许 HTTPS 连接；如需连接局域网 HTTP，请显式开启局域网 HTTP 开关")
        }
        val api = OsmApiClient(serverEntry = normalizedEntry, identity = clientIdentity)
        val probed = api.probeAndRegister()
        val auth = api.authenticate(username.trim(), password)
        val resolved = api.currentEndpoint()
        val verifiedUser = runCatching { api.fetchCurrentUser() }.getOrDefault(auth.user)
        val isPrivate = verifiedUser.privateAccount || auth.privateAccount
        val effectiveKeepSignedIn = if (isPrivate) false else keepSignedIn
        val effectiveSavePassword = if (isPrivate) false else savePassword

        val server = OsmSavedServer(
            serverEntry = normalizedEntry,
            serverId = probed.serverId.ifBlank { auth.serverId.orEmpty() },
            serverName = probed.serverName,
            allowCleartextHttp = allowCleartextHttp,
            lastUsedAtEpochMs = System.currentTimeMillis(),
        )
        val account = OsmSavedAccount(
            serverEntry = normalizedEntry,
            serverId = server.serverId,
            serverName = server.serverName,
            userId = verifiedUser.id,
            username = verifiedUser.name.ifBlank { username.trim() },
            primaryImageTag = verifiedUser.primaryImageTag,
            isAdministrator = verifiedUser.isAdministrator,
            canDiscover = verifiedUser.canDiscover,
            hasMusicLibrary = verifiedUser.hasMusicLibrary,
            privateAccount = isPrivate,
            keepSignedIn = effectiveKeepSignedIn,
            savePassword = effectiveSavePassword,
            lastUsedAtEpochMs = System.currentTimeMillis(),
        )

        val updatedServers = sessionStore.saveServer(server)
        val updatedAccounts = sessionStore.saveAccount(
            account = account,
            accessToken = if (effectiveKeepSignedIn) auth.accessToken else null,
            password = if (effectiveSavePassword) password else null,
        )
        if (effectiveKeepSignedIn) {
            sessionStore.setActiveAccountId(account.id)
        } else if (isPrivate) {
            sessionStore.setActiveAccountId(null)
        }
        if (!isPrivate && verifiedUser.isAdministrator) {
            sessionStore.setSavePasswordPreference(effectiveSavePassword)
        }
        inMemorySessionPassword = if (isPrivate) null else password

        val session = ActiveSession(
            account = account,
            user = verifiedUser,
            api = api,
            resolvedEndpoint = resolved,
            accessToken = auth.accessToken,
        )
        commitSessionAtomically(session, updatedServers, updatedAccounts)
        if (isPrivate && (keepSignedIn || savePassword)) {
            showNotice("私密账号已保存用户名，每次登录需重新输入密码")
        }
        session
    }

    /**
     * Atomic account switch: probes & validates target `/api/tv/Users/Me` BEFORE replacing current session.
     * Private accounts ALWAYS require password re-entry (auto-filling server & username).
     * If target token expired and password was explicitly saved, attempts re-auth once.
     * On failure, current session remains untouched (zero cross-account leak).
     */
    suspend fun switchAccount(target: OsmSavedAccount): Result<Unit> = runCatching {
        if (target.privateAccount) {
            openAddAccountModal(serverUrl = target.serverEntry, username = target.username)
            showNotice("私密账号「${target.username}」每次登录需重新输入密码")
            return@runCatching
        }
        val token = sessionStore.getAccessToken(target.id)
        val savedPwd = if (target.savePassword) sessionStore.getSavedPassword(target.id) else null
        if (!token.isNullOrBlank()) {
            val verified = verifyAndActivate(target, token)
            if (verified) return@runCatching
        }
        if (!savedPwd.isNullOrEmpty()) {
            val server = _uiState.value.savedServers.firstOrNull {
                it.serverEntry == target.serverEntry || it.serverId == target.serverId
            }
            signIn(
                rawServerEntry = target.serverEntry,
                allowCleartextHttp = server?.allowCleartextHttp ?: !OsmUrlNormalizer.isHttps(target.serverEntry),
                username = target.username,
                password = savedPwd,
                keepSignedIn = target.keepSignedIn,
                savePassword = target.savePassword,
            ).getOrThrow()
            return@runCatching
        }
        throw IllegalStateException("账号「${target.username}」凭证已失效，请重新登录")
    }

    /**
     * Updates the explicit "保存密码" preference for the current non-private account (e.g. Administrator).
     * - Turning OFF immediately deletes any stored encrypted password.
     * - Turning ON persists the encrypted password if available in memory or supplied via `explicitPassword`.
     * Returns `false` if turning ON requires prompting the user to enter their password.
     */
    fun updateCurrentAccountSavePassword(enabled: Boolean, explicitPassword: String? = null): Boolean {
        val current = _uiState.value.session ?: return false
        if (current.account.privateAccount) {
            showNotice("私密账号禁止保存密码")
            return false
        }
        if (!enabled) {
            sessionStore.setSavePasswordPreference(false)
            val updatedAccounts = sessionStore.updateAccountSavePassword(
                accountId = current.account.id,
                savePassword = false,
                password = null,
            )
            val updatedAccount = updatedAccounts.firstOrNull { it.id == current.account.id }
                ?: current.account.copy(savePassword = false)
            _uiState.update {
                it.copy(
                    session = current.copy(account = updatedAccount),
                    savedAccounts = updatedAccounts,
                    savePasswordPreference = false,
                )
            }
            showNotice("已关闭保存密码并清除已存储密码")
            return true
        }
        val pwdToSave = explicitPassword?.takeIf { it.isNotEmpty() }
            ?: inMemorySessionPassword?.takeIf { it.isNotEmpty() }
            ?: sessionStore.getSavedPassword(current.account.id)?.takeIf { it.isNotEmpty() }
            ?: return false

        inMemorySessionPassword = pwdToSave
        sessionStore.setSavePasswordPreference(true)
        val updatedAccounts = sessionStore.updateAccountSavePassword(
            accountId = current.account.id,
            savePassword = true,
            password = pwdToSave,
        )
        val updatedAccount = updatedAccounts.firstOrNull { it.id == current.account.id }
            ?: current.account.copy(savePassword = true)
        _uiState.update {
            it.copy(
                session = current.copy(account = updatedAccount),
                savedAccounts = updatedAccounts,
                savePasswordPreference = true,
            )
        }
        showNotice("已开启保存密码（Android Keystore 加密存储）")
        return true
    }

    private suspend fun verifyAndActivate(account: OsmSavedAccount, token: String): Boolean {
        if (account.privateAccount) {
            sessionStore.clearToken(account.id)
            sessionStore.clearPassword(account.id)
            return false
        }
        val api = OsmApiClient(
            serverEntry = account.serverEntry,
            identity = clientIdentity,
            accessToken = token,
            userId = account.userId,
        )
        if (account.serverId.isNotBlank()) {
            api.updateSession(token, account.userId, account.serverId)
        }
        val user = runCatching { api.fetchCurrentUser() }.getOrNull() ?: return false
        if (user.privateAccount) {
            // Server flipped this account to private: strip persisted credentials & force re-login.
            sessionStore.saveAccount(
                account = account.copy(privateAccount = true, keepSignedIn = false, savePassword = false),
                accessToken = null,
                password = null,
            )
            return false
        }
        if (user.id.isNotBlank() && account.userId.isNotBlank() && user.id != account.userId) {
            return false
        }
        val endpoint = runCatching { api.currentEndpoint() }.getOrDefault(account.serverEntry)
        val refreshedAccount = account.copy(
            username = user.name.ifBlank { account.username },
            primaryImageTag = user.primaryImageTag,
            isAdministrator = user.isAdministrator,
            canDiscover = user.canDiscover,
            hasMusicLibrary = user.hasMusicLibrary,
            privateAccount = false,
            lastUsedAtEpochMs = System.currentTimeMillis(),
        )
        val updatedAccounts = sessionStore.saveAccount(
            account = refreshedAccount,
            accessToken = if (refreshedAccount.keepSignedIn) token else null,
            password = null,
        )
        if (refreshedAccount.keepSignedIn) {
            sessionStore.setActiveAccountId(refreshedAccount.id)
        }
        val session = ActiveSession(
            account = refreshedAccount,
            user = user,
            api = api,
            resolvedEndpoint = endpoint,
            accessToken = token,
        )
        commitSessionAtomically(session, sessionStore.loadServers(), updatedAccounts)
        return true
    }

    private fun commitSessionAtomically(
        session: ActiveSession,
        servers: List<OsmSavedServer>,
        accounts: List<OsmSavedAccount>,
    ) {
        sseJob?.cancel()
        ingestJob?.cancel()
        ingestState = prefsStore.ingestState(session.scope)
        discoveryTitleStash.clear()
        discoveryPersonStash.clear()
        musicController.stopAndClear()
        homeFeed.resetForSession(session.id)

        val pureBlack = prefsStore.pureBlackMode(session.scope)
        val lockedPrefs = prefsStore.lockedPreferences(session.scope)
        session.api.lockPreferences(lockedPrefs)

        session.api.setEndpointChangeHandler { newEndpoint ->
            _uiState.update { st ->
                val cur = st.session
                if (cur != null && cur.id == session.id) {
                    st.copy(session = cur.copy(resolvedEndpoint = newEndpoint))
                } else {
                    st
                }
            }
        }

        _uiState.update {
            it.copy(
                session = session,
                sessionNonce = it.sessionNonce + 1,
                savedServers = servers,
                savedAccounts = accounts,
                savePasswordPreference = sessionStore.savePasswordPreference(),
                preferences = lockedPrefs,
                preferencesLocked = lockedPrefs != null,
                pureBlackMode = pureBlack,
                accentColor = OsmTokens.colorFromHex(lockedPrefs?.themeColor),
                authError = null,
                showAccountSwitcher = false,
                showAddAccountSheet = false,
                addAccountInitialServer = null,
                addAccountInitialUsername = null,
                activeWebBridge = null,
                activeVideoLaunch = null,
                discoveryStates = emptyMap(),
                ingestNotices = emptyList(),
                homeRefreshRevision = it.homeRefreshRevision + 1,
            )
        }

        refreshPreferences()
        deliverUnsentStops(session)
        startSseObserver(session)
        startIngestMonitor(session)
    }

    fun signOutCurrent() {
        val current = _uiState.value.session ?: return
        inMemorySessionPassword = null
        sseJob?.cancel()
        ingestJob?.cancel()
        ingestState = IngestState()
        discoveryTitleStash.clear()
        discoveryPersonStash.clear()
        musicController.stopAndClear()
        homeFeed.clear()
        coroutineScope.launch {
            current.api.logout()
        }
        sessionStore.clearToken(current.account.id)
        if (current.account.privateAccount) {
            sessionStore.clearPassword(current.account.id)
        }
        sessionStore.setActiveAccountId(null)
        _uiState.update {
            it.copy(
                session = null,
                sessionNonce = it.sessionNonce + 1,
                preferences = null,
                activeVideoLaunch = null,
                activeWebBridge = null,
                showAccountSwitcher = false,
                discoveryStates = emptyMap(),
                ingestNotices = emptyList(),
                addAccountInitialServer = current.account.serverEntry,
                addAccountInitialUsername = current.account.username,
            )
        }
    }

    fun removeSavedAccount(accountId: String) {
        val current = _uiState.value.session
        val remaining = sessionStore.removeAccount(accountId)
        _uiState.update { it.copy(savedAccounts = remaining) }
        if (current?.account?.id == accountId) {
            signOutCurrent()
        }
    }

    fun refreshPreferences() {
        val session = _uiState.value.session ?: return
        if (_uiState.value.preferencesLocked) return
        coroutineScope.launch {
            val prefs = runCatching { session.api.fetchClientPreferences() }.getOrNull() ?: return@launch
            if (_uiState.value.session?.id != session.id) return@launch
            val brandingHex = prefs.themeColor.ifBlank {
                runCatching { session.api.fetchServerBranding().themeColor.orEmpty() }.getOrDefault("")
            }
            _uiState.update {
                it.copy(
                    preferences = prefs,
                    accentColor = OsmTokens.colorFromHex(brandingHex),
                )
            }
        }
    }

    fun updatePreference(change: PreferenceChange) {
        val session = _uiState.value.session ?: return
        val optimistic = (_uiState.value.preferences ?: OsmClientPreferences()).applying(change)
        _uiState.update { it.copy(preferences = optimistic) }
        if (_uiState.value.preferencesLocked) {
            prefsStore.setLockedPreferences(session.scope, optimistic)
            session.api.lockPreferences(optimistic)
            return
        }
        coroutineScope.launch {
            val result = runCatching { session.api.savePreference(change) }
            result.onSuccess { confirmed ->
                if (_uiState.value.session?.id == session.id) {
                    _uiState.update {
                        it.copy(
                            preferences = confirmed,
                            accentColor = OsmTokens.colorFromHex(confirmed.themeColor),
                            homeRefreshRevision = it.homeRefreshRevision + 1,
                        )
                    }
                }
            }.onFailure { err ->
                showNotice("偏好同步失败：${err.message ?: "请重试"}")
                refreshPreferences()
            }
        }
    }

    fun togglePreferencesLock(locked: Boolean) {
        val session = _uiState.value.session ?: return
        val snapshot = if (locked) (_uiState.value.preferences ?: OsmClientPreferences()) else null
        prefsStore.setLockedPreferences(session.scope, snapshot)
        session.api.lockPreferences(snapshot)
        _uiState.update { it.copy(preferencesLocked = locked) }
        if (!locked) refreshPreferences()
    }

    fun setPureBlackMode(enabled: Boolean) {
        val scope = _uiState.value.scope
        prefsStore.setPureBlackMode(scope, enabled)
        _uiState.update { it.copy(pureBlackMode = enabled) }
    }

    fun recordUnsentStop(stop: UnsentStop) {
        val scope = _uiState.value.scope
        val existing = prefsStore.loadUnsentStops(scope).toMutableMap()
        existing[stop.itemId] = stop
        prefsStore.saveUnsentStops(scope, existing)
    }

    private fun deliverUnsentStops(session: ActiveSession) {
        coroutineScope.launch {
            val pending = prefsStore.loadUnsentStops(session.scope)
            if (pending.isEmpty()) return@launch
            val remaining = pending.toMutableMap()
            for ((itemId, stop) in pending) {
                if (session.api.reportPlaybackStopped(stop.payload)) {
                    remaining.remove(itemId)
                }
            }
            prefsStore.saveUnsentStops(session.scope, remaining)
        }
    }

    private fun startSseObserver(session: ActiveSession) {
        sseJob?.cancel()
        sseJob = coroutineScope.launch {
            HomeEventsStream.observe(session.api).collect { event ->
                if (_uiState.value.session?.id != session.id) return@collect
                when (event) {
                    is OsmHomeEvent.Home -> {
                        _uiState.update { it.copy(homeRefreshRevision = it.homeRefreshRevision + 1) }
                    }
                    is OsmHomeEvent.Items -> {
                        _uiState.update { it.copy(userStateRevision = it.userStateRevision + 1) }
                    }
                    OsmHomeEvent.AuthExpired -> {
                        showNotice("登录会话已失效，请重新登录")
                        signOutCurrent()
                    }
                }
            }
        }
    }

    private fun startIngestMonitor(session: ActiveSession, initialDelayMs: Long = 0L) {
        ingestJob?.cancel()
        ingestJob = coroutineScope.launch {
            var nextDelayMs = initialDelayMs
            while (isActive && _uiState.value.session?.id == session.id) {
                if (nextDelayMs > 0L) delay(nextDelayMs)
                if (_uiState.value.session?.id != session.id) break

                checkTrackedAcquireRuns(session)
                if (_uiState.value.session?.id != session.id) break

                checkGlobalIngestUpdates(session)
                if (_uiState.value.session?.id != session.id) break

                val now = System.currentTimeMillis()
                nextDelayMs = when {
                    ingestState.runs.any { now - it.startedEpochMs < 600_000L } -> 15_000L
                    ingestState.runs.isNotEmpty() -> 60_000L
                    else -> 30_000L
                }
            }
        }
    }

    private suspend fun checkTrackedAcquireRuns(session: ActiveSession) {
        val runsSnapshot = ingestState.runs.toList()
        for (run in runsSnapshot) {
            if (_uiState.value.session?.id != session.id) return
            if (run.isExpired()) {
                ingestState = ingestState.copy(runs = ingestState.runs.filterNot { it.id == run.id })
                prefsStore.setIngestState(session.scope, ingestState)
                continue
            }
            val status = runCatching { session.api.fetchAcquireStatus(run.id) }.getOrNull() ?: return
            if (_uiState.value.session?.id != session.id) return

            val (fresh, updatedState) = ingestState.unseen(status.ingested)
            ingestState = if (status.isFinished) {
                updatedState.copy(runs = updatedState.runs.filterNot { it.id == run.id })
            } else {
                updatedState
            }
            if (!status.isFinished && fresh.isEmpty()) continue
            prefsStore.setIngestState(session.scope, ingestState)

            if (fresh.isNotEmpty()) {
                val notices = IngestNotice.notices(fresh)
                _uiState.update { st ->
                    st.copy(
                        ingestNotices = st.ingestNotices + notices,
                        homeRefreshRevision = st.homeRefreshRevision + 1,
                    )
                }
            }
            if (status.ingested.isNotEmpty()) {
                didIngestRun(session, run, status.ingested)
            }
            if (status.isFinished && status.isFailed) {
                val reason = if (status.error.isBlank()) run.title else "${run.title}：${status.error}"
                val failNotice = IngestNotice(title = "资源获取失败", message = reason, isFailure = true)
                _uiState.update { it.copy(ingestNotices = it.ingestNotices + failNotice) }
            }
        }
    }

    private suspend fun checkGlobalIngestUpdates(session: ActiveSession) {
        val hadCursor = ingestState.cursor != null
        val res = runCatching { session.api.fetchIngestUpdates(ingestState.cursor) }.getOrNull() ?: return
        if (_uiState.value.session?.id != session.id) return
        val nextCursor = res.cursor.ifBlank { ingestState.cursor }
        val (fresh, updatedState) = ingestState.unseen(res.items)
        ingestState = updatedState.copy(cursor = nextCursor)
        prefsStore.setIngestState(session.scope, ingestState)
        if (hadCursor && fresh.isNotEmpty()) {
            val notices = IngestNotice.notices(fresh)
            _uiState.update { st ->
                st.copy(
                    ingestNotices = st.ingestNotices + notices,
                    homeRefreshRevision = st.homeRefreshRevision + 1,
                )
            }
        }
    }

    private fun didIngestRun(session: ActiveSession, run: AcquireRun, updates: List<IngestUpdate>) {
        val first = updates.firstOrNull() ?: return
        coroutineScope.launch {
            val resolvedItemId = if (first.seriesName.isEmpty()) {
                first.itemId
            } else {
                runCatching { session.api.fetchItemDetail(first.itemId).seriesId }.getOrNull()
            }
            if (_uiState.value.session?.id != session.id) return@launch
            _uiState.update { st ->
                val prev = st.discoveryStates[run.itemId] ?: DiscoveryState()
                val next = prev.copy(
                    isInLibrary = true,
                    mediaItemId = resolvedItemId?.takeIf { it.isNotBlank() } ?: prev.mediaItemId,
                )
                st.copy(
                    discoveryStates = st.discoveryStates + (run.itemId to next),
                    discoveryRevision = st.discoveryRevision + 1,
                )
            }
        }
    }

    // ==================== Discovery State Overlay & Navigation Stash ====================

    fun displayedDiscovery(item: DiscoveryItem): DiscoveryItem {
        val override = _uiState.value.discoveryStates[item.id] ?: return item
        return item.copy(state = override)
    }

    /** Fresh items from server already carry the latest state; clear any stale overlay for them. */
    fun didLoadDiscovery(items: List<DiscoveryItem>) {
        if (items.isEmpty()) return
        val ids = items.mapTo(HashSet()) { it.id }
        _uiState.update { st ->
            if (st.discoveryStates.keys.none { it in ids }) st
            else st.copy(discoveryStates = st.discoveryStates - ids)
        }
    }

    fun didSubscribeDiscovery(item: DiscoveryItem) {
        _uiState.update { st ->
            val current = (st.discoveryStates[item.id] ?: item.state).copy(status = SubscriptionStatus.WANTED)
            st.copy(discoveryStates = st.discoveryStates + (item.id to current))
        }
    }

    fun trackAcquireRun(runId: Int, item: DiscoveryItem) {
        val session = _uiState.value.session ?: return
        if (runId <= 0) return
        val run = AcquireRun.forItem(id = runId, item = item)
        ingestState = ingestState.copy(runs = ingestState.runs.filterNot { it.id == runId } + run)
        prefsStore.setIngestState(session.scope, ingestState)
        startIngestMonitor(session, initialDelayMs = 5_000L)
    }

    fun dismissIngestNotice(noticeId: String) {
        _uiState.update { st ->
            st.copy(ingestNotices = st.ingestNotices.filterNot { it.id == noticeId })
        }
    }

    fun discoveryImageUrl(path: String?, tmdbSize: String = "w342", maxWidth: Int = 360): String? {
        val endpoint = _uiState.value.session?.resolvedEndpoint ?: return null
        return PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = path,
            serverEndpoint = endpoint,
            size = tmdbSize,
            maxWidth = maxWidth,
        )
    }

    fun stashDiscoveryTitle(item: DiscoveryItem, posterUrl: String? = null): String {
        val token = UUID.randomUUID().toString()
        discoveryTitleStash[token] = item to posterUrl
        if (discoveryTitleStash.size > 40) {
            val oldest = discoveryTitleStash.keys.firstOrNull()
            if (oldest != null) discoveryTitleStash.remove(oldest)
        }
        return token
    }

    fun discoveryTitleByToken(token: String): Pair<DiscoveryItem, String?>? = discoveryTitleStash[token]

    fun stashDiscoveryPerson(person: DiscoveryPerson): String {
        val token = UUID.randomUUID().toString()
        discoveryPersonStash[token] = person
        if (discoveryPersonStash.size > 40) {
            val oldest = discoveryPersonStash.keys.firstOrNull()
            if (oldest != null) discoveryPersonStash.remove(oldest)
        }
        return token
    }

    fun discoveryPersonByToken(token: String): DiscoveryPerson? = discoveryPersonStash[token]

    // ==================== Navigation & UI Triggers ====================

    fun openVideoPlayer(
        itemId: String,
        preferredSourceId: String? = null,
        startPositionMs: Long? = null,
        preselectedAudioIndex: Int? = null,
        preselectedSubtitleIndex: Int? = null,
        preselectedSubtitleSelection: SubtitleSelection? = null,
    ) {
        musicController.togglePlayPause().takeIf { musicController.state.value.isPlaying }
        _uiState.update {
            it.copy(
                activeVideoLaunch = VideoPlaybackLaunch(
                    itemId = itemId,
                    preferredSourceId = preferredSourceId,
                    startPositionMs = startPositionMs,
                    preselectedAudioIndex = preselectedAudioIndex,
                    preselectedSubtitleIndex = preselectedSubtitleIndex,
                    preselectedSubtitleSelection = preselectedSubtitleSelection,
                ),
            )
        }
    }

    fun closeVideoPlayer() {
        _uiState.update {
            it.copy(
                activeVideoLaunch = null,
                homeRefreshRevision = it.homeRefreshRevision + 1,
                userStateRevision = it.userStateRevision + 1,
            )
        }
    }

    fun openWebBridge(title: String, path: String) {
        if (_uiState.value.session?.user?.isAdministrator != true) {
            showNotice("仅管理员可访问 OSM 管理后台")
            return
        }
        _uiState.update { it.copy(activeWebBridge = WebBridgeDestination(title, path)) }
    }

    fun closeWebBridge() = _uiState.update { it.copy(activeWebBridge = null) }
    fun setSearchSheetVisible(visible: Boolean) = _uiState.update { it.copy(showSearchSheet = visible) }
    fun setAccountSwitcherVisible(visible: Boolean) = _uiState.update { it.copy(showAccountSwitcher = visible) }
    fun setMusicNowPlayingVisible(visible: Boolean) = _uiState.update { it.copy(showMusicNowPlaying = visible) }

    fun openAddAccountModal(serverUrl: String? = null, username: String? = null) {
        _uiState.update {
            it.copy(
                showAccountSwitcher = false,
                showAddAccountSheet = true,
                addAccountInitialServer = serverUrl,
                addAccountInitialUsername = username,
            )
        }
    }

    fun closeAddAccountModal() = _uiState.update { it.copy(showAddAccountSheet = false) }

    fun bumpHomeRefresh() = _uiState.update { it.copy(homeRefreshRevision = it.homeRefreshRevision + 1) }
    fun bumpUserState() = _uiState.update { it.copy(userStateRevision = it.userStateRevision + 1) }

    fun showNotice(message: String) {
        _uiState.update { it.copy(actionNotice = message) }
        coroutineScope.launch {
            delay(3_200L)
            if (_uiState.value.actionNotice == message) {
                _uiState.update { it.copy(actionNotice = null) }
            }
        }
    }

    // ==================== In-App OTA Self-Updater ====================

    fun checkAppUpdateOnStartup() {
        if (startupUpdateChecked) return
        startupUpdateChecked = true
        coroutineScope.launch {
            val rel = runCatching {
                appUpdater.checkForUpdate(BuildConfig.UPDATE_MANIFEST_URL)
            }.getOrNull() ?: return@launch

            val ignoredCode = prefsStore.ignoredUpdateVersionCode()
            if (OsmAppUpdater.shouldPromptOnStartup(rel, BuildConfig.VERSION_CODE, ignoredCode)) {
                val current = _uiState.value.appUpdate
                if (current.phase == AppUpdatePhase.Downloading || current.phase == AppUpdatePhase.Verifying) {
                    return@launch
                }
                val cleanVersion = rel.version.trim().removePrefix("v")
                _uiState.update {
                    it.copy(
                        appUpdate = AppUpdateState(
                            phase = AppUpdatePhase.Available,
                            release = rel,
                            showDialog = true,
                            isManualCheck = false,
                            totalBytes = rel.size,
                            statusMessage = "发现新版本 v$cleanVersion（当前 v${BuildConfig.VERSION_NAME}）",
                        ),
                    )
                }
            }
        }
    }

    fun checkAppUpdateManually() {
        val existing = _uiState.value.appUpdate
        if (existing.phase == AppUpdatePhase.Downloading || existing.phase == AppUpdatePhase.Verifying) {
            if (existing.release != null) {
                _uiState.update { it.copy(appUpdate = it.appUpdate.copy(showDialog = true, isManualCheck = true)) }
            }
            return
        }
        if (existing.phase == AppUpdatePhase.Checking) return

        updateCheckJob?.cancel()
        updateCheckJob = coroutineScope.launch {
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        phase = AppUpdatePhase.Checking,
                        isManualCheck = true,
                        statusMessage = "正在检查 GitHub Releases 更新…",
                        errorMessage = null,
                    ),
                )
            }
            runCatching {
                appUpdater.checkForUpdate(BuildConfig.UPDATE_MANIFEST_URL)
            }.onSuccess { rel ->
                val cleanVersion = rel.version.trim().removePrefix("v")
                if (OsmAppUpdater.isUpdateAvailable(rel, BuildConfig.VERSION_CODE)) {
                    _uiState.update {
                        it.copy(
                            appUpdate = AppUpdateState(
                                phase = AppUpdatePhase.Available,
                                release = rel,
                                showDialog = true,
                                isManualCheck = true,
                                totalBytes = rel.size,
                                statusMessage = "发现新版本 v$cleanVersion（${OsmUpdateInstaller.formatBytesMb(rel.size)}）",
                            ),
                        )
                    }
                } else {
                    val msg = "当前已是最新版本 v${BuildConfig.VERSION_NAME}"
                    _uiState.update {
                        it.copy(
                            appUpdate = AppUpdateState(
                                phase = AppUpdatePhase.UpToDate,
                                release = null,
                                showDialog = false,
                                isManualCheck = true,
                                statusMessage = msg,
                            ),
                        )
                    }
                    showNotice(msg)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message?.takeIf { it.isNotBlank() } ?: "检查更新失败，请稍后重试"
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            phase = AppUpdatePhase.Error,
                            showDialog = false,
                            isManualCheck = true,
                            statusMessage = null,
                            errorMessage = msg,
                        ),
                    )
                }
            }
        }
    }

    fun openUpdateDialog() {
        val current = _uiState.value.appUpdate
        if (current.release != null) {
            _uiState.update { it.copy(appUpdate = it.appUpdate.copy(showDialog = true, isManualCheck = true)) }
        }
    }

    fun dismissUpdateDialog() {
        val current = _uiState.value.appUpdate
        if (current.phase == AppUpdatePhase.Downloading || current.phase == AppUpdatePhase.Verifying) {
            return
        }
        _uiState.update { it.copy(appUpdate = it.appUpdate.copy(showDialog = false)) }
    }

    fun ignoreCurrentUpdateVersion() {
        val release = _uiState.value.appUpdate.release ?: return
        prefsStore.setIgnoredUpdateVersionCode(release.versionCode)
        val cleanVersion = release.version.trim().removePrefix("v")
        _uiState.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    showDialog = false,
                    statusMessage = "已忽略版本 v$cleanVersion（可随时点击手动更新）",
                ),
            )
        }
        showNotice("已忽略 v$cleanVersion，后续可在「我的」手动更新")
    }

    fun startAppUpdateDownload(hostContext: Context = appContext) {
        val release = _uiState.value.appUpdate.release ?: return
        updateDownloadJob?.cancel()
        updateDownloadJob = coroutineScope.launch {
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        phase = AppUpdatePhase.Downloading,
                        showDialog = true,
                        downloadedBytes = 0L,
                        totalBytes = release.size,
                        awaitingInstallPermission = false,
                        statusMessage = "正在下载更新 0%",
                        errorMessage = null,
                    ),
                )
            }
            try {
                val apkFile = appUpdater.downloadApk(
                    release = release,
                    cacheDir = appContext.cacheDir,
                    onProgress = { progress ->
                        _uiState.update { state ->
                            state.copy(
                                appUpdate = state.appUpdate.copy(
                                    phase = AppUpdatePhase.Downloading,
                                    downloadedBytes = progress.downloadedBytes,
                                    totalBytes = progress.totalBytes,
                                    statusMessage = "正在下载更新 ${progress.percent}%",
                                ),
                            )
                        }
                    },
                    verifyPackage = { file, rel ->
                        _uiState.update { state ->
                            state.copy(
                                appUpdate = state.appUpdate.copy(
                                    phase = AppUpdatePhase.Verifying,
                                    downloadedBytes = rel.size,
                                    totalBytes = rel.size,
                                    statusMessage = "正在校验 SHA-256 与应用签名…",
                                ),
                            )
                        }
                        OsmUpdateInstaller.validateApkPackage(appContext, file, rel)
                    },
                )
                triggerApkInstall(hostContext, apkFile, release)
            } catch (_: CancellationException) {
                _uiState.update { state ->
                    state.copy(
                        appUpdate = state.appUpdate.copy(
                            phase = AppUpdatePhase.Available,
                            downloadedBytes = 0L,
                            totalBytes = release.size,
                            statusMessage = "已取消下载",
                            errorMessage = null,
                        ),
                    )
                }
            } catch (err: Exception) {
                val msg = err.message?.takeIf { it.isNotBlank() } ?: "下载更新失败，请重试"
                _uiState.update { state ->
                    state.copy(
                        appUpdate = state.appUpdate.copy(
                            phase = AppUpdatePhase.Error,
                            showDialog = true,
                            awaitingInstallPermission = false,
                            statusMessage = null,
                            errorMessage = msg,
                        ),
                    )
                }
            }
        }
    }

    fun cancelAppUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    private fun triggerApkInstall(hostContext: Context, apkFile: File, release: AppUpdateRelease) {
        if (!OsmUpdateInstaller.canRequestPackageInstalls(hostContext)) {
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        phase = AppUpdatePhase.AwaitingPermission,
                        showDialog = true,
                        downloadedBytes = release.size,
                        totalBytes = release.size,
                        downloadedApkPath = apkFile.absolutePath,
                        awaitingInstallPermission = true,
                        statusMessage = "请在系统设置中开启「允许安装未知应用」，授权后返回应用将自动继续安装。",
                        errorMessage = null,
                    ),
                )
            }
            OsmUpdateInstaller.openUnknownSourcesSettings(hostContext).onFailure { err ->
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            phase = AppUpdatePhase.Error,
                            awaitingInstallPermission = false,
                            errorMessage = "无法打开未知应用安装授权设置（${err.message ?: "设备不支持"}），请手动授权或通过浏览器下载安装。",
                        ),
                    )
                }
            }
            return
        }

        _uiState.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    phase = AppUpdatePhase.ReadyToInstall,
                    showDialog = true,
                    downloadedBytes = release.size,
                    totalBytes = release.size,
                    downloadedApkPath = apkFile.absolutePath,
                    awaitingInstallPermission = false,
                    statusMessage = "校验通过，正在拉起系统安装器…",
                    errorMessage = null,
                ),
            )
        }
        OsmUpdateInstaller.launchApkInstaller(hostContext, apkFile).onFailure { err ->
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        phase = AppUpdatePhase.Error,
                        showDialog = true,
                        errorMessage = "无法拉起系统安装器（${err.message ?: "未知错误"}），请尝试使用浏览器打开下载链接手动安装。",
                    ),
                )
            }
        }
    }

    fun retryPendingApkInstall(hostContext: Context) {
        val state = _uiState.value.appUpdate
        val release = state.release ?: return
        val path = state.downloadedApkPath
        val file = path?.let(::File)
        if (file != null && file.isFile) {
            triggerApkInstall(hostContext, file, release)
        } else {
            startAppUpdateDownload(hostContext)
        }
    }

    fun onHostResumed(hostContext: Context) {
        val state = _uiState.value.appUpdate
        if (!state.awaitingInstallPermission) return

        val release = state.release
        val apkFile = state.downloadedApkPath?.let(::File)
        if (OsmUpdateInstaller.canRequestPackageInstalls(hostContext)) {
            if (release != null && apkFile != null && apkFile.isFile) {
                triggerApkInstall(hostContext, apkFile, release)
            } else {
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            phase = AppUpdatePhase.Available,
                            awaitingInstallPermission = false,
                            downloadedApkPath = null,
                            statusMessage = "安装包缓存已失效，请重新下载",
                        ),
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        phase = AppUpdatePhase.AwaitingPermission,
                        awaitingInstallPermission = false,
                        statusMessage = "尚未允许安装未知应用，请授权后点击「前往授权安装」重试。",
                    ),
                )
            }
            showNotice("尚未允许安装未知应用，授权后可继续安装")
        }
    }

    fun openUpdateReleaseInBrowser(hostContext: Context) {
        val release = _uiState.value.appUpdate.release ?: return
        OsmUpdateInstaller.openReleaseUrlInBrowser(hostContext, release.url).onFailure {
            showNotice("无法打开浏览器下载链接")
        }
    }
}
