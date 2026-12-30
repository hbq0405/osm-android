package com.onestopmedia.osm.core.network

import com.onestopmedia.osm.core.model.OsmDiscoveredServer
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import com.onestopmedia.osm.core.model.ServerPublicInfo
import com.onestopmedia.osm.core.model.TvDiscoveryInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
private data class LanHealth(val status: String = "")

/**
 * Local-network OSM server discovery matching `osm-ios`'s `OSMLanDiscovery`.
 */
object OsmLanDiscovery {
    val defaultPorts = listOf(8096, 5257, 8097, 80)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun localSubnetHosts(): List<String> {
        val hosts = linkedSetOf<String>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.interfaceAddresses) {
                val inet = addr.address as? Inet4Address ?: continue
                val bytes = inet.address
                val ip = ((bytes[0].toInt() and 0xFF) shl 24) or
                    ((bytes[1].toInt() and 0xFF) shl 16) or
                    ((bytes[2].toInt() and 0xFF) shl 8) or
                    (bytes[3].toInt() and 0xFF)
                hosts += hostsAround(ip, addr.networkPrefixLength.toInt())
            }
        }
        return hosts.toList()
    }

    fun hostsAround(address: Int, prefix: Int): List<String> {
        fun format(ip: Int): String =
            "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"
        if (prefix !in 1..30) return emptyList()
        if (!OsmUrlNormalizer.isPrivateOrLocalHost(format(address))) return emptyList()
        if (((address ushr 16) and 0xFFFF) == 0xA9FE) return emptyList() // 169.254 link-local
        val effectivePrefix = maxOf(24, prefix)
        val mask = (-1) shl (32 - effectivePrefix)
        val base = address and mask
        val end = base or mask.inv()
        return ((base + 1) until end).map(::format)
    }

    fun discover(hosts: List<String> = localSubnetHosts()): Flow<OsmDiscoveredServer> = channelFlow {
        val client = OkHttpClient.Builder()
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val seenIds = ConcurrentHashMap.newKeySet<String>()
        val semaphore = Semaphore(32)

        coroutineScope {
            hosts.map { host ->
                async {
                    semaphore.withPermit {
                        for (port in defaultPorts) {
                            val found = probeHost(client, host, port)
                            if (found != null && seenIds.add(found.id)) {
                                send(found)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }.flowOn(Dispatchers.IO)

    private fun probeHost(client: OkHttpClient, host: String, port: Int): OsmDiscoveredServer? {
        val entry = "http://$host:$port"
        val baseServer = identify(client, entry) ?: return null
        val discoveryBody = fetchText(client, "$entry/api/system/tv-discovery") ?: return baseServer
        val discovery = runCatching { json.decodeFromString<TvDiscoveryInfo>(discoveryBody) }.getOrNull()
            ?: return baseServer
        val mediaAddress = when {
            !discovery.mediaServerAddress.isNullOrBlank() &&
                OsmUrlNormalizer.extractHost(discovery.mediaServerAddress) == host ->
                OsmUrlNormalizer.normalizeBaseUrl(discovery.mediaServerAddress, preferHttps = false)
            port == (discovery.apiPort ?: 5257) && discovery.mediaServerPort != null ->
                "http://$host:${discovery.mediaServerPort}"
            else -> return baseServer
        }
        if (mediaAddress == entry) return baseServer
        val target = identify(client, mediaAddress) ?: return baseServer
        return if (target.id == baseServer.id) target else null
    }

    private fun identify(client: OkHttpClient, address: String): OsmDiscoveredServer? {
        val healthText = fetchText(client, "$address/api/health") ?: return null
        val health = runCatching { json.decodeFromString<LanHealth>(healthText) }.getOrNull() ?: return null
        if (health.status != "ok") return null
        val infoText = fetchText(client, "$address/api/tv/System/Info/Public") ?: return null
        val info = runCatching { json.decodeFromString<ServerPublicInfo>(infoText) }.getOrNull() ?: return null
        if (!info.isOsmServer || info.id.isBlank()) return null
        return OsmDiscoveredServer(id = info.id, name = info.serverName, address = address)
    }

    private fun fetchText(client: OkHttpClient, url: String): String? = runCatching {
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 200) resp.body?.string() else null
        }
    }.getOrNull()
}
