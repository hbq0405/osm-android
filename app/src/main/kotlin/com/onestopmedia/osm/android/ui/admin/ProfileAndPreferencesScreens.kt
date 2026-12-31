package com.onestopmedia.osm.android.ui.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.BuildConfig
import com.onestopmedia.osm.android.state.AppUpdatePhase
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.android.update.OsmUpdateInstaller
import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.designsystem.*

@Composable
fun ProfileAndManageScreen(
    appState: OsmAppState,
    onOpenPreferences: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val accent = LocalOsmTheme.current.accent
    val context = LocalContext.current

    var sysUsage by remember { mutableStateOf<SystemResourceUsage?>(null) }
    var subOverview by remember { mutableStateOf<SubscriptionOverview?>(null) }
    var activeSessions by remember { mutableStateOf<List<ActivePlaybackSession>>(emptyList()) }
    var cacheBytes by remember { mutableLongStateOf(OsmImageLoaderFactory.diskCacheSizeBytes(context)) }
    val appUpdate = ui.appUpdate
    val isCheckingUpdate = appUpdate.phase == AppUpdatePhase.Checking
    val isUpdating = appUpdate.phase == AppUpdatePhase.Downloading || appUpdate.phase == AppUpdatePhase.Verifying

    LaunchedEffect(session.id) {
        if (session.user.isAdministrator) {
            sysUsage = runCatching { session.api.fetchSystemResourceUsage() }.getOrNull()
            subOverview = runCatching { session.api.fetchSubscriptionOverview() }.getOrNull()
            activeSessions = runCatching { session.api.fetchActiveSessions() }.getOrDefault(emptyList())
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                "我的与管理",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = OsmTokens.TextPrimary,
            )
        }

        // Account Card
        item {
            OsmGlassSurface(
                modifier = Modifier.fillMaxWidth().clickable { appState.setAccountSwitcherVisible(true) },
                cornerRadius = 20.dp,
                strongBorder = true,
                tint = accent,
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = accent.copy(alpha = 0.25f), shape = CircleShape, modifier = Modifier.size(50.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(session.account.username.take(1).uppercase(), color = accent, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(session.account.username, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (session.user.isAdministrator) {
                                Text("管理员", color = OsmTokens.Amber, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Text("${session.account.serverName} · ${session.account.serverEntry}", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                        if (session.resolvedEndpoint != session.account.serverEntry) {
                            Text("动态节点：${session.resolvedEndpoint}", color = accent, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = "切换账号", tint = accent)
                }
            }
        }

        // Admin Bento Dashboard & WebBridge
        if (session.user.isAdministrator) {
            item { OsmSectionHeader(title = "服务器监控与管理") }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OsmBentoMetricCard(
                        title = "CPU 占用",
                        value = sysUsage?.let { "%.1f%%".format(it.cpuPercent) } ?: "--",
                        subtitle = sysUsage?.let { "内存 ${"%.1f".format(it.memoryPercent)}%" },
                        icon = Icons.Rounded.Memory,
                        modifier = Modifier.weight(1f),
                    )
                    OsmBentoMetricCard(
                        title = "订阅任务",
                        value = subOverview?.totalCount?.toString() ?: "--",
                        subtitle = subOverview?.let { "洗版 ${it.washingCount} · 完成 ${it.completedCount}" },
                        icon = Icons.Rounded.AutoAwesome,
                        modifier = Modifier.weight(1f),
                        accentColor = OsmTokens.Sky,
                    )
                }
            }
            if (activeSessions.isNotEmpty()) {
                item {
                    OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("当前活跃播放 (${activeSessions.size})", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextPrimary)
                            activeSessions.take(4).forEach { s ->
                                Text(
                                    "${s.userName} · ${s.itemName} (${s.clientName} / ${s.deliveryMode ?: "Direct"})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OsmTokens.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
            item {
                OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                    Column {
                        AdminActionRow("OSM 管理控制台（隔离 WebView）", Icons.Rounded.Dashboard) {
                            appState.openWebBridge("OSM 控制台", "/")
                        }
                        HorizontalDivider(color = OsmTokens.Hairline)
                        AdminActionRow("媒体库与刮削管理", Icons.Rounded.VideoLibrary) {
                            appState.openWebBridge("媒体库管理", "/libraries")
                        }
                        HorizontalDivider(color = OsmTokens.Hairline)
                        AdminActionRow("订阅与洗版规则", Icons.Rounded.Tune) {
                            appState.openWebBridge("订阅管理", "/subscriptions")
                        }
                        HorizontalDivider(color = OsmTokens.Hairline)
                        AdminActionRow("系统与网络设置", Icons.Rounded.SettingsApplications) {
                            appState.openWebBridge("系统设置", "/settings")
                        }
                    }
                }
            }
        }

        // Settings, Cache & Update
        item {
            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column {
                    AdminActionRow("偏好设置与多端同步（外观 / 音轨字幕 / 跳过 / 播放）", Icons.Rounded.Settings) {
                        onOpenPreferences()
                    }
                    HorizontalDivider(color = OsmTokens.Hairline)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                OsmImageLoaderFactory.clearAllCaches(context)
                                cacheBytes = OsmImageLoaderFactory.diskCacheSizeBytes(context)
                                appState.showNotice("已清理图片缓存")
                            }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = OsmTokens.TextSecondary)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("清理图片磁盘缓存", color = OsmTokens.TextPrimary)
                            Text("当前占用 ${"%.1f".format(cacheBytes / (1024.0 * 1024.0))} MB（按账号隔离无 Token）", style = MaterialTheme.typography.labelSmall, color = OsmTokens.TextSecondary)
                        }
                    }
                    HorizontalDivider(color = OsmTokens.Hairline)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isCheckingUpdate) {
                                if (isUpdating) {
                                    appState.openUpdateDialog()
                                } else {
                                    appState.checkAppUpdateManually()
                                }
                            }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null, tint = accent)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("检查应用更新 · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = OsmTokens.TextPrimary)
                            val subText = when {
                                appUpdate.phase == AppUpdatePhase.Downloading ->
                                    "正在下载更新 ${appUpdate.percent}%（${OsmUpdateInstaller.formatBytesMb(appUpdate.downloadedBytes)} / ${OsmUpdateInstaller.formatBytesMb(appUpdate.totalBytes)}）"
                                appUpdate.phase == AppUpdatePhase.Verifying ->
                                    "正在校验 SHA-256 与应用签名…"
                                !appUpdate.errorMessage.isNullOrBlank() ->
                                    appUpdate.errorMessage
                                !appUpdate.statusMessage.isNullOrBlank() ->
                                    appUpdate.statusMessage
                                else -> null
                            }
                            if (!subText.isNullOrBlank()) {
                                Text(
                                    text = subText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (!appUpdate.errorMessage.isNullOrBlank()) OsmTokens.Crimson else accent,
                                )
                            }
                            if (appUpdate.phase == AppUpdatePhase.Downloading) {
                                LinearProgressIndicator(
                                    progress = { appUpdate.progressFraction },
                                    modifier = Modifier.fillMaxWidth().height(4.dp),
                                    color = accent,
                                    trackColor = OsmTokens.SurfaceRaised,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        when {
                            isCheckingUpdate || appUpdate.phase == AppUpdatePhase.Verifying -> {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = accent)
                            }
                            appUpdate.release != null -> {
                                FilledTonalButton(
                                    onClick = { appState.openUpdateDialog() },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(
                                        when (appUpdate.phase) {
                                            AppUpdatePhase.Downloading -> "查看进度"
                                            AppUpdatePhase.ReadyToInstall -> "立即安装"
                                            AppUpdatePhase.AwaitingPermission -> "去授权"
                                            else -> "立即下载并安装"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            OutlinedButton(
                onClick = { appState.signOutCurrent() },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null, tint = OsmTokens.Crimson)
                Spacer(Modifier.width(8.dp))
                Text("退出当前账号", color = OsmTokens.Crimson, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun AdminActionRow(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = LocalOsmTheme.current.accent)
        Spacer(Modifier.width(12.dp))
        Text(title, color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
    }
}

@Composable
fun PreferencesScreen(
    appState: OsmAppState,
    onBack: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session ?: return
    val prefs = ui.preferences ?: OsmClientPreferences()
    var libassOn by remember { mutableStateOf(appState.prefsStore.libassEnabled(session.scope)) }
    var autoCropOn by remember { mutableStateOf(appState.prefsStore.autoCropBlackBars(session.scope)) }
    var swVideo by remember { mutableStateOf(appState.prefsStore.softwareVideoPreferred(session.scope)) }
    var hudOn by remember { mutableStateOf(appState.prefsStore.diagnosticHudVisible(session.scope)) }
    var showSavePasswordDialog by remember { mutableStateOf(false) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = OsmTokens.TextPrimary)
                }
                Text("偏好设置与多端同步", style = MaterialTheme.typography.titleLarge, color = OsmTokens.TextPrimary, fontWeight = FontWeight.Bold)
            }
        }

        if (session.account.privateAccount || session.user.isAdministrator || session.account.savePassword) {
            item {
                OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = when {
                                session.account.privateAccount -> "私密账号安全"
                                session.user.isAdministrator -> "管理员登录安全"
                                else -> "账号登录安全"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = LocalOsmTheme.current.accent,
                        )
                        if (session.account.privateAccount) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Rounded.LockPerson, contentDescription = null, tint = OsmTokens.Amber)
                                Text(
                                    text = "当前为私密账号：仅保留账号名以便登录回填，绝不保存密码或免密令牌，每次登录均需重新输入密码。",
                                    color = OsmTokens.TextSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        } else {
                            PrefSwitchRow(
                                title = "保存密码",
                                subtitle = "默认关闭；仅勾选后使用 Android Keystore 加密保存密码，取消勾选将立即清除已保存的密码",
                                checked = session.account.savePassword,
                            ) { enabled ->
                                if (!enabled) {
                                    appState.updateCurrentAccountSavePassword(false)
                                } else {
                                    val saved = appState.updateCurrentAccountSavePassword(true)
                                    if (!saved) {
                                        passwordInput = ""
                                        passwordVisible = false
                                        showSavePasswordDialog = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("外观与布局", style = MaterialTheme.typography.titleSmall, color = LocalOsmTheme.current.accent)
                    PrefSwitchRow("OLED 纯黑背景模式", "在 AMOLED 屏幕上关闭环境光晕使用纯黑底", ui.pureBlackMode) {
                        appState.setPureBlackMode(it)
                    }
                    PrefSwitchRow("首页轮播推荐 Hero", "同步至账号偏好", prefs.homeCarousel) {
                        appState.updatePreference(PreferenceChange.HomeCarousel(it))
                    }
                    PrefSwitchRow("首页显示媒体库快捷入口", "同步至账号偏好", prefs.showHomeLibraries) {
                        appState.updatePreference(PreferenceChange.ShowHomeLibraries(it))
                    }
                    Text("卡片大小", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CardSize.entries.forEach { size ->
                            FilterChip(
                                selected = prefs.cardSize == size,
                                onClick = { appState.updatePreference(PreferenceChange.CardSizeChange(size)) },
                                label = { Text(size.label) },
                            )
                        }
                    }
                }
            }
        }

        item {
            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("账号同步播放偏好", style = MaterialTheme.typography.titleSmall, color = LocalOsmTheme.current.accent)
                    Text("片头 / 片尾 / 广告跳过模式", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkipMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.skipMode == mode,
                                onClick = { appState.updatePreference(PreferenceChange.SkipModeChange(mode)) },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                    PrefSwitchRow("MV 优先使用无损原声同步", "播放音乐视频时与原曲时间轴同步", prefs.prefersMusicVideoAudio) {
                        appState.updatePreference(PreferenceChange.PrefersMusicVideoAudio(it))
                    }
                    PrefSwitchRow("最新入库隐藏已看项目", "与网页端/TV/iOS 共用", prefs.playback.hideWatchedLatest) {
                        appState.updatePreference(PreferenceChange.HideWatchedLatest(it))
                    }
                    PrefSwitchRow("锁定本机偏好（不同步云端变更）", "开启后向服务端发送 X-ETKN-Locked-Preferences", ui.preferencesLocked) {
                        appState.togglePreferencesLock(it)
                    }
                }
            }
        }

        item {
            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("本机播放器引擎设置", style = MaterialTheme.typography.titleSmall, color = LocalOsmTheme.current.accent)
                    PrefSwitchRow("启用 libass 特效字幕引擎", "内置思源黑体兜底，精确渲染 ASS/SSA", libassOn) {
                        libassOn = it
                        appState.prefsStore.setLibassEnabled(session.scope, it)
                    }
                    PrefSwitchRow("横屏自动裁切上下黑边", "自适应宽屏比例", autoCropOn) {
                        autoCropOn = it
                        appState.prefsStore.setAutoCropBlackBars(session.scope, it)
                    }
                    PrefSwitchRow("优先使用 NextLib FFmpeg 软解视频", "关闭时优先硬件 MediaCodec，失败自动回退", swVideo) {
                        swVideo = it
                        appState.prefsStore.setSoftwareVideoPreferred(session.scope, it)
                    }
                    PrefSwitchRow("默认显示实时解码诊断 HUD", "如实区分硬解/软解、码率与 403 重拉", hudOn) {
                        hudOn = it
                        appState.prefsStore.setDiagnosticHudVisible(session.scope, it)
                    }
                }
            }
        }
    }

    if (showSavePasswordDialog) {
        AlertDialog(
            onDismissRequest = { showSavePasswordDialog = false },
            title = { Text("启用保存密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "请输入当前账号「${session.account.username}」的密码，确认后将使用 Android Keystore 加密保存。",
                        style = MaterialTheme.typography.bodySmall,
                        color = OsmTokens.TextSecondary,
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("当前账号密码") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "显示/隐藏密码",
                                )
                            }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = passwordInput.isNotEmpty(),
                    onClick = {
                        appState.updateCurrentAccountSavePassword(true, explicitPassword = passwordInput)
                        passwordInput = ""
                        showSavePasswordDialog = false
                    },
                ) { Text("确认保存") }
            },
            dismissButton = {
                TextButton(onClick = {
                    passwordInput = ""
                    showSavePasswordDialog = false
                }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun PrefSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
