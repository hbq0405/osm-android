package com.onestopmedia.osm.android.ui.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.core.model.OsmDiscoveredServer
import com.onestopmedia.osm.core.model.OsmSavedAccount
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import com.onestopmedia.osm.core.network.OsmLanDiscovery
import com.onestopmedia.osm.designsystem.*
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    appState: OsmAppState,
    initialServerUrl: String? = null,
    initialUsername: String? = null,
    isModalSheet: Boolean = false,
    onDismissModal: (() -> Unit)? = null,
) {
    val ui by appState.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val accent = LocalOsmTheme.current.accent

    var serverUrl by remember(initialServerUrl) {
        mutableStateOf(initialServerUrl ?: ui.savedServers.firstOrNull()?.serverEntry ?: "")
    }
    var allowCleartextHttp by remember(serverUrl) {
        mutableStateOf(serverUrl.startsWith("http://", ignoreCase = true))
    }
    var username by remember(initialUsername) { mutableStateOf(initialUsername ?: "") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var keepSignedIn by remember { mutableStateOf(true) }
    var savePassword by remember(ui.savePasswordPreference) { mutableStateOf(ui.savePasswordPreference) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf(ui.authError) }
    var showLanSheet by remember { mutableStateOf(false) }

    val matchedSavedAccount = remember(ui.savedAccounts, serverUrl, username) {
        val trimmedUser = username.trim()
        if (trimmedUser.isEmpty()) {
            null
        } else {
            val normalizedServer = serverUrl.trim().trimEnd('/')
            ui.savedAccounts.firstOrNull { acct ->
                acct.username.equals(trimmedUser, ignoreCase = true) &&
                    (normalizedServer.isBlank() || acct.serverEntry.trimEnd('/').equals(normalizedServer, ignoreCase = true))
            }
        }
    }
    val isKnownPrivateAccount = matchedSavedAccount?.privateAccount == true

    val parsedHost = remember(serverUrl) { OsmUrlNormalizer.extractHost(serverUrl) }
    val isPrivateHost = remember(parsedHost) { OsmUrlNormalizer.isPrivateOrLocalHost(parsedHost) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (isModalSheet && onDismissModal != null) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismissModal) {
                    Text("取消", color = OsmTokens.TextSecondary)
                }
            }
        } else {
            Spacer(Modifier.height(16.dp))
        }

        OsmBrandReelIcon(size = 64.dp, tint = accent)
        Text(
            text = if (isModalSheet) "添加 OSM 账号" else "OneStop Media",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = OsmTokens.TextPrimary,
        )
        Text(
            text = "默认启用 HTTPS 加密与同源凭证隔离，支持 Cloudflare 动态端口自动跟踪",
            style = MaterialTheme.typography.bodySmall,
            color = OsmTokens.TextSecondary,
        )

        if (ui.savedAccounts.isNotEmpty()) {
            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已保存账号（点选回填）", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                    ui.savedAccounts.take(5).forEach { acct ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    val srv = ui.savedServers.firstOrNull {
                                        it.serverEntry == acct.serverEntry || it.serverId == acct.serverId
                                    }
                                    serverUrl = acct.serverEntry
                                    allowCleartextHttp = srv?.allowCleartextHttp ?: acct.serverEntry.startsWith("http://", true)
                                    username = acct.username
                                    password = ""
                                    if (acct.privateAccount) {
                                        keepSignedIn = false
                                        savePassword = false
                                    } else {
                                        keepSignedIn = acct.keepSignedIn
                                        savePassword = acct.savePassword
                                    }
                                    errorMessage = null
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (acct.privateAccount) Icons.Rounded.LockPerson else Icons.Rounded.Person,
                                contentDescription = null,
                                tint = if (acct.privateAccount) OsmTokens.Amber else accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(acct.username, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    if (acct.privateAccount) {
                                        Text("私密 · 需输密码", color = OsmTokens.Amber, style = MaterialTheme.typography.labelSmall)
                                    } else if (acct.isAdministrator) {
                                        Text("管理员", color = accent, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                Text("${acct.serverName} · ${acct.serverEntry}", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                        }
                    }
                }
            }
        }

        if (ui.savedServers.isNotEmpty()) {
            OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已保存服务器", style = MaterialTheme.typography.labelLarge, color = OsmTokens.TextSecondary)
                    ui.savedServers.take(4).forEach { srv ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    serverUrl = srv.serverEntry
                                    allowCleartextHttp = srv.allowCleartextHttp || srv.serverEntry.startsWith("http://", true)
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Dns, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(srv.serverName, color = OsmTokens.TextPrimary, style = MaterialTheme.typography.bodyMedium)
                                Text(srv.serverEntry, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OsmTokens.TextSecondary)
                        }
                    }
                }
            }
        }

        OsmGlassSurface(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp, strongBorder = true) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "服务器地址",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = OsmTokens.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showLanSheet = true }) {
                        Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("扫描局域网")
                    }
                }

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = {
                        serverUrl = it
                        if (it.startsWith("http://", ignoreCase = true)) allowCleartextHttp = true
                    },
                    label = { Text(if (allowCleartextHttp) "http://192.168.x.x:8096" else "https://media.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("允许局域网 HTTP 明文连接", style = MaterialTheme.typography.bodyMedium, color = OsmTokens.TextPrimary)
                        Text(
                            if (allowCleartextHttp && !isPrivateHost && parsedHost.isNotEmpty())
                                "警告：当前主机疑似公网地址，明文 HTTP 存在凭证泄露风险"
                            else
                                "关闭时严格要求 HTTPS（推荐外网环境保持关闭）",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (allowCleartextHttp && !isPrivateHost && parsedHost.isNotEmpty()) OsmTokens.Amber else OsmTokens.TextSecondary,
                        )
                    }
                    Switch(checked = allowCleartextHttp, onCheckedChange = { allowCleartextHttp = it })
                }

                HorizontalDivider(color = OsmTokens.Hairline)

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("用户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "显示/隐藏密码",
                            )
                        }
                    },
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                )

                if (isKnownPrivateAccount) {
                    Surface(
                        color = OsmTokens.Amber.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.LockPerson, contentDescription = null, tint = OsmTokens.Amber, modifier = Modifier.size(18.dp))
                            Text(
                                text = "私密账号仅保存用户名，绝不保存密码与免密令牌，每次登录均需重新输入密码。",
                                color = OsmTokens.Amber,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("保持登录（仅加密保存 Token）", style = MaterialTheme.typography.bodyMedium, color = OsmTokens.TextPrimary)
                        Text(
                            if (isKnownPrivateAccount) "私密账号禁止保持登录，已自动关闭" else "使用 Android Keystore 加密，默认不保存原密码",
                            style = MaterialTheme.typography.labelSmall,
                            color = OsmTokens.TextSecondary,
                        )
                    }
                    Switch(
                        checked = if (isKnownPrivateAccount) false else keepSignedIn,
                        enabled = !isKnownPrivateAccount,
                        onCheckedChange = { keepSignedIn = it },
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("保存密码（可选，默认关闭）", style = MaterialTheme.typography.bodyMedium, color = OsmTokens.TextPrimary)
                        Text(
                            if (isKnownPrivateAccount) "私密账号绝不保存密码" else "仅显式勾选后加密保存原密码，可在个人偏好中随时关闭并清除",
                            style = MaterialTheme.typography.labelSmall,
                            color = OsmTokens.TextSecondary,
                        )
                    }
                    Switch(
                        checked = if (isKnownPrivateAccount) false else savePassword,
                        enabled = !isKnownPrivateAccount,
                        onCheckedChange = { savePassword = it },
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        color = OsmTokens.Crimson.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = errorMessage!!,
                            color = OsmTokens.Crimson,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                Button(
                    onClick = {
                        if (serverUrl.isBlank() || username.isBlank()) {
                            errorMessage = "请输入服务器地址与用户名"
                            return@Button
                        }
                        isSubmitting = true
                        errorMessage = null
                        scope.launch {
                            val res = appState.signIn(
                                rawServerEntry = serverUrl,
                                allowCleartextHttp = allowCleartextHttp,
                                username = username,
                                password = password,
                                keepSignedIn = if (isKnownPrivateAccount) false else keepSignedIn,
                                savePassword = if (isKnownPrivateAccount) false else savePassword,
                            )
                            isSubmitting = false
                            res.onFailure { errorMessage = it.message ?: "登录失败" }
                            res.onSuccess { onDismissModal?.invoke() }
                        }
                    },
                    enabled = !isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.Black)
                    } else {
                        Text("连接并登录", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showLanSheet) {
        LanDiscoverySheet(
            onDismiss = { showLanSheet = false },
            onSelect = { discovered ->
                serverUrl = discovered.address
                allowCleartextHttp = discovered.address.startsWith("http://", ignoreCase = true)
                showLanSheet = false
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanDiscoverySheet(
    onDismiss: () -> Unit,
    onSelect: (OsmDiscoveredServer) -> Unit,
) {
    val found = remember { mutableStateListOf<OsmDiscoveredServer>() }
    var scanning by remember { mutableStateOf(true) }
    val accent = LocalOsmTheme.current.accent

    LaunchedEffect(Unit) {
        scanning = true
        runCatching {
            OsmLanDiscovery.discover().collect { srv ->
                if (found.none { it.id == srv.id }) found.add(srv)
            }
        }
        scanning = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsmTokens.Surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("局域网 OSM 服务器扫描", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                if (scanning) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = accent)
            }
            if (found.isEmpty() && !scanning) {
                Text("未在当前局域网发现 OSM 服务，请检查是否与服务器在同一 Wi-Fi 网段。", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
            LazyColumn(
                modifier = Modifier.heightIn(max = 280.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(found, key = { it.id }) { srv ->
                    OsmGlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(srv) },
                        cornerRadius = 14.dp,
                    ) {
                        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Storage, contentDescription = null, tint = accent)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(srv.name, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(srv.address, color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            Text("选择", color = accent, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSwitcherSheet(
    appState: OsmAppState,
    onDismiss: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val accent = LocalOsmTheme.current.accent
    var switchingId by remember { mutableStateOf<String?>(null) }
    var switchError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsmTokens.Surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("多服务器与账号切换", style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                TextButton(onClick = { appState.openAddAccountModal() }) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("添加账号")
                }
            }

            if (!switchError.isNullOrBlank()) {
                Text(switchError!!, color = OsmTokens.Crimson, style = MaterialTheme.typography.bodySmall)
            }

            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(ui.savedAccounts, key = { it.id }) { acct: OsmSavedAccount ->
                    val isCurrent = ui.session?.account?.id == acct.id
                    OsmGlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = switchingId == null && !isCurrent) {
                                switchingId = acct.id
                                switchError = null
                                scope.launch {
                                    val res = appState.switchAccount(acct)
                                    switchingId = null
                                    res.onFailure { switchError = it.message ?: "切换失败，已保持当前会话" }
                                }
                            },
                        cornerRadius = 16.dp,
                        strongBorder = isCurrent,
                        tint = if (isCurrent) accent else null,
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(color = accent.copy(alpha = 0.2f), shape = CircleShape, modifier = Modifier.size(38.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        acct.username.take(1).uppercase(),
                                        color = accent,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(acct.username, color = OsmTokens.TextPrimary, fontWeight = FontWeight.SemiBold)
                                    if (acct.privateAccount) {
                                        Text("私密 · 需输密码", color = OsmTokens.Amber, style = MaterialTheme.typography.labelSmall)
                                    } else if (acct.isAdministrator) {
                                        Text("管理员", color = OsmTokens.Amber, style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (isCurrent) {
                                        Text("当前", color = accent, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                Text("${acct.serverName} · ${acct.serverEntry}", color = OsmTokens.TextSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            if (switchingId == acct.id) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = accent)
                            } else {
                                IconButton(onClick = { appState.removeSavedAccount(acct.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除账号", tint = OsmTokens.TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
