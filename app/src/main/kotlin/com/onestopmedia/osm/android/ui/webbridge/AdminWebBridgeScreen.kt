package com.onestopmedia.osm.android.ui.webbridge

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.onestopmedia.osm.android.state.OsmAppState
import com.onestopmedia.osm.android.state.WebBridgeDestination
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import com.onestopmedia.osm.designsystem.LocalOsmTheme
import com.onestopmedia.osm.designsystem.OsmTokens
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cookie
import kotlin.coroutines.resume

/**
 * Strictly isolated Admin WebView bridge (1:1 port of `osm-ios`'s `OSMWebBridgeSheet`):
 * 1. Clears all previous WebView cookies, WebStorage, and cache before opening.
 * 2. Exchanges the active `X-Emby-Token` via `POST /api/tv/auth/browser-session`.
 * 3. Fails closed with an error if issuance fails or returns empty cookies (NEVER falls back).
 * 4. Injects issued cookies ONLY for the verified server origin and blocks all cross-origin / downgrade navigations.
 */
@Composable
fun AdminWebBridgeScreen(
    appState: OsmAppState,
    destination: WebBridgeDestination,
    onClose: () -> Unit,
) {
    val ui by appState.uiState.collectAsState()
    val session = ui.session
    val accent = LocalOsmTheme.current.accent

    var readyUrl by remember { mutableStateOf<String?>(null) }
    var allowedOrigin by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(session?.id, destination.path) {
        readyUrl = null
        allowedOrigin = null
        errorMessage = null

        if (session == null || !session.user.isAdministrator) {
            errorMessage = "当前账号没有管理员权限"
            return@LaunchedEffect
        }

        try {
            clearIsolatedWebStorage()
            val endpoint = session.api.currentEndpoint()
            val cookies = session.api.issueBrowserSessionCookies()
            if (cookies.isEmpty()) {
                errorMessage = "服务器未签发有效的后台浏览器会话，已中止打开以防止串号"
                return@LaunchedEffect
            }
            val normalizedPath = if (destination.path.startsWith("/")) destination.path else "/${destination.path}"
            val targetUrl = endpoint + normalizedPath
            if (!OsmUrlNormalizer.sameOrigin(targetUrl, endpoint)) {
                errorMessage = "目标管理页地址与当前服务器不同源，已拦截"
                return@LaunchedEffect
            }
            injectCookiesForOrigin(endpoint, cookies)
            allowedOrigin = endpoint
            readyUrl = targetUrl
        } catch (e: Exception) {
            errorMessage = e.message ?: "后台会话签发失败"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = OsmTokens.Canvas) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(destination.title, style = MaterialTheme.typography.titleMedium, color = OsmTokens.TextPrimary, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = OsmTokens.TextPrimary)
                }
            }
            HorizontalDivider(color = OsmTokens.Hairline)

            when {
                !errorMessage.isNullOrBlank() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(errorMessage!!, color = OsmTokens.Crimson)
                        Button(onClick = onClose) { Text("关闭") }
                    }
                }
                readyUrl == null || allowedOrigin == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = accent)
                        Text("正在签发隔离管理员会话…", color = OsmTokens.TextSecondary)
                    }
                }
                else -> IsolatedOriginWebView(
                    url = readyUrl!!,
                    allowedOrigin = allowedOrigin!!,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun IsolatedOriginWebView(
    url: String,
    allowedOrigin: String,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                clearCache(true)
                clearHistory()
                clearFormData()
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val dest = request?.url?.toString() ?: return true
                        // Block all cross-origin or scheme-downgraded navigations
                        return !OsmUrlNormalizer.isTrustedSameOriginRedirect(allowedOrigin, dest)
                    }
                }
                loadUrl(url)
            }
        },
        modifier = modifier,
    )
}

private suspend fun clearIsolatedWebStorage() {
    WebStorage.getInstance().deleteAllData()
    val cm = CookieManager.getInstance()
    suspendCancellableCoroutine { cont ->
        cm.removeAllCookies {
            cm.flush()
            cont.resume(Unit)
        }
    }
}

private suspend fun injectCookiesForOrigin(origin: String, cookies: List<Cookie>) {
    val cm = CookieManager.getInstance()
    cm.setAcceptCookie(true)
    for (cookie in cookies) {
        suspendCancellableCoroutine { cont ->
            cm.setCookie(origin, cookie.toString()) {
                cont.resume(Unit)
            }
        }
    }
    cm.flush()
}
