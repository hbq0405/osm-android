package com.onestopmedia.osm.core

import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.*
import com.onestopmedia.osm.core.storage.InMemoryKeyValueStorage
import com.onestopmedia.osm.core.storage.PlaybackPreferencesStore
import com.onestopmedia.osm.core.storage.SecureSessionStore
import kotlinx.coroutines.test.runTest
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
}
