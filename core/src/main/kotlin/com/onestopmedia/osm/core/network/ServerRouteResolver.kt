package com.onestopmedia.osm.core.network

import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import com.onestopmedia.osm.core.model.ProbedInstance
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.util.Locale

sealed class ServerRouteException(message: String) : Exception(message) {
    class InvalidEntryUrl : ServerRouteException("服务器入口地址无效")
    class UntrustedRedirect(location: String) : ServerRouteException("重定向地址不可信，请检查 HTTPS 媒体入口和直连域名：$location")
    class MissingServerIdentity : ServerRouteException("缺少媒体服务器身份标识")
    class ServerIdentityMismatch(expected: String, actual: String) :
        ServerRouteException("媒体服务器身份不一致（预期 $expected，实际 $actual），请核对入口地址")
    class ProbeFailed(detail: String) : ServerRouteException(detail)
}

/**
 * Faithful Kotlin port of `osm-ios`'s `OSMServerRouteResolver` & `OSM-TV`'s `ServerRoute`.
 *
 * Accounts always keep the stable user-facing entry URL (e.g. `https://media.example.com`).
 * Transport transparently tracks transient Cloudflare dynamic-port redirects
 * (`https://direct.<host>:<port>`, `https://direct-<host>:<port>`, or same-host port changes),
 * while strictly rejecting untrusted redirect targets so tokens never leak.
 */
class ServerRouteResolver(
    private val ttlMs: Long = 120_000L,
    private val minReprobeIntervalMs: Long = 5_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onEndpointChange: ((entry: String, endpoint: String) -> Unit)? = null,
    private val probe: suspend (entry: String) -> ProbedInstance,
) {
    private data class RouteEntry(
        val entry: String,
        val serverId: String,
        var target: String? = null,
        var checkedAtMs: Long? = null,
        var lastInvalidatedAtMs: Long? = null,
        var lastNotifiedTarget: String? = null,
    )

    private val mutex = Mutex()
    private val routes = mutableMapOf<String, RouteEntry>()
    @Volatile
    private var dynamicEndpointListener: ((entry: String, endpoint: String) -> Unit)? = onEndpointChange

    fun setEndpointChangeHandler(handler: ((entry: String, endpoint: String) -> Unit)?) {
        dynamicEndpointListener = handler
    }

    suspend fun register(entry: String, instance: ProbedInstance) {
        val normEntry = OsmUrlNormalizer.normalizeBaseUrl(entry)
        if (instance.serverId.isBlank()) throw ServerRouteException.MissingServerIdentity()
        val now = clockMs()
        var notifyTarget: String? = null
        mutex.withLock {
            val existing = routes[normEntry]
            if (existing != null && existing.serverId.isNotEmpty() && existing.serverId != instance.serverId) {
                throw ServerRouteException.ServerIdentityMismatch(existing.serverId, instance.serverId)
            }
            val target = instance.normalizedAddress
            val changed = existing?.lastNotifiedTarget != target
            routes[normEntry] = RouteEntry(
                entry = normEntry,
                serverId = instance.serverId,
                target = target,
                checkedAtMs = now,
                lastInvalidatedAtMs = existing?.lastInvalidatedAtMs,
                lastNotifiedTarget = target,
            )
            if (changed) notifyTarget = target
        }
        notifyTarget?.let { dynamicEndpointListener?.invoke(normEntry, it) }
    }

    suspend fun restore(entry: String, serverId: String) {
        if (serverId.isBlank()) return
        val normEntry = OsmUrlNormalizer.normalizeBaseUrl(entry)
        mutex.withLock {
            val existing = routes[normEntry]
            if (existing == null || existing.serverId != serverId) {
                routes[normEntry] = RouteEntry(entry = normEntry, serverId = serverId)
            }
        }
    }

    suspend fun endpoint(entry: String): String {
        val normEntry = OsmUrlNormalizer.normalizeBaseUrl(entry)
        if (OsmUrlNormalizer.parseUri(normEntry) == null) {
            throw ServerRouteException.InvalidEntryUrl()
        }
        if (!normEntry.startsWith("https://", ignoreCase = true)) {
            return normEntry
        }

        val now = clockMs()
        val cached = mutex.withLock {
            val state = routes[normEntry]
            val target = state?.target
            val checkedAt = state?.checkedAtMs
            if (target != null && checkedAt != null && (now - checkedAt) < ttlMs) {
                target
            } else {
                null
            }
        }
        if (cached != null) return cached

        val probed = probe(normEntry)
        val expectedId = mutex.withLock { routes[normEntry]?.serverId.orEmpty() }
        if (expectedId.isNotEmpty() && probed.serverId.isNotEmpty() && probed.serverId != expectedId) {
            throw ServerRouteException.ServerIdentityMismatch(expectedId, probed.serverId)
        }

        val target = probed.normalizedAddress
        var shouldNotify = false
        mutex.withLock {
            val prev = routes[normEntry]
            shouldNotify = prev?.lastNotifiedTarget != target
            routes[normEntry] = RouteEntry(
                entry = normEntry,
                serverId = probed.serverId.ifEmpty { expectedId },
                target = target,
                checkedAtMs = clockMs(),
                lastInvalidatedAtMs = prev?.lastInvalidatedAtMs,
                lastNotifiedTarget = target,
            )
        }
        if (shouldNotify) {
            dynamicEndpointListener?.invoke(normEntry, target)
        }
        return target
    }

    suspend fun invalidate(entry: String, failedTarget: String, force: Boolean = false): Boolean {
        val normEntry = OsmUrlNormalizer.normalizeBaseUrl(entry)
        val normFailed = OsmUrlNormalizer.normalizeBaseUrl(failedTarget)
        val now = clockMs()
        return mutex.withLock {
            val state = routes[normEntry] ?: return@withLock false
            if (state.target != null && state.target != normFailed && !force) {
                return@withLock false
            }
            val lastInv = state.lastInvalidatedAtMs
            if (!force && lastInv != null && (now - lastInv) < minReprobeIntervalMs) {
                return@withLock false
            }
            state.target = null
            state.checkedAtMs = null
            state.lastInvalidatedAtMs = now
            true
        }
    }

    companion object {
        /**
         * Strict Cloudflare dynamic-port redirect validator matching `osm-ios` and `OSM-TV`:
         * - Both entry and redirect target must be `https://`
         * - No userinfo, query, or fragment
         * - Explicit valid port (`1..65535`)
         * - Target host equals `<host>`, `direct.<host>`, or (for multi-label hosts) `direct-<host>`
         * - Target path equals `<entryPath>/api/health`
         * - Resulting origin differs from entry origin
         */
        fun validatedRedirectDestination(entry: String, location: String): String {
            val normalizedEntry = OsmUrlNormalizer.normalizeBaseUrl(entry)
            val from = OsmUrlNormalizer.parseUri(normalizedEntry)
                ?: throw ServerRouteException.UntrustedRedirect(location)
            val to = runCatching { URI(location.trim()) }.getOrNull()
                ?: throw ServerRouteException.UntrustedRedirect(location)

            val fromScheme = from.scheme?.lowercase(Locale.ROOT)
            val toScheme = to.scheme?.lowercase(Locale.ROOT)
            val fromHost = from.host?.lowercase(Locale.ROOT).orEmpty()
            val toHost = to.host?.lowercase(Locale.ROOT).orEmpty()
            val port = to.port

            if (fromScheme != "https" || toScheme != "https" ||
                fromHost.isEmpty() || toHost.isEmpty() ||
                !to.rawUserInfo.isNullOrEmpty() ||
                to.rawQuery != null || to.rawFragment != null ||
                port !in 1..65535
            ) {
                throw ServerRouteException.UntrustedRedirect(location)
            }

            val hostAllowed = when {
                fromHost == toHost -> true
                "direct.$fromHost" == toHost -> true
                fromHost.indexOf('.') != fromHost.lastIndexOf('.') && "direct-$fromHost" == toHost -> true
                else -> false
            }

            val fromBasePath = (from.path ?: "").let { if (it == "/") "" else it.trimEnd('/') }
            val expectedPath = "$fromBasePath/api/health"
            if (!hostAllowed || to.path != expectedPath) {
                throw ServerRouteException.UntrustedRedirect(location)
            }

            val destination = "https://$toHost:$port$fromBasePath"
            if (OsmUrlNormalizer.sameOrigin(normalizedEntry, destination)) {
                throw ServerRouteException.UntrustedRedirect(location)
            }
            return destination
        }
    }
}
