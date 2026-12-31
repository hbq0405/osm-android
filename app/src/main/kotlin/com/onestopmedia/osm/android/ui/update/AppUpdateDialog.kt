package com.onestopmedia.osm.android.ui.update

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.onestopmedia.osm.android.BuildConfig
import com.onestopmedia.osm.android.state.AppUpdatePhase
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.android.update.OsmUpdateInstaller
import com.onestopmedia.osm.designsystem.LocalOsmTheme
import com.onestopmedia.osm.designsystem.OsmTokens

@Composable
fun AppUpdateDialog(
    appState: OsmAppState,
) {
    val ui by appState.uiState.collectAsState()
    val update = ui.appUpdate
    val release = update.release ?: return
    if (!update.showDialog) return

    val context = LocalContext.current
    val accent = LocalOsmTheme.current.accent
    val cleanVersion = release.version.trim().removePrefix("v")
    val isBusy = update.phase == AppUpdatePhase.Downloading || update.phase == AppUpdatePhase.Verifying

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) {
                appState.dismissUpdateDialog()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !isBusy,
            dismissOnClickOutside = !isBusy,
        ),
        containerColor = OsmTokens.Surface,
        titleContentColor = OsmTokens.TextPrimary,
        textContentColor = OsmTokens.TextSecondary,
        shape = RoundedCornerShape(22.dp),
        icon = {
            Icon(
                imageVector = when (update.phase) {
                    AppUpdatePhase.Error -> Icons.Rounded.ErrorOutline
                    AppUpdatePhase.AwaitingPermission, AppUpdatePhase.Verifying -> Icons.Rounded.Security
                    else -> Icons.Rounded.SystemUpdate
                },
                contentDescription = null,
                tint = if (update.phase == AppUpdatePhase.Error) OsmTokens.Crimson else accent,
                modifier = Modifier.size(28.dp),
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "发现新版本 v$cleanVersion",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = OsmTokens.TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "当前 v${BuildConfig.VERSION_NAME} → v$cleanVersion · ${OsmUpdateInstaller.formatBytesMb(release.size)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = OsmTokens.TextSecondary,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Release notes card
                Surface(
                    color = OsmTokens.SurfaceRaised,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "更新说明",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = accent,
                        )
                        Text(
                            text = release.notes.trim().ifEmpty { "OSM Android v$cleanVersion 正式版本更新" },
                            style = MaterialTheme.typography.bodySmall,
                            color = OsmTokens.TextPrimary,
                        )
                    }
                }

                when (update.phase) {
                    AppUpdatePhase.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                progress = { update.progressFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp),
                                color = accent,
                                trackColor = OsmTokens.SurfaceRaised,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "正在下载更新 ${update.percent}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = accent,
                                )
                                Text(
                                    text = "${OsmUpdateInstaller.formatBytesMb(update.downloadedBytes)} / ${OsmUpdateInstaller.formatBytesMb(update.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OsmTokens.TextSecondary,
                                )
                            }
                        }
                    }

                    AppUpdatePhase.Verifying -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp),
                                color = accent,
                                trackColor = OsmTokens.SurfaceRaised,
                            )
                            Text(
                                text = "正在校验 SHA-256 与应用签名…",
                                style = MaterialTheme.typography.labelMedium,
                                color = accent,
                            )
                        }
                    }

                    AppUpdatePhase.AwaitingPermission -> {
                        Text(
                            text = update.statusMessage
                                ?: "请在系统设置中开启「允许安装未知应用」，返回应用后将自动继续安装。",
                            style = MaterialTheme.typography.bodySmall,
                            color = OsmTokens.Amber,
                        )
                    }

                    AppUpdatePhase.ReadyToInstall -> {
                        Text(
                            text = update.statusMessage ?: "校验通过，正在拉起系统安装器…",
                            style = MaterialTheme.typography.bodySmall,
                            color = accent,
                        )
                    }

                    AppUpdatePhase.Error -> {
                        Text(
                            text = update.errorMessage ?: "更新失败，请重试或通过浏览器下载安装。",
                            style = MaterialTheme.typography.bodySmall,
                            color = OsmTokens.Crimson,
                        )
                    }

                    else -> {
                        if (!update.statusMessage.isNullOrBlank() && update.statusMessage.contains("取消")) {
                            Text(
                                text = update.statusMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = OsmTokens.TextSecondary,
                            )
                        }
                    }
                }

                // Fallback browser download option for manual check or recovery states
                if (
                    update.isManualCheck ||
                    update.phase == AppUpdatePhase.Error ||
                    update.phase == AppUpdatePhase.AwaitingPermission ||
                    update.phase == AppUpdatePhase.ReadyToInstall
                ) {
                    TextButton(
                        onClick = { appState.openUpdateReleaseInBrowser(context) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Icon(
                            Icons.Rounded.OpenInBrowser,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = OsmTokens.TextSecondary,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "浏览器打开下载链接（兜底）",
                            style = MaterialTheme.typography.labelSmall,
                            color = OsmTokens.TextSecondary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (update.phase) {
                AppUpdatePhase.Downloading -> {
                    OutlinedButton(
                        onClick = { appState.cancelAppUpdateDownload() },
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("取消下载", color = OsmTokens.Crimson)
                    }
                }

                AppUpdatePhase.Verifying -> {
                    TextButton(onClick = {}, enabled = false) {
                        Text("校验中…")
                    }
                }

                AppUpdatePhase.AwaitingPermission -> {
                    Button(
                        onClick = { appState.retryPendingApkInstall(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("前往授权安装", fontWeight = FontWeight.SemiBold)
                    }
                }

                AppUpdatePhase.ReadyToInstall -> {
                    Button(
                        onClick = { appState.retryPendingApkInstall(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("立即安装", fontWeight = FontWeight.SemiBold)
                    }
                }

                AppUpdatePhase.Error -> {
                    Button(
                        onClick = { appState.startAppUpdateDownload(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("重新下载", fontWeight = FontWeight.SemiBold)
                    }
                }

                else -> {
                    Button(
                        onClick = { appState.startAppUpdateDownload(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            if (update.isManualCheck) "立即下载并安装" else "立即更新",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        },
        dismissButton = {
            if (!isBusy) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (update.phase == AppUpdatePhase.Available) {
                        TextButton(onClick = { appState.ignoreCurrentUpdateVersion() }) {
                            Text("忽略此版本", color = OsmTokens.TextSecondary)
                        }
                    }
                    TextButton(onClick = { appState.dismissUpdateDialog() }) {
                        Text(
                            if (update.phase == AppUpdatePhase.Available) "稍后再说" else "关闭",
                            color = OsmTokens.TextSecondary,
                        )
                    }
                }
            }
        },
    )
}
