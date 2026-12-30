package com.onestopmedia.osm.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

sealed interface OsmHomeEvent {
    data class Home(val revision: String) : OsmHomeEvent
    data class Items(val rawJson: String) : OsmHomeEvent
    data object AuthExpired : OsmHomeEvent
}

@Serializable
private data class RevisionPayload(val revision: String? = null)

/**
 * Real-time SSE client for `/api/tv/Users/{id}/Events`.
 * Strictly enforces no cross-origin/downgrade redirects and invalidates dynamic endpoints on close/failure.
 */
object HomeEventsStream {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun observe(api: OsmApiClient, scopedItemId: String? = null): Flow<OsmHomeEvent> = flow {
        val sseClient = api.client.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        while (currentCoroutineContext().isActive) {
            var attemptedBase: String? = null
            try {
                val base = api.currentEndpoint()
                attemptedBase = base
                val query = if (!scopedItemId.isNullOrBlank()) listOf("ItemId" to scopedItemId) else emptyList()
                val url = OsmApiClient.buildUrl(base, "${api.encodedUserPath}/Events", query)
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                api.identity.headers(api.accessToken).forEach { (k, v) -> reqBuilder.header(k, v) }

                sseClient.newCall(reqBuilder.build()).execute().use { resp ->
                    when {
                        resp.code == 401 -> {
                            emit(OsmHomeEvent.AuthExpired)
                            return@flow
                        }
                        resp.code in 300..399 || resp.code != 200 -> {
                            api.invalidateEndpoint(base, force = false)
                        }
                        else -> {
                            val body = resp.body ?: return@use
                            BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                                var currentEvent = ""
                                var currentData = StringBuilder()
                                while (currentCoroutineContext().isActive) {
                                    val line = reader.readLine() ?: break
                                    when {
                                        line.startsWith("event:") -> {
                                            currentEvent = line.removePrefix("event:").trim()
                                        }
                                        line.startsWith("data:") -> {
                                            val chunk = line.removePrefix("data:").trim()
                                            if (currentData.isNotEmpty()) currentData.append('\n')
                                            currentData.append(chunk)
                                        }
                                        line.isEmpty() -> {
                                            val parsed = parseEvent(currentEvent, currentData.toString(), scopedItemId)
                                            if (parsed != null) {
                                                emit(parsed)
                                                if (parsed == OsmHomeEvent.AuthExpired) return@flow
                                            }
                                            currentEvent = ""
                                            currentData = StringBuilder()
                                        }
                                    }
                                }
                            }
                            if (currentCoroutineContext().isActive) {
                                api.invalidateEndpoint(base, force = false)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                if (!currentCoroutineContext().isActive) break
                attemptedBase?.let { api.invalidateEndpoint(it, force = false) }
            }
            delay(3_000L)
        }
    }.flowOn(Dispatchers.IO)

    fun parseEvent(event: String, data: String, scopedItemId: String? = null): OsmHomeEvent? {
        if (event == "auth-expired") return OsmHomeEvent.AuthExpired
        if (data.isEmpty()) return null
        val expected = if (scopedItemId.isNullOrBlank()) "home" else "items"
        if (event != expected) return null
        return if (expected == "home") {
            val revision = runCatching { json.decodeFromString<RevisionPayload>(data).revision }.getOrNull() ?: data
            OsmHomeEvent.Home(revision)
        } else {
            OsmHomeEvent.Items(data)
        }
    }
}
