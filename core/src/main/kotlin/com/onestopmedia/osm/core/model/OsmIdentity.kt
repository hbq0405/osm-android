package com.onestopmedia.osm.core.model

import kotlinx.serialization.Serializable
import java.net.URI
import java.util.Locale

data class OsmClientIdentity(
    val clientName: String = "OSM Android",
    val deviceName: String = "Android",
    val deviceId: String = "osm-android-device",
    val version: String = "0.1.0",
) {
    /** Fixed client User-Agent shared across API calls and 115 302 direct-play streams. */
    val userAgent: String = "OSM-Android/$version (Android)"

    fun embyAuthorizationHeader(token: String? = null): String {
        val safeDevice = deviceName.replace("\"", "'")
        val base = buildString {
            append("MediaBrowser Client=\"").append(clientName).append("\", ")
            append("Device=\"").append(safeDevice).append("\", ")
            append("DeviceId=\"").append(deviceId).append("\", ")
            append("Version=\"").append(version).append("\"")
            if (!token.isNullOrBlank()) {
                append(", Token=\"").append(token).append("\"")
            }
        }
        return base
    }

    fun headers(token: String? = null): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        put("X-Emby-Authorization", embyAuthorizationHeader(token))
        if (!token.isNullOrBlank()) {
            put("X-Emby-Token", token)
            put("X-MediaBrowser-Token", token)
        }
    }
}

@Serializable
data class OsmPreferenceScope(
    val serverEntry: String,
    val userId: String,
) {
    val key: String
        get() = if (serverEntry.isEmpty() && userId.isEmpty()) {
            "global"
        } else {
            "${OsmUrlNormalizer.normalizeBaseUrl(serverEntry)}|$userId"
        }

    companion object {
        val Global = OsmPreferenceScope("", "")
    }
}

@Serializable
data class OsmSavedServer(
    val serverEntry: String,
    val serverId: String,
    val serverName: String,
    val allowCleartextHttp: Boolean = false,
    val lastUsedAtEpochMs: Long = System.currentTimeMillis(),
) {
    val id: String get() = serverId.ifEmpty { OsmUrlNormalizer.normalizeBaseUrl(serverEntry) }
}

@Serializable
data class OsmSavedAccount(
    val serverEntry: String,
    val serverId: String,
    val serverName: String,
    val userId: String,
    val username: String,
    val primaryImageTag: String? = null,
    val isAdministrator: Boolean = false,
    val canDiscover: Boolean = false,
    val hasMusicLibrary: Boolean = false,
    val privateAccount: Boolean = false,
    val keepSignedIn: Boolean = true,
    val savePassword: Boolean = false,
    val lastUsedAtEpochMs: Long = System.currentTimeMillis(),
) {
    val id: String get() = "${OsmUrlNormalizer.normalizeBaseUrl(serverEntry)}|$userId"
    val scope: OsmPreferenceScope get() = OsmPreferenceScope(OsmUrlNormalizer.normalizeBaseUrl(serverEntry), userId)

    fun movedTo(server: OsmSavedServer): OsmSavedAccount = copy(
        serverEntry = OsmUrlNormalizer.normalizeBaseUrl(server.serverEntry),
        serverId = server.serverId,
        serverName = server.serverName,
    )
}

@Serializable
data class OsmDiscoveredServer(
    val id: String,
    val name: String,
    val address: String,
)

object OsmUrlNormalizer {
    fun normalizeBaseUrl(raw: String, preferHttps: Boolean = true): String {
        var value = raw.trim()
        while (value.endsWith("/")) {
            value = value.dropLast(1)
        }
        if (value.isNotEmpty() &&
            !value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            value = (if (preferHttps) "https://" else "http://") + value
        }
        return value
    }

    fun parseUri(raw: String): URI? = runCatching {
        val uri = URI(raw.trim())
        if (uri.scheme.isNullOrBlank() || uri.host.isNullOrBlank()) null else uri
    }.getOrNull()

    fun effectivePort(uri: URI): Int {
        if (uri.port > 0) return uri.port
        return if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
    }

    fun sameOrigin(lhs: URI, rhs: URI): Boolean {
        val ls = lhs.scheme?.lowercase(Locale.ROOT) ?: return false
        val rs = rhs.scheme?.lowercase(Locale.ROOT) ?: return false
        val lh = lhs.host?.lowercase(Locale.ROOT) ?: return false
        val rh = rhs.host?.lowercase(Locale.ROOT) ?: return false
        return ls == rs && lh == rh && effectivePort(lhs) == effectivePort(rhs)
    }

    fun sameOrigin(lhs: String, rhs: String): Boolean {
        val a = parseUri(lhs) ?: return false
        val b = parseUri(rhs) ?: return false
        return sameOrigin(a, b)
    }

    /**
     * Strict redirect validation for credentialed requests (auth, API, SSE, WebBridge).
     * Disallows scheme downgrades (HTTPS -> HTTP), cross-host redirects, port changes, and embedded userinfo.
     */
    fun isTrustedSameOriginRedirect(source: URI, destination: URI): Boolean {
        val destScheme = destination.scheme?.lowercase(Locale.ROOT) ?: return false
        if (destScheme != "http" && destScheme != "https") return false
        if (!destination.rawUserInfo.isNullOrEmpty()) return false
        return sameOrigin(source, destination)
    }

    fun isTrustedSameOriginRedirect(source: String, destination: String): Boolean {
        val s = parseUri(source) ?: return false
        val d = parseUri(destination) ?: return false
        return isTrustedSameOriginRedirect(s, d)
    }

    fun isHttps(raw: String): Boolean = parseUri(raw)?.scheme.equals("https", ignoreCase = true)

    fun extractHost(raw: String): String = parseUri(normalizeBaseUrl(raw))?.host.orEmpty()

    /** Heuristic check for LAN / loopback / VPN hosts for cleartext HTTP UI warnings. */
    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        val trimmed = rawHost.trim().lowercase(Locale.ROOT).trim('[', ']')
        if (trimmed.isEmpty()) return false
        if (trimmed == "localhost" || trimmed == "::1" ||
            trimmed.endsWith(".local") || trimmed.endsWith(".lan") || trimmed.endsWith(".internal")
        ) {
            return true
        }
        if ((trimmed.startsWith("fe80:") || trimmed.startsWith("fc") || trimmed.startsWith("fd")) &&
            trimmed.contains(':')
        ) {
            return true
        }
        val parts = trimmed.split('.')
        if (parts.size == 4) {
            val octets = parts.mapNotNull { it.toIntOrNull() }
            if (octets.size == 4 && octets.all { it in 0..255 }) {
                val a = octets[0]
                val b = octets[1]
                if (a == 10 || a == 127) return true
                if (a == 192 && b == 168) return true
                if (a == 169 && b == 254) return true
                if (a == 172 && b in 16..31) return true
                if (a == 100 && b in 64..127) return true // RFC 6598 CGNAT / Tailscale
            }
        }
        return false
    }
}
