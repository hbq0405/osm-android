package com.onestopmedia.osm.android.ui.home

import com.onestopmedia.osm.android.state.ActiveSession
import com.onestopmedia.osm.core.model.MediaItem
import com.onestopmedia.osm.core.model.MusicGroup
import com.onestopmedia.osm.core.model.PhotoAsset
import com.onestopmedia.osm.core.network.OsmApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

data class HomeSectionState<T>(
    val value: List<T>? = null,
    val error: String? = null,
    val requestId: Int = 0,
) {
    val items: List<T> get() = value.orEmpty()
    val isUnknown: Boolean get() = items.isEmpty() && (value == null || error != null)
    val isLoadingFirst: Boolean get() = value == null && error == null
    val needsLoad: Boolean get() = isUnknown && (error != null || requestId == 0)
}

sealed interface HomeLatestItem {
    val id: String

    data class Media(val item: MediaItem) : HomeLatestItem {
        override val id: String get() = item.id
    }

    data class Album(val group: MusicGroup) : HomeLatestItem {
        override val id: String get() = "album-${group.key.ifBlank { group.name }}"
    }

    data class Photo(val photo: PhotoAsset) : HomeLatestItem {
        override val id: String get() = "photo-${photo.id}"
    }
}

data class HomeFeedSnapshot(
    val sessionId: String = "",
    val recommendations: HomeSectionState<MediaItem> = HomeSectionState(),
    val resume: HomeSectionState<MediaItem> = HomeSectionState(),
    val libraries: HomeSectionState<MediaItem> = HomeSectionState(),
    val photoCounts: Map<String, Int> = emptyMap(),
    val latestLibraries: List<MediaItem> = emptyList(),
    val latest: Map<String, HomeSectionState<HomeLatestItem>> = emptyMap(),
    val isRefreshing: Boolean = false,
) {
    /** Recommendations, or what is being watched when there are none; `null` while undecided. */
    val heroItems: List<MediaItem>?
        get() {
            val recs = recommendations.value
            if (recs == null) return null
            if (recs.isNotEmpty()) return recs
            if (resume.value == null && resume.error == null) return null
            if (resume.items.isEmpty() && recommendations.error != null) return null
            return resume.items.take(5)
        }

    /** Set only when all primary sections failed and there is nothing to show at all. */
    val totalFailure: String?
        get() {
            if (recommendations.items.isNotEmpty() || resume.items.isNotEmpty() || libraries.items.isNotEmpty()) {
                return null
            }
            if (recommendations.error == null || resume.error == null) return null
            return libraries.error
        }

    val hasPendingLatestFirstLoad: Boolean
        get() = latestLibraries.any { latest[it.id]?.isLoadingFirst != false }
}

/**
 * Progressive, independent-section Home feed controller (1:1 port of `osm-ios`'s `HomeFeed.swift`).
 * Each section loads concurrently and renders immediately without blocking other sections or
 * swallowing recoverable errors.
 */
class HomeFeedController(
    private val appScope: CoroutineScope,
) {
    private val _state = MutableStateFlow(HomeFeedSnapshot())
    val state: StateFlow<HomeFeedSnapshot> = _state.asStateFlow()

    private val latestRunId = AtomicInteger(0)
    private var loadedRevision: Long = -1L

    fun resetForSession(sessionId: String) {
        if (_state.value.sessionId == sessionId) return
        latestRunId.incrementAndGet()
        loadedRevision = -1L
        _state.value = HomeFeedSnapshot(sessionId = sessionId)
    }

    fun clear() {
        latestRunId.incrementAndGet()
        loadedRevision = -1L
        _state.value = HomeFeedSnapshot()
    }

    fun syncForScreen(session: ActiveSession, refreshRevision: Long) {
        if (_state.value.sessionId != session.id) {
            resetForSession(session.id)
        }
        val shouldFullReload = loadedRevision != -1L && loadedRevision != refreshRevision
        loadedRevision = refreshRevision
        appScope.launch {
            if (shouldFullReload) {
                loadAll(session, showRefreshing = false)
            } else {
                loadMissing(session)
            }
        }
    }

    suspend fun loadAll(session: ActiveSession, showRefreshing: Boolean = true) {
        resetForSession(session.id)
        if (showRefreshing) {
            _state.update { it.copy(isRefreshing = true) }
        }
        try {
            coroutineScope {
                val recJob = async { loadRecommendations(session) }
                val resumeJob = async { loadResume(session) }
                val libJob = async { loadLibraries(session) }
                recJob.await()
                resumeJob.await()
                libJob.await()
            }
        } finally {
            if (_state.value.sessionId == session.id) {
                _state.update { it.copy(isRefreshing = false) }
            }
        }
    }

    suspend fun loadMissing(session: ActiveSession) {
        resetForSession(session.id)
        val snap = _state.value
        coroutineScope {
            if (snap.recommendations.needsLoad) {
                launch { loadRecommendations(session) }
            }
            if (snap.resume.needsLoad) {
                launch { loadResume(session) }
            }
            if (snap.libraries.needsLoad) {
                launch { loadLibraries(session) }
            } else {
                val failedLatest = snap.latestLibraries.filter { snap.latest[it.id]?.needsLoad == true }
                if (failedLatest.isNotEmpty()) {
                    launch { loadLatestBatch(failedLatest, session, latestRunId.get()) }
                }
            }
        }
    }

    suspend fun loadRecommendations(session: ActiveSession) {
        loadSection(
            session = session,
            read = { it.recommendations },
            write = { snap, sec -> snap.copy(recommendations = sec) },
        ) { api ->
            api.fetchPersonalRecommendations(limit = 6)
        }
    }

    suspend fun loadResume(session: ActiveSession) {
        loadSection(
            session = session,
            read = { it.resume },
            write = { snap, sec -> snap.copy(resume = sec) },
        ) { api ->
            api.fetchResumeItems(limit = 16)
        }
    }

    suspend fun loadLibraries(session: ActiveSession) {
        val runId = latestRunId.incrementAndGet()
        loadSection(
            session = session,
            read = { it.libraries },
            write = { snap, sec -> snap.copy(libraries = sec) },
        ) { api ->
            api.fetchLibraryViews()
        }
        if (latestRunId.get() != runId || _state.value.sessionId != session.id) return

        val views = _state.value.libraries.items
        if (views.isEmpty()) {
            _state.update { it.copy(latestLibraries = emptyList()) }
            return
        }

        // Fetch photo library counts concurrently in background without delaying shelves
        if (views.any { it.collectionType.equals("photos", ignoreCase = true) || it.isLibraryGroup }) {
            appScope.launch {
                val counts = runCatching { session.api.fetchPhotoLibraryCounts() }.getOrNull()
                if (counts != null && _state.value.sessionId == session.id) {
                    _state.update { it.copy(photoCounts = counts) }
                }
            }
        }

        val expanded = expandGroups(views, session.api)
        if (latestRunId.get() != runId || _state.value.sessionId != session.id) return
        _state.update { it.copy(latestLibraries = expanded) }
        loadLatestBatch(expanded, session, runId)
    }

    private suspend fun loadLatestBatch(
        libraries: List<MediaItem>,
        session: ActiveSession,
        runId: Int,
    ) {
        val semaphore = Semaphore(MAX_PARALLEL_LATEST)
        coroutineScope {
            libraries.map { library ->
                async {
                    semaphore.withPermit {
                        if (latestRunId.get() != runId || _state.value.sessionId != session.id) return@withPermit
                        loadLatest(library, session)
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun loadLatest(library: MediaItem, session: ActiveSession) {
        loadSection(
            session = session,
            read = { it.latest[library.id] ?: HomeSectionState() },
            write = { snap, sec -> snap.copy(latest = snap.latest + (library.id to sec)) },
        ) { api ->
            when (library.collectionType?.lowercase()) {
                "photos" -> {
                    val numericId = OsmApiClient.numericLibraryId(library.id) ?: return@loadSection emptyList()
                    api.fetchPhotos(
                        libraryId = numericId,
                        sort = "created_at",
                        limit = SHELF_SIZE,
                        latestOnly = true,
                    ).items.map { HomeLatestItem.Photo(it) }
                }
                "music" -> {
                    // Songs only tell whether the library is switched on in Latest on the server.
                    val probe = api.fetchLatestItems(parentId = library.id, limit = 1)
                    if (probe.isEmpty()) return@loadSection emptyList()
                    api.fetchMusicGroups(
                        parentId = library.id,
                        tab = "albums",
                        sortBy = "DateCreated",
                        sortOrder = "Descending",
                        limit = SHELF_SIZE,
                    ).items.map { HomeLatestItem.Album(it) }
                }
                else -> {
                    api.fetchLatestItems(parentId = library.id, limit = SHELF_SIZE)
                        .map { HomeLatestItem.Media(it) }
                }
            }
        }
    }

    private suspend fun <T> loadSection(
        session: ActiveSession,
        read: (HomeFeedSnapshot) -> HomeSectionState<T>,
        write: (HomeFeedSnapshot, HomeSectionState<T>) -> HomeFeedSnapshot,
        fetch: suspend (OsmApiClient) -> List<T>,
    ) {
        var reqId = 0
        _state.update { snap ->
            if (snap.sessionId != session.id) return@update snap
            val cur = read(snap)
            reqId = cur.requestId + 1
            write(snap, cur.copy(requestId = reqId, error = null))
        }
        if (reqId == 0) return

        var value: List<T>? = null
        var failure: String? = null
        try {
            value = fetch(session.api)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            failure = e.message?.takeIf { it.isNotBlank() } ?: "加载失败"
        }

        _state.update { snap ->
            if (snap.sessionId != session.id) return@update snap
            val cur = read(snap)
            if (cur.requestId != reqId) return@update snap
            write(
                snap,
                cur.copy(
                    value = value ?: cur.value,
                    error = failure,
                ),
            )
        }
    }

    companion object {
        private const val MAX_PARALLEL_LATEST = 3
        private const val SHELF_SIZE = 14

        /**
         * Expands OSM library groups (`library-group-*` / `sourceType == "group"`) into their
         * child libraries in server order, deduplicating by ID (matching `HomeFeed.swift`).
         */
        suspend fun expandGroups(entries: List<MediaItem>, api: OsmApiClient): List<MediaItem> = coroutineScope {
            val groupEntries = entries.filter { it.isLibraryGroup }
            if (groupEntries.isEmpty()) return@coroutineScope entries
            val members = groupEntries.map { entry ->
                async {
                    val children = runCatching {
                        api.fetchLibraryItems(
                            parentId = entry.id,
                            sortBy = "SortName",
                            sortOrder = "Ascending",
                            limit = 100,
                            recursive = false,
                        ).items
                    }.getOrNull()
                    entry.id to children
                }
            }.awaitAll().toMap()

            val seen = HashSet<String>(entries.size * 2)
            buildList {
                for (entry in entries) {
                    val resolved = members[entry.id] ?: listOf(entry)
                    for (item in resolved) {
                        if (seen.add(item.id)) add(item)
                    }
                }
            }
        }
    }
}
