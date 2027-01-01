package com.onestopmedia.osm.core

import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.*
import com.onestopmedia.osm.core.storage.InMemoryKeyValueStorage
import com.onestopmedia.osm.core.storage.PlaybackPreferencesStore
import com.onestopmedia.osm.core.storage.SecureSessionStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class OsmCoreTests {

    @Test
    fun urlNormalizer_blocksCrossOriginAndDowngradeRedirects() {
        assertTrue(
            OsmUrlNormalizer.isTrustedSameOriginRedirect(
                "https://media.example.com/api/tv/Users/Me",
                "https://media.example.com/api/tv/Users/Me/",
            ),
        )
        assertFalse(
            OsmUrlNormalizer.isTrustedSameOriginRedirect(
                "https://media.example.com/api/tv/Users/Me",
                "http://media.example.com/api/tv/Users/Me",
            ),
        )
        assertFalse(
            OsmUrlNormalizer.isTrustedSameOriginRedirect(
                "https://media.example.com/api/tv/Users/Me",
                "https://evil.example.com/api/tv/Users/Me",
            ),
        )
        assertFalse(
            OsmUrlNormalizer.isTrustedSameOriginRedirect(
                "https://media.example.com:8443/api/tv/Users/Me",
                "https://media.example.com:9443/api/tv/Users/Me",
            ),
        )
        assertFalse(
            OsmUrlNormalizer.isTrustedSameOriginRedirect(
                "https://media.example.com/api",
                "https://user:pass@media.example.com/api",
            ),
        )
    }

    @Test
    fun privateHostHeuristic_distinguishesLanAndPublic() {
        assertTrue(OsmUrlNormalizer.isPrivateOrLocalHost("192.168.1.10"))
        assertTrue(OsmUrlNormalizer.isPrivateOrLocalHost("10.0.0.5"))
        assertTrue(OsmUrlNormalizer.isPrivateOrLocalHost("172.16.4.2"))
        assertTrue(OsmUrlNormalizer.isPrivateOrLocalHost("100.100.10.2")) // Tailscale CGNAT
        assertTrue(OsmUrlNormalizer.isPrivateOrLocalHost("nas.local"))
        assertFalse(OsmUrlNormalizer.isPrivateOrLocalHost("media.example.com"))
        assertFalse(OsmUrlNormalizer.isPrivateOrLocalHost("1.1.1.1"))
    }

    @Test
    fun cloudflareDynamicPortValidation_acceptsValidAndRejectsUntrusted() {
        assertEquals(
            "https://direct.media.example.com:24443",
            ServerRouteResolver.validatedRedirectDestination(
                "https://media.example.com",
                "https://direct.media.example.com:24443/api/health",
            ),
        )
        assertEquals(
            "https://direct-media.example.com:24443",
            ServerRouteResolver.validatedRedirectDestination(
                "https://media.example.com",
                "https://direct-media.example.com:24443/api/health",
            ),
        )
        assertEquals(
            "https://media.example.com:24443",
            ServerRouteResolver.validatedRedirectDestination(
                "https://media.example.com",
                "https://media.example.com:24443/api/health",
            ),
        )

        val invalidLocations = listOf(
            "http://direct.media.example.com:24443/api/health",
            "https://attacker.com:24443/api/health",
            "https://direct.media.example.com/api/health", // missing explicit port
            "https://direct.media.example.com:24443/other",
            "https://direct.media.example.com:24443/api/health?foo=bar",
        )
        for (bad in invalidLocations) {
            assertThrows(ServerRouteException.UntrustedRedirect::class.java) {
                ServerRouteResolver.validatedRedirectDestination("https://media.example.com", bad)
            }
        }
    }

    @Test
    fun serverRouteResolver_verifiesServerIdAndHandlesInvalidation() = runTest {
        var now = 1_000L
        var calls = 0
        val resolver = ServerRouteResolver(
            ttlMs = 60_000L,
            minReprobeIntervalMs = 5_000L,
            clockMs = { now },
        ) {
            calls++
            if (calls == 1) {
                ProbedInstance("https://direct.media.example.com:10001", "srv-1", "Home OSM")
            } else {
                ProbedInstance("https://direct.media.example.com:10002", "srv-1", "Home OSM")
            }
        }

        val ep1 = resolver.endpoint("https://media.example.com")
        assertEquals("https://direct.media.example.com:10001", ep1)
        assertEquals(1, calls)

        // Cached within TTL
        now += 10_000L
        assertEquals(ep1, resolver.endpoint("https://media.example.com"))
        assertEquals(1, calls)

        // Force invalidation triggers reprobe to new port
        assertTrue(resolver.invalidate("https://media.example.com", ep1, force = true))
        val ep2 = resolver.endpoint("https://media.example.com")
        assertEquals("https://direct.media.example.com:10002", ep2)
        assertEquals(2, calls)
    }

    @Test
    fun playbackAddressResolver_neverLeaksTokenToThirdPartyOrExternalIso() {
        val identity = OsmClientIdentity(version = "0.1.0")
        val externalSource = MediaSource(
            id = "src-iso",
            directStreamUrl = "https://cdn115.example.net/file/movie.iso?sign=abc",
            container = "iso",
            blurayPlaylist = 1,
        )
        val extReq = PlaybackAddressResolver.resolveVideoRequest(
            itemId = "item-1",
            source = externalSource,
            playSessionId = "ps-1",
            serverEndpoint = "https://media.example.com",
            accessToken = "secret-token-xyz",
            identity = identity,
        )
        assertFalse(extReq.isSameOriginServer)
        assertEquals(identity.userAgent, extReq.headers["User-Agent"])
        assertNull(extReq.headers["X-Emby-Token"])
        assertNull(extReq.headers["X-Emby-Authorization"])
        assertNull(extReq.headers["Authorization"])

        val localSource = MediaSource(id = "src-local", directStreamUrl = "/api/tv/Videos/item-1/stream?Static=true")
        val localReq = PlaybackAddressResolver.resolveVideoRequest(
            itemId = "item-1",
            source = localSource,
            playSessionId = "ps-1",
            serverEndpoint = "https://media.example.com",
            accessToken = "secret-token-xyz",
            identity = identity,
        )
        assertTrue(localReq.isSameOriginServer)
        assertEquals("secret-token-xyz", localReq.headers["X-Emby-Token"])
    }

    @Test
    fun imageCacheKey_stripsTokenAndDynamicPortAndPartitionsByScope() {
        val scopeA = OsmPreferenceScope("https://media.example.com", "user-a")
        val scopeB = OsmPreferenceScope("https://media.example.com", "user-b")

        val keyPort1 = OsmImageCacheKey.make(
            "https://direct.media.example.com:12345/api/tv/Items/42/Images/Primary?maxWidth=480&X-Emby-Token=secret1&tag=abc",
            scopeA,
        )
        val keyPort2 = OsmImageCacheKey.make(
            "https://direct.media.example.com:54321/api/tv/Items/42/Images/Primary?tag=abc&api_key=secret2&maxWidth=480",
            scopeA,
        )
        val keyUserB = OsmImageCacheKey.make(
            "https://direct.media.example.com:12345/api/tv/Items/42/Images/Primary?maxWidth=480&X-Emby-Token=secretB&tag=abc",
            scopeB,
        )

        assertNotNull(keyPort1)
        assertEquals(keyPort1, keyPort2)
        assertFalse(keyPort1!!.contains("secret1"))
        assertFalse(keyPort1.contains("12345"))
        assertNotEquals(keyPort1, keyUserB)
        assertNull(OsmImageCacheKey.make("https://media.example.com/img.jpg", OsmPreferenceScope.Global))
    }

    @Test
    fun secureSessionStore_separatesKeepSignedInFromOptInSavePassword() {
        val store = SecureSessionStore(InMemoryKeyValueStorage())
        val acct = OsmSavedAccount(
            serverEntry = "https://media.example.com",
            serverId = "s1",
            serverName = "OSM",
            userId = "u1",
            username = "alice",
            keepSignedIn = true,
            savePassword = false,
        )
        store.saveAccount(acct, accessToken = "tok-123", password = "plain-password")
        assertEquals("tok-123", store.getAccessToken(acct.id))
        assertNull("Password must NOT be stored when savePassword is false", store.getSavedPassword(acct.id))

        val optedIn = acct.copy(savePassword = true)
        store.saveAccount(optedIn, accessToken = "tok-123", password = "plain-password")
        assertEquals("plain-password", store.getSavedPassword(optedIn.id))

        store.removeAccount(optedIn.id)
        assertNull(store.getAccessToken(optedIn.id))
        assertNull(store.getSavedPassword(optedIn.id))
    }

    @Test
    fun preferencesStore_isolatesSearchHistoryAndSeasonAudioLockPerAccount() {
        val store = PlaybackPreferencesStore(InMemoryKeyValueStorage())
        val scopeA = OsmPreferenceScope("https://srv1.example.com", "alice")
        val scopeB = OsmPreferenceScope("https://srv1.example.com", "bob")

        store.recordSearch(scopeA, "沙丘")
        store.setSeasonAudioLock(scopeA, "season-1", 2)

        assertEquals(listOf("沙丘"), store.searchHistory(scopeA))
        assertTrue(store.searchHistory(scopeB).isEmpty())
        assertEquals(2, store.seasonAudioLock(scopeA, "season-1"))
        assertNull(store.seasonAudioLock(scopeB, "season-1"))
    }

    @Test
    fun skipSegmentsAndTrackPreselector_andMusicPhotoModels() {
        val chapters = listOf(
            ChapterMarker(name = "片头", markerType = "IntroStart", startPositionTicks = 0L, endPositionTicks = 900_000_000L),
            ChapterMarker(name = "广告贴片", markerType = "AdStart", startPositionTicks = 1_200_000_000L, endPositionTicks = 1_500_000_000L),
            ChapterMarker(name = "片尾", markerType = "CreditsStart", startPositionTicks = 24_000_000_000L),
        )
        val segments = SkipSegmentExtractor.extract(chapters, totalDurationSeconds = 2600.0)
        assertEquals(3, segments.size)
        assertEquals(SkipSegmentKind.Intro, segments[0].kind)
        assertEquals(SkipSegmentKind.Ad, segments[1].kind)
        assertEquals(SkipSegmentKind.Outro, segments[2].kind)
        assertEquals(2600.0, segments[2].endSeconds, 0.01)

        val source = MediaSource(
            id = "ms-1",
            mediaStreams = listOf(
                MediaStream(index = 1, type = "Audio", language = "eng", isDefault = true),
                MediaStream(index = 2, type = "Audio", language = "jpn"),
                MediaStream(index = 3, type = "Audio", language = "zho"),
            ),
        )
        // Per-season lock (ordinal 1 -> index 2) overrides language priority
        assertEquals(2, TrackPreselector.selectAudioStreamIndex(source, lockedAudioOrdinal = 1, audioLangPriority = listOf("zh")))
        // Without lock, language priority selects index 3 (zho)
        assertEquals(3, TrackPreselector.selectAudioStreamIndex(source, lockedAudioOrdinal = null, audioLangPriority = listOf("zh")))

        // LRC lyrics & active index
        val lyrics = LrcParser.parse("[00:10.50]第一句\n[00:25.00]第二句")
        assertEquals(2, lyrics.size)
        assertEquals(0, LrcParser.activeLineIndex(lyrics, 12_000L))
        assertEquals(1, LrcParser.activeLineIndex(lyrics, 30_000L))

        // Leap year month range
        assertEquals("2024-02-01" to "2024-02-29", PhotoTimelineMonth("2024-02", 12).dateRange())

        // Danmaku binary search
        val tl = DanmakuTimeline(
            listOf(
                DanmakuComment(time = 15.0, text = "b"),
                DanmakuComment(time = 5.0, text = "a"),
                DanmakuComment(time = 25.0, text = "c"),
            ),
        )
        assertEquals(listOf("b"), tl.slice(afterStart = 10.0, upToEnd = 20.0).map { it.text })
    }

    @Test
    fun apiClient_blocksCrossOriginRedirectAndRetriesPreferencePutOn409() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = OsmApiClient(serverEntry = base, accessToken = "tok-secret", userId = "u1")

            // 1) Cross-origin redirect must fail with UntrustedRedirect
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://evil.example.com/steal"))
            val ex = runCatching { api.fetchCurrentUser() }.exceptionOrNull()
            assertTrue("Expected UntrustedRedirect, got $ex", ex is OsmApiException.UntrustedRedirect)

            // 2) ClientPreferences concurrent PUT merges unknown keys & retries 409
            val initialPrefsJson = """{"skip_mode":0,"show_home_libraries":true,"home_carousel":true,"card_size":1,"prefer_music_video_audio":false,"theme_color":"","extra_unknown":42,"playback_preferences":{"preferences":{},"global_preferences":{}}}"""
            val updatedPrefsJson = """{"skip_mode":1,"show_home_libraries":true,"home_carousel":true,"card_size":1,"prefer_music_video_audio":false,"theme_color":"","extra_unknown":42,"playback_preferences":{"preferences":{},"global_preferences":{}}}"""
            server.enqueue(MockResponse().setResponseCode(200).setBody(initialPrefsJson))
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"detail":"conflict"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody(initialPrefsJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(updatedPrefsJson))

            val saved = api.savePreference(PreferenceChange.SkipModeChange(SkipMode.AutoSkip))
            assertEquals(SkipMode.AutoSkip, saved.skipMode)

            // Verify SSE parser
            assertEquals(OsmHomeEvent.AuthExpired, HomeEventsStream.parseEvent("auth-expired", ""))
            assertEquals(OsmHomeEvent.Home("rev-9"), HomeEventsStream.parseEvent("home", """{"revision":"rev-9"}"""))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun itemsPage_decodesTopLevelArrayAndPagedObject() {
        val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

        val arrayPayload = """[{"Id":"m1","Name":"流浪地球","Type":"Movie"},{"Id":"m2","Name":"三体","Type":"Series"}]"""
        val arrayPage = json.decodeFromString<ItemsPage<MediaItem>>(arrayPayload)
        assertEquals(2, arrayPage.items.size)
        assertEquals(2, arrayPage.totalRecordCount)
        assertEquals(0, arrayPage.startIndex)
        assertEquals("m1", arrayPage.items[0].id)
        assertEquals("三体", arrayPage.items[1].name)

        val objectPayload = """{"Items":[{"Id":"m3","Name":"繁花","Type":"Series"}],"TotalRecordCount":42,"StartIndex":10,"NextStartIndex":20}"""
        val objectPage = json.decodeFromString<ItemsPage<MediaItem>>(objectPayload)
        assertEquals(1, objectPage.items.size)
        assertEquals(42, objectPage.totalRecordCount)
        assertEquals(10, objectPage.startIndex)
        assertEquals(20, objectPage.nextStartIndex)
        assertEquals("m3", objectPage.items[0].id)
    }

    @Test
    fun apiClient_usesPersonalRecommendationsPathAndParsesArrayLatestItems() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = OsmApiClient(serverEntry = base, accessToken = "tok-1", userId = "u1")

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"Items":[{"Id":"rec-1","Name":"沙丘2","Type":"Movie"}],"TotalRecordCount":1}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[{"Id":"lat-1","Name":"奥本海默","Type":"Movie"},{"Id":"lat-2","Name":"进击的巨人","Type":"Series"}]""",
                ),
            )

            val recs = api.fetchPersonalRecommendations(limit = 6)
            assertEquals(listOf("rec-1"), recs.map { it.id })
            val recReq = server.takeRequest()
            assertTrue(
                "Expected PersonalRecommendations path, got ${recReq.path}",
                recReq.path?.startsWith("/api/tv/Users/u1/Items/PersonalRecommendations?") == true,
            )

            val latest = api.fetchLatestItems(parentId = "library-1", limit = 14)
            assertEquals(listOf("lat-1", "lat-2"), latest.map { it.id })
            val latestReq = server.takeRequest()
            assertTrue(
                "Expected Latest path, got ${latestReq.path}",
                latestReq.path?.startsWith("/api/tv/Users/u1/Items/Latest?") == true,
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun mediaStream_formattedLabelMatchesOsmIosAndSubtitleChoiceResolves() {
        val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
        val source = json.decodeFromString<MediaSource>(
            """
            {
              "Id": "v",
              "SubtitleTranslation": {"Key": "tr-1", "Mode": "translate", "Target": "chs"},
              "MediaStreams": [
                {"Index": 1, "Type": "Audio", "Title": "国语", "DisplayTitle": "国语 (DTS-HD MA 5.1)"},
                {"Index": 2, "Type": "Subtitle", "Language": "chi", "Title": "中文简体", "DisplayTitle": "中文简体 (SUBRIP)"},
                {"Index": 3, "Type": "Subtitle", "Language": "chi", "Title": "中文简体特效（公映·国语）", "DisplayTitle": "中文简体 (PGSSUB)"},
                {"Index": 4, "Type": "Subtitle", "Language": "eng", "Title": "", "DisplayTitle": "英文 (SUBRIP)"}
              ]
            }
            """.trimIndent(),
        )

        assertEquals(listOf("国语 (DTS-HD MA 5.1)"), source.audioStreams.map { it.formattedLabel })
        assertEquals(
            listOf("中文简体", "中文简体特效（公映·国语）", "英文 (SUBRIP)"),
            source.subtitleStreams.map { it.formattedLabel },
        )
        assertEquals("实时翻译（简中）", source.subtitleTranslation?.displayLabel)
        assertEquals("繁简转换（繁中）", SubtitleTranslationPlan(key = "k", mode = "convert", target = "cht").displayLabel)

        // Remembered subtitle choice: Off, Translation, embedded title match, legacy displayTitle match
        assertEquals(SubtitleSelection.Off, source.initialSubtitle(SubtitleChoice.Off))
        assertEquals(SubtitleSelection.Translation, source.initialSubtitle(SubtitleChoice.Translation))
        assertEquals(
            SubtitleSelection.Stream(3),
            source.initialSubtitle(SubtitleChoice.Track(language = "chi", label = "中文简体特效（公映·国语）")),
        )
        assertEquals(
            SubtitleSelection.Stream(3),
            source.initialSubtitle(SubtitleChoice.Track(language = "chi", label = "中文简体 (PGSSUB)")),
        )

        // Account partitioning for remembered subtitle choice
        val store = PlaybackPreferencesStore(InMemoryKeyValueStorage())
        val scopeA = OsmPreferenceScope("https://srv.example.com", "u1")
        val scopeB = OsmPreferenceScope("https://srv.example.com", "u2")
        val choice = SubtitleChoice.Track(language = "chi", label = "中文简体特效（公映·国语）")
        store.setSubtitleChoice(scopeA, "series-1", choice)
        assertEquals(choice, store.subtitleChoice(scopeA, "series-1"))
        assertNull(store.subtitleChoice(scopeB, "series-1"))
    }

    @Test
    fun secureSessionStore_enforcesAdminSavePasswordAndPrivateAccountRules() {
        val store = SecureSessionStore(InMemoryKeyValueStorage())
        assertFalse("savePasswordPreference must default to false", store.savePasswordPreference())

        // 1. Normal account without savePassword
        val normal = OsmSavedAccount(
            serverEntry = "https://osm.example.com",
            serverId = "s1",
            serverName = "Home",
            userId = "u-normal",
            username = "alice",
            isAdministrator = false,
            privateAccount = false,
            keepSignedIn = true,
            savePassword = false,
        )
        store.saveAccount(normal, accessToken = "tok-normal", password = "ignored-password")
        assertEquals("tok-normal", store.getAccessToken(normal.id))
        assertNull("Password must not be stored when savePassword is false", store.getSavedPassword(normal.id))

        // 2. Admin account: default OFF -> opt-in ON -> toggle OFF clears stored password immediately
        val admin = OsmSavedAccount(
            serverEntry = "https://osm.example.com",
            serverId = "s1",
            serverName = "Home",
            userId = "u-admin",
            username = "admin",
            isAdministrator = true,
            privateAccount = false,
            keepSignedIn = true,
            savePassword = false,
        )
        store.saveAccount(admin, accessToken = "tok-admin", password = null)
        assertNull(store.getSavedPassword(admin.id))
        store.setSavePasswordPreference(true)
        assertTrue(store.savePasswordPreference())
        store.updateAccountSavePassword(admin.id, savePassword = true, password = "admin-secret")
        assertEquals("admin-secret", store.getSavedPassword(admin.id))
        assertTrue(store.loadAccounts().first { it.id == admin.id }.savePassword)

        store.updateAccountSavePassword(admin.id, savePassword = false, password = null)
        store.setSavePasswordPreference(false)
        assertNull("Toggling Save Password OFF must immediately clear password", store.getSavedPassword(admin.id))
        assertFalse(store.loadAccounts().first { it.id == admin.id }.savePassword)
        assertFalse(store.savePasswordPreference())

        // 3. Private account: MAY save username metadata, MUST NEVER persist token, password, or activeAccountId
        val priv = OsmSavedAccount(
            serverEntry = "https://osm.example.com",
            serverId = "s1",
            serverName = "Home",
            userId = "u-private",
            username = "secret-user",
            isAdministrator = true,
            privateAccount = true,
            keepSignedIn = true,
            savePassword = true,
        )
        val saved = store.saveAccount(priv, accessToken = "tok-priv", password = "priv-password")
        val persistedPriv = saved.first { it.id == priv.id }
        assertEquals("secret-user", persistedPriv.username)
        assertTrue(persistedPriv.privateAccount)
        assertFalse("Private account must force keepSignedIn=false", persistedPriv.keepSignedIn)
        assertFalse("Private account must force savePassword=false", persistedPriv.savePassword)
        assertNull("Private account must never persist access token", store.getAccessToken(priv.id))
        assertNull("Private account must never persist password", store.getSavedPassword(priv.id))

        store.setActiveAccountId(priv.id)
        assertNull("Private account must never be persisted as active auto-login account", store.getActiveAccountId())

        store.updateAccountSavePassword(priv.id, savePassword = true, password = "forced-password")
        assertNull("Private account must reject updateAccountSavePassword", store.getSavedPassword(priv.id))
    }

    @Test
    fun libraryFacetsAndItems_supportsTagsAndStudiosCompaniesFilters() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = OsmApiClient(serverEntry = base, accessToken = "tok-1", userId = "u1")

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "Genres": ["科幻", "剧情"],
                      "Tags": ["赛博朋克", "时间循环"],
                      "Studios": ["Netflix", "A24", "HBO"],
                      "Years": ["2025", "2024"]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"Items":[{"Id":"m1","Name":"黑镜","Type":"Series"}],"TotalRecordCount":1}""",
                ),
            )

            val facets = api.fetchLibraryFacets("lib-1")
            assertEquals(listOf("科幻", "剧情"), facets.genres)
            assertEquals(listOf("赛博朋克", "时间循环"), facets.tags)
            assertEquals(listOf("Netflix", "A24", "HBO"), facets.resolvedStudios)
            assertEquals(listOf("2025", "2024"), facets.years)
            val facetReq = server.takeRequest()
            assertTrue("Expected /Items/Filters, got ${facetReq.path}", facetReq.path?.startsWith("/Items/Filters?") == true)

            val page = api.fetchLibraryItems(
                parentId = "lib-1",
                filter = LibraryFilter(
                    tags = setOf("赛博朋克"),
                    studios = setOf("Netflix", "A24"),
                ),
            )
            assertEquals(1, page.items.size)
            val itemsReq = server.takeRequest()
            val reqUrl = itemsReq.requestUrl!!
            assertEquals("赛博朋克", reqUrl.queryParameter("Tags"))
            val studiosParam = reqUrl.queryParameter("Studios").orEmpty().split(",").toSet()
            assertEquals(setOf("Netflix", "A24"), studiosParam)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun musicRecommendedAndSort_decodesGoPayloadAndDefaultsToDateCreatedDescending() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = OsmApiClient(serverEntry = base, accessToken = "tok-m", userId = "u1")

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "Latest": [
                        {"Key": "alb-1", "Name": "夜曲", "Artist": "周杰伦", "Count": 12, "ArtworkHash": "hash-abc", "Id": "track-1"}
                      ],
                      "Recent": [
                        {"Id": "track-2", "Name": "晴天", "Type": "Audio"}
                      ],
                      "Frequent": [
                        {"Id": "track-3", "Name": "稻香", "Type": "Audio"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"Items":[{"Key":"alb-1","Name":"夜曲","Count":12,"ArtworkHash":"hash-abc"}],"TotalRecordCount":1}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"Items":[{"Id":"track-2","Name":"晴天","Type":"Audio"}],"TotalRecordCount":1}""",
                ),
            )

            val rec = api.fetchMusicRecommended("music-lib")
            assertEquals(1, rec.resolvedLatestAlbums.size)
            val latestAlbum = rec.resolvedLatestAlbums.first()
            assertEquals("夜曲", latestAlbum.name)
            assertEquals(12, latestAlbum.resolvedCount)
            assertEquals("周杰伦", latestAlbum.resolvedSubtitle)
            assertEquals(listOf("track-2"), rec.resolvedRecentTracks.map { it.id })
            assertEquals(listOf("track-3"), rec.frequent.map { it.id })
            assertEquals(
                "$base/api/image_proxy?cache=hash-abc&maxWidth=320",
                PlaybackAddressResolver.musicArtworkUrl(latestAlbum, base, "tok-m", maxWidth = 320),
            )
            server.takeRequest()

            api.fetchMusicGroups(parentId = "music-lib", tab = "albums")
            val grpUrl = server.takeRequest().requestUrl!!
            assertEquals("DateCreated", grpUrl.queryParameter("SortBy"))
            assertEquals("Descending", grpUrl.queryParameter("SortOrder"))

            api.fetchMusicTracks(MusicTrackQuery(parentId = "music-lib", tab = "songs"))
            val trkUrl = server.takeRequest().requestUrl!!
            assertEquals("DateCreated", trkUrl.queryParameter("SortBy"))
            assertEquals("Descending", trkUrl.queryParameter("SortOrder"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ratingsAndTitleLogo_matchWebRules() {
        val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
        val itemWithLogo = json.decodeFromString<MediaItem>(
            """
            {
              "Id": "mov-1",
              "Name": "盗梦空间",
              "Type": "Movie",
              "DoubanRating": 9.4,
              "IMDbRating": 8.8,
              "CommunityRating": 8.4,
              "CriticRating": 87,
              "UseLogoAsTitle": true,
              "ImageTags": {"Logo": "logo-tag-1"}
            }
            """.trimIndent(),
        )
        assertEquals(
            listOf(RatingSource.Douban, RatingSource.Imdb, RatingSource.Tmdb, RatingSource.FreshTomato),
            itemWithLogo.ratings.map { it.source },
        )
        assertEquals(listOf("9.4", "8.8", "8.4", "87%"), itemWithLogo.ratings.map { it.text })

        val detailLogo = PlaybackAddressResolver.detailTitleLogoUrl(itemWithLogo, "https://osm.example.com", "tok")
        assertTrue(detailLogo?.contains("/api/tv/Items/mov-1/Images/Logo") == true)
        assertNotNull(PlaybackAddressResolver.heroTitleLogoUrl(itemWithLogo, "https://osm.example.com", "tok"))

        val itemWithoutLogoFlag = itemWithLogo.copy(useLogoAsTitle = false)
        assertNull("detailTitleLogoUrl must be null when UseLogoAsTitle=false", PlaybackAddressResolver.detailTitleLogoUrl(itemWithoutLogoFlag, "https://osm.example.com", "tok"))
        assertNull("heroTitleLogoUrl must be null when UseLogoAsTitle=false", PlaybackAddressResolver.heroTitleLogoUrl(itemWithoutLogoFlag, "https://osm.example.com", "tok"))

        val itemDefaultFlag = itemWithLogo.copy(useLogoAsTitle = null)
        assertNull("detailTitleLogoUrl strictly requires UseLogoAsTitle=true (matching Web api.js)", PlaybackAddressResolver.detailTitleLogoUrl(itemDefaultFlag, "https://osm.example.com", "tok"))
        assertNotNull("heroTitleLogoUrl allows logo when UseLogoAsTitle is unset", PlaybackAddressResolver.heroTitleLogoUrl(itemDefaultFlag, "https://osm.example.com", "tok"))
    }

    @Test
    fun photoUrlsAndModels_matchGoBackendRoutesAndShapes() = runTest {
        val base = "https://osm.example.com"
        val thumbUrl = PlaybackAddressResolver.photoImageUrl(42, base, "tok-p", userId = "u1", size = "small")
        assertEquals("https://osm.example.com/api/tv/Users/u1/Photos/42/Image?size=small&api_key=tok-p", thumbUrl)
        val previewUrl = PlaybackAddressResolver.photoImageUrl(42, base, "tok-p", userId = "u1", size = "preview")
        assertEquals("https://osm.example.com/api/tv/Users/u1/Photos/42/Image?size=preview&api_key=tok-p", previewUrl)
        val origUrl = PlaybackAddressResolver.photoImageUrl(42, base, "tok-p", userId = "u1", size = "original")
        assertEquals("https://osm.example.com/api/tv/Users/u1/Photos/42/Image?size=original&api_key=tok-p", origUrl)
        assertFalse("Must never generate broken /Thumb path", thumbUrl?.contains("/Thumb") == true)

        val faceUrl = PlaybackAddressResolver.photoFaceThumbUrl(99, base, "tok-p", userId = "u1")
        assertEquals("https://osm.example.com/api/tv/Users/u1/Photos/Faces/99/Thumb?api_key=tok-p", faceUrl)

        val personWithFace = PhotoPerson(id = 1, name = "Alice", coverAssetId = 42, coverFaceId = 99)
        assertEquals(faceUrl, PlaybackAddressResolver.photoPersonAvatarUrl(personWithFace, base, "tok-p", userId = "u1"))
        val personFallback = PhotoPerson(id = 2, name = "", coverAssetId = 42, coverFaceId = null)
        assertEquals(thumbUrl, PlaybackAddressResolver.photoPersonAvatarUrl(personFallback, base, "tok-p", userId = "u1"))

        val server = MockWebServer()
        server.start()
        try {
            val srvBase = server.url("").toString().trimEnd('/')
            val api = OsmApiClient(serverEntry = srvBase, accessToken = "tok-p", userId = "u1")

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[{"month":"2026-03","count":18,"cover_asset_id":42}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[{"id":7,"name":"小明","photo_count":12,"cover_asset_id":42,"cover_face_id":99}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"cities":[{"country":"中国","admin1":"浙江省","city":"杭州市","count":25,"cover_asset_id":42}]}"""))

            val timeline = api.fetchPhotoTimeline(libraryId = 3)
            assertEquals(1, timeline.resolvedMonths.size)
            assertEquals("2026-03", timeline.resolvedMonths.first().month)
            assertTrue(server.takeRequest().path?.startsWith("/api/tv/Users/u1/Photos/Timeline") == true)

            val people = api.fetchPhotoPeople(libraryId = 3)
            assertEquals(1, people.resolvedPeople.size)
            assertEquals(99, people.resolvedPeople.first().coverFaceId)
            assertTrue(server.takeRequest().path?.startsWith("/api/tv/Users/u1/Photos/People") == true)

            val places = api.fetchPhotoPlaces(libraryId = 3)
            assertEquals(1, places.resolvedPlaces.size)
            assertEquals("杭州市", places.resolvedPlaces.first().displayTitle)
            assertEquals("中国 · 浙江省", places.resolvedPlaces.first().displaySubtitle)
            assertTrue(server.takeRequest().path?.startsWith("/api/tv/Users/u1/Photos/Places") == true)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun blurayIsoDetectionAndPlaybackAddressResolver_preferStrmIsoPathWithStrictTokenIsolation() {
        val identity = OsmClientIdentity(version = "0.1.1")

        // Query-stripped .iso detection on both directStreamUrl and path
        val queryDirectIso = MediaSource(
            id = "src-query-iso",
            directStreamUrl = "/api/tv/Videos/item-99/stream.iso?Static=true&MediaSourceId=src-query-iso",
        )
        assertTrue(queryDirectIso.isBlurayIso)

        val queryPathIso = MediaSource(
            id = "src-strm-iso",
            path = "https://cdn115.example.net/movies/citizen.ISO?sign=xyz&t=123",
            directStreamUrl = "/api/tv/Videos/item-99/original.strm?Static=true",
            container = "strm",
        )
        assertTrue(queryPathIso.isBlurayIso)

        val falsePositiveQuery = MediaSource(
            id = "src-mkv",
            path = "/mnt/media/movie.mkv",
            directStreamUrl = "/api/tv/Videos/item-99/stream.mkv?hint=fake.iso",
            container = "mkv",
        )
        assertFalse(falsePositiveQuery.isBlurayIso)

        // External STRM .iso: prefer source.path over directStreamUrl and never leak credentials cross-origin
        val strmReq = PlaybackAddressResolver.resolveVideoRequest(
            itemId = "item-99",
            source = queryPathIso,
            playSessionId = "ps-iso",
            serverEndpoint = "https://media.example.com",
            accessToken = "top-secret-token",
            identity = identity,
        )
        assertEquals("https://cdn115.example.net/movies/citizen.ISO?sign=xyz&t=123", strmReq.url)
        assertFalse(strmReq.isSameOriginServer)
        assertTrue(strmReq.isDirectPlay)
        assertEquals(identity.userAgent, strmReq.headers["User-Agent"])
        assertNull(strmReq.headers["X-Emby-Token"])
        assertNull(strmReq.headers["X-Emby-Authorization"])
        assertNull(strmReq.headers["Authorization"])
        assertNull(strmReq.headers["Cookie"])

        // When source.path is absent on an ISO source, fall back to directStreamUrl
        val serverIsoReq = PlaybackAddressResolver.resolveVideoRequest(
            itemId = "item-99",
            source = queryDirectIso,
            playSessionId = "ps-iso",
            serverEndpoint = "https://media.example.com",
            accessToken = "top-secret-token",
            identity = identity,
        )
        assertEquals(
            "https://media.example.com/api/tv/Videos/item-99/stream.iso?Static=true&MediaSourceId=src-query-iso",
            serverIsoReq.url,
        )
        assertTrue(serverIsoReq.isSameOriginServer)
        assertEquals("top-secret-token", serverIsoReq.headers["X-Emby-Token"])

        // Transcoded playback must override source.path and clear blurayPlaylist
        val transcodeReq = PlaybackAddressResolver.resolveVideoRequest(
            itemId = "item-99",
            source = queryPathIso.copy(blurayPlaylist = 6),
            playSessionId = "ps-iso",
            serverEndpoint = "https://media.example.com",
            accessToken = "top-secret-token",
            identity = identity,
            transcodeDirectStreamUrl = "/api/tv/Transcodes/tx-1/master.m3u8",
        )
        assertEquals("https://media.example.com/api/tv/Transcodes/tx-1/master.m3u8", transcodeReq.url)
        assertFalse(transcodeReq.isDirectPlay)
        assertNull(transcodeReq.blurayPlaylist)
    }

    @Test
    fun discoveryImageUrl_routesAllBranchesThroughOsmImageProxy() = runTest {
        val base = "https://osm.example.com"

        // Empty / null / blank -> null
        assertNull(PlaybackAddressResolver.discoveryImageUrl(null, base))
        assertNull(PlaybackAddressResolver.discoveryImageUrl("", base))
        assertNull(PlaybackAddressResolver.discoveryImageUrl("   ", base))
        assertNull(PlaybackAddressResolver.discoveryImageUrl("/abc.jpg", ""))

        // TMDB relative path -> https://image.tmdb.org/t/p/{size}{path} wrapped in /api/image_proxy
        assertEquals(
            "$base/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fabc.jpg",
            PlaybackAddressResolver.discoveryImageUrl("/abc.jpg", "$base/"),
        )
        assertEquals(
            "$base/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw185%2Fthumb.png",
            PlaybackAddressResolver.discoveryImageUrl("/thumb.png", base, size = "w185"),
        )

        // External http(s) URL -> wrapped in /api/image_proxy
        assertEquals(
            "$base/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Foriginal%2Fxyz.jpg",
            PlaybackAddressResolver.discoveryImageUrl("https://image.tmdb.org/t/p/original/xyz.jpg", base),
        )

        // Already /api/image_proxy relative or absolute -> normalized without double wrapping
        assertEquals(
            "$base/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fabc.jpg",
            PlaybackAddressResolver.discoveryImageUrl(
                "/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fabc.jpg",
                base,
            ),
        )
        assertEquals(
            "$base/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fabc.jpg",
            PlaybackAddressResolver.discoveryImageUrl(
                "$base/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fabc.jpg",
                base,
            ),
        )

        // Verify OsmApiClient parses poster_path & backdrop_path on DiscoveryItem and DiscoverySeason
        val server = MockWebServer()
        server.start()
        try {
            val srvBase = server.url("").toString().trimEnd('/')
            val api = OsmApiClient(serverEntry = srvBase, accessToken = "tok-d", userId = "u1")
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "results": [
                        {
                          "tmdb_id": "550",
                          "title": "搏击俱乐部",
                          "poster_url": "",
                          "poster_path": "/pB8BM7pdSp6B6Ih7QZ4DrQ3PmJK.jpg",
                          "backdrop_path": "/hZkgoQYus5vegHoetLkCJzb17zJ.jpg",
                          "release_date": "1999-10-15",
                          "vote_average": 8.4
                        }
                      ],
                      "total_pages": 1
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "tmdb_id": "1399",
                      "title": "权力的游戏",
                      "poster_path": "/series.jpg",
                      "seasons": [
                        {"season_number": 1, "name": "第 1 季", "episode_count": 10, "poster_path": "/s1.jpg"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val page = api.fetchDiscoveryPage(DiscoveryFilter(kind = DiscoveryKind.Movie), page = 1)
            assertEquals(1, page.items.size)
            assertEquals("/pB8BM7pdSp6B6Ih7QZ4DrQ3PmJK.jpg", page.items.first().posterUrl)
            assertEquals("/hZkgoQYus5vegHoetLkCJzb17zJ.jpg", page.items.first().backdropUrl)

            val series = api.fetchDiscoverySeries("1399")
            assertEquals("/series.jpg", series.resolvedPosterUrl)
            assertEquals("/s1.jpg", series.seasons.first().resolvedPosterUrl)
        } finally {
            server.shutdown()
        }
    }
}
