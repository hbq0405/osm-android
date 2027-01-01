package com.onestopmedia.osm.core

import com.onestopmedia.osm.core.model.*
import com.onestopmedia.osm.core.network.OsmApiClient
import com.onestopmedia.osm.core.network.OsmImageCacheKey
import com.onestopmedia.osm.core.network.PlaybackAddressResolver
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/**
 * 1:1 Android test suite mirroring `osm-ios`'s `OSMDiscoveryTests.swift`.
 */
class OsmDiscoveryTests {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun parseObj(raw: String): JsonObject =
        json.parseToJsonElement(raw).jsonObject

    @Test
    fun searchPages_alternateKindsAndRetryOnlyFailedKind() {
        var search = DiscoverySearch()
        assertEquals(1, search.nextPage(DiscoveryKind.Movie))
        assertEquals(1, search.nextPage(DiscoveryKind.Series))

        search = search.accepting(
            parseObj(
                """
                {
                  "sources": {
                    "movie": {
                      "page": 1,
                      "total_pages": 2,
                      "results": [
                        {"id":1,"title":"甲","release_date":"2024-05-01","in_library":true,"media_item_id":"item-9","subscription_status":"NONE"},
                        {"id":2,"title":"乙"}
                      ]
                    },
                    "series": {"error": "剧集搜索失败，请重试"}
                  }
                }
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("movie:1", "movie:2"), search.items.map { it.id })
        assertEquals(
            DiscoveryState(isInLibrary = true, mediaItemId = "item-9", status = SubscriptionStatus.NONE),
            search.items[0].state,
        )
        assertEquals("2024", search.items[0].year)
        assertEquals("剧集搜索失败，请重试", search.error)
        assertEquals(2, search.nextPage(DiscoveryKind.Movie))
        assertEquals(1, search.nextPage(DiscoveryKind.Series))

        search = search.accepting(
            parseObj(
                """
                {
                  "sources": {
                    "movie": {"page":2,"total_pages":2,"results":[{"id":2,"title":"乙"},{"id":3,"title":"丙"}]},
                    "series": {"page":1,"total_pages":1,"results":[{"id":1,"name":"丁","subscription_status":"WANTED"}]}
                  }
                }
                """.trimIndent(),
            ),
        )
        // Same numeric ID is distinct across movie/series, no duplicates, interleaved order.
        assertEquals(listOf("movie:1", "movie:2", "series:1", "movie:3"), search.items.map { it.id })
        assertEquals("待订阅", search.items[2].state.label)
        assertNull(search.error)
        assertFalse(search.hasMore)
    }

    @Test
    fun subscription_usesSeasonPosterAndDateWithSeriesFallbackAndFiltersSpecials() {
        val series = DiscoveryItem(
            tmdbId = "7",
            kind = DiscoveryKind.Series,
            title = "剧",
            posterPath = "/s.jpg",
            date = "2020-01-01",
        )
        val details = DiscoverySeries.fromJson(
            parseObj(
                """
                {
                  "seasons": [
                    {"season_number":2,"name":"","poster_path":"/2.jpg","air_date":"2022-02-02"},
                    {"season_number":0,"name":"特别篇"},
                    {"season_number":1,"poster_path":null,"air_date":null,"in_library":true}
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(listOf(1, 2), details.seasons.map { it.number })
        assertEquals(listOf("第 1 季", "第 2 季"), details.seasons.map { it.name })
        assertEquals(listOf(false, true), details.seasons.map { it.state.isMissing })

        val second = series.subscriptionPayload(season = details.seasons[1])
        assertEquals("season", second["entity_type"]?.jsonPrimitive?.content)
        assertEquals(2, second["season_number"]?.jsonPrimitive?.int)
        assertEquals("剧 第 2 季", second["name"]?.jsonPrimitive?.content)
        assertEquals("/2.jpg", second["poster_path"]?.jsonPrimitive?.content)
        assertEquals("2022-02-02", second["release_date"]?.jsonPrimitive?.content)
        assertEquals("2020-01-01", second["first_air_date"]?.jsonPrimitive?.content)
        assertEquals(50, second["priority"]?.jsonPrimitive?.int)

        val first = series.subscriptionPayload(season = details.seasons[0])
        assertEquals("/s.jpg", first["poster_path"]?.jsonPrimitive?.content)
        assertEquals("2020-01-01", first["release_date"]?.jsonPrimitive?.content)

        val moviePayload = series.subscriptionPayload(season = null)
        assertEquals("movie", moviePayload["entity_type"]?.jsonPrimitive?.content)
        assertNull(moviePayload["season_number"])
    }

    @Test
    fun subscriptionStatus_coversAllSevenStatuses() {
        assertNull(SubscriptionStatus.fromRaw("NONE").label)
        assertEquals("已订阅", SubscriptionStatus.fromRaw("SUBSCRIBED").label)
        assertEquals("待订阅", SubscriptionStatus.fromRaw("WANTED").label)
        assertEquals("已暂停", SubscriptionStatus.fromRaw("PAUSED").label)
        assertEquals("待审核", SubscriptionStatus.fromRaw("REQUESTED").label)
        assertEquals("未发行", SubscriptionStatus.fromRaw("PENDING_RELEASE").label)
        assertEquals("已忽略", SubscriptionStatus.fromRaw("IGNORED").label)
        assertEquals("已入库", DiscoveryState(isInLibrary = true, status = SubscriptionStatus.WANTED).label)
    }

    @Test
    fun discoveryFromMediaItem_extractsTmdbAndState() {
        val movie = MediaItem(
            id = "lib-1",
            name = "沙丘",
            type = "Movie",
            overview = "简介",
            premiereDate = "2021-10-22T00:00:00Z",
            tmdbRating = 8.1,
            providerIds = mapOf("Tmdb" to "438631"),
        )
        val item = DiscoveryItem.fromMediaItem(movie)
        assertNotNull(item)
        assertEquals("438631", item!!.tmdbId)
        assertEquals(DiscoveryKind.Movie, item.kind)
        assertEquals("2021-10-22", item.date)
        assertTrue(item.state.isInLibrary)
        assertEquals("lib-1", item.state.mediaItemId)

        val noTmdb = MediaItem(id = "lib-2", name = "无TMDB", type = "Movie")
        assertNull(DiscoveryItem.fromMediaItem(noTmdb))
        val ep = MediaItem(id = "ep-1", name = "E01", type = "Episode", providerIds = mapOf("Tmdb" to "99"))
        assertNull(DiscoveryItem.fromMediaItem(ep))
    }

    @Test
    fun proxiedImages_supportsMaxWidthPlusEncodingAndPerAccountCacheKey() {
        val poster = PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = "/abc.jpg",
            serverEndpoint = "http://nas.local:8097/",
            size = "w342",
            maxWidth = 360,
        )
        assertNotNull(poster)
        assertEquals(
            "http://nas.local:8097/api/image_proxy?url=https%3A%2F%2Fimage.tmdb.org%2Ft%2Fp%2Fw342%2Fabc.jpg&maxWidth=360",
            poster,
        )

        val elsewhere = "https://img1.doubanio.com/a+b.jpg?x=1&y=2"
        val other = PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = elsewhere,
            serverEndpoint = "http://nas.local:8097/",
            size = "w342",
            maxWidth = 360,
        )
        assertNotNull(other)
        assertTrue(other!!.contains("a%2Bb.jpg"))
        assertTrue(other.endsWith("&maxWidth=360"))

        val scope1 = OsmPreferenceScope(serverEntry = "https://s", userId = "u1")
        val scope2 = OsmPreferenceScope(serverEntry = "https://s", userId = "u2")
        val outside = PlaybackAddressResolver.discoveryImageUrl(
            rawPathOrUrl = "/abc.jpg",
            serverEndpoint = "https://osm.example.com:4443",
            size = "w342",
            maxWidth = 360,
        )!!
        assertEquals(OsmImageCacheKey.make(poster!!, scope1), OsmImageCacheKey.make(outside, scope1))
        assertNotEquals(OsmImageCacheKey.make(poster, scope1), OsmImageCacheKey.make(poster, scope2))
        assertNotEquals(OsmImageCacheKey.make(poster, scope1), OsmImageCacheKey.make(other, scope1))
    }

    @Test
    fun filterPayload_serializesConditionsResetsOnKindSwitchAndCapsTotalPages() {
        val options = DiscoveryOptions.fromJson(
            parseObj(
                """
                {
                  "genres": [{"label":"动作","value":28}],
                  "countries": [{"label":"中国大陆","value":"CN"}],
                  "keywords": [],
                  "languages": [{"label":"国语","value":"zh"}],
                  "studios": [{"label":"漫威","value":"漫威"}],
                  "ratings": [{"label":"5. 限制级","value":5}]
                }
                """.trimIndent(),
            ),
        )
        var filter = DiscoveryFilter()
        assertEquals(0, filter.conditionCount)
        assertEquals(3, filter.payload(page = 1).size)

        val periods = DiscoveryPeriod.choices(currentYear = 2026)
        assertEquals(
            listOf("2026 年", "2025 年", "2024 年", "2023 年", "2022 年", "2020 年代"),
            periods.map { it.label }.take(6),
        )
        assertEquals(periods.size, periods.map { it.id }.toSet().size)

        filter = filter.copy(
            genre = options.genres[0],
            country = options.countries[0],
            language = options.languages[0],
            studio = options.studios[0],
            certification = options.certifications[0],
            minimumRating = 7,
            period = periods[5],
            sort = DiscoverySort.Date,
            hidesLibraryItems = true,
        )
        assertEquals(7, filter.conditionCount)
        val payload = filter.payload(page = 2)
        assertEquals(2, payload["page"]?.jsonPrimitive?.int)
        assertEquals("primary_release_date.desc", payload["sort_by"]?.jsonPrimitive?.content)
        assertEquals(true, payload["hide_in_library"]?.jsonPrimitive?.boolean)
        assertEquals("28", payload["with_genres"]?.jsonPrimitive?.content)
        assertEquals("CN", payload["with_origin_country"]?.jsonPrimitive?.content)
        assertEquals("zh", payload["with_original_language"]?.jsonPrimitive?.content)
        assertEquals("2020-01-01", payload["release_date_gte"]?.jsonPrimitive?.content)
        assertEquals("2029-12-31", payload["release_date_lte"]?.jsonPrimitive?.content)
        assertEquals(7, payload["vote_average_gte"]?.jsonPrimitive?.int)
        assertEquals("5", payload["rating"]?.jsonPrimitive?.content)
        assertEquals(listOf("漫威"), payload["studios"]?.jsonArray?.map { it.jsonPrimitive.content })

        val pre1960 = filter.copy(period = periods.last()).payload(page = 1)
        assertNull(pre1960["release_date_gte"])
        assertEquals("1959-12-31", pre1960["release_date_lte"]?.jsonPrimitive?.content)

        val seriesFilter = filter.switchingKind(DiscoveryKind.Series)
        assertNull(seriesFilter.genre)
        assertNull(seriesFilter.studio)
        assertNotNull(seriesFilter.country)
        assertEquals("first_air_date.desc", seriesFilter.payload(1)["sort_by"]?.jsonPrimitive?.content)

        val cleared = seriesFilter.clearingConditions()
        assertEquals(0, cleared.conditionCount)
        assertEquals(DiscoveryKind.Series, cleared.kind)
        assertEquals(DiscoverySort.Date, cleared.sort)
        assertTrue(cleared.hidesLibraryItems)

        val cappedPage = DiscoveryPage.fromJson(
            parseObj("""{"page": 1, "total_pages": 999, "results": []}"""),
            DiscoveryKind.Movie,
        )
        assertEquals(500, cappedPage.totalPages)
    }

    @Test
    fun creditsAndPersonWorks_deduplicateCastAndParseMixedWorks() {
        val credits = DiscoveryCredits.fromJson(
            parseObj(
                """
                {
                  "tmdb_id": "7",
                  "cast": [
                    {"id":"1","name":"甲","character":"A","profile_path":"/1.jpg"},
                    {"id":"1","name":"甲","character":"B"},
                    {"id":"2","name":"乙","character":"","profile_path":""},
                    {"id":"","name":"丙"}
                  ],
                  "backdrop_path": "/b.jpg",
                  "overview": "简介"
                }
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("甲", "乙"), credits.cast.map { it.name })
        assertEquals("A", credits.cast[0].character)
        assertEquals("/b.jpg", credits.backdropPath)
        assertEquals("简介", credits.overview)

        val personWorks = DiscoveryPersonWorks.fromJson(
            parseObj(
                """
                {
                  "person": {"id":"1","name":"甲","biography":"生平","profile_path":"/1.jpg"},
                  "works": [
                    {"id":"5","media_type":"movie","title":"影","release_date":"2020-02-02","in_library":true,"media_item_id":"item-5"},
                    {"id":"5","media_type":"tv","title":"剧","subscription_status":"WANTED"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("movie:5", "series:5"), personWorks.works.map { it.id })
        assertEquals("生平", personWorks.biography)
        assertEquals("item-5", personWorks.works[0].state.mediaItemId)
        assertEquals(SubscriptionStatus.WANTED, personWorks.works[1].state.status)
    }

    @Test
    fun sharedPool_groupsVersionsByFilesFiltersSeasonAndBuildsAcquirePayload() {
        val results = ResourceResults.fromJson(
            parseObj(
                """
                {
                  "items": [
                    {
                      "title": "剧 第2季",
                      "season_number": 2,
                      "sha1": "PARENT",
                      "versions": [
                        {"sha1":"aa","source_id":"1","size":1073741824},
                        {"sha1":"AA","source_id":"2","share_transfer_available":true,"big":9007199254740993},
                        {"sha1":"bb","source_id":"3"}
                      ]
                    },
                    {"title":"剧 第1季","sha1":"cc"},
                    {"title":"剧 合集","sha1":"dd"}
                  ]
                }
                """.trimIndent(),
            ),
            source = ResourceSource.SharedPool,
            season = 2,
        )
        assertEquals(2, results.resources.size)
        val best = results.resources[0]
        assertEquals("2", best.raw["source_id"]?.jsonPrimitive?.content)
        assertEquals("剧 第2季", best.title)
        assertTrue(best.tags.map { it.text }.contains("共享源 2"))
        assertTrue(best.tags.map { it.text }.contains("可转存"))

        val series = DiscoveryItem(tmdbId = "7", kind = DiscoveryKind.Series, title = "剧")
        val req = best.acquisition(series, season = 2)
        assertEquals("/api/tv/discover/shared-resources/acquire", req.path)
        assertEquals(
            listOf("TmdbId" to "7", "MediaType" to "series", "SeasonNumber" to "2"),
            req.query,
        )
        val source = req.body["source"]?.jsonObject
        assertNotNull(source)
        assertEquals(2, source!!["_shared_pool_alternative_sources"]?.jsonArray?.size)
        // Exact 64-bit integer preserved and never overwritten by heading sha1
        assertEquals(9_007_199_254_740_993L, source["big"]?.jsonPrimitive?.long)
        assertEquals("AA", source["sha1"]?.jsonPrimitive?.content)
        assertEquals("bb", results.resources[1].raw["sha1"]?.jsonPrimitive?.content)
    }

    @Test
    fun ptTorrents_sortPassedFirstWithRejectionsTagsAndAcquirePayload() {
        val results = ResourceResults.fromJson(
            parseObj(
                """
                {
                  "enabled": true,
                  "results": [
                    {"item":{"site_key":"a","guid":"1","title":"Bad.S02","seeders":99},"meta":{},"passed":false,"reject_reason":"体积过大"},
                    {
                      "item":{"site_key":"a","guid":"2","title":"Good.S02E01-E08","subtitle":"好剧 第二季","seeders":3,"download_factor":0,"hit_and_run":true},
                      "meta":{"season":2,"episode_start":1,"episode_end":8,"resolution":"2160p"},
                      "passed":true,
                      "washing_level":1
                    }
                  ]
                }
                """.trimIndent(),
            ),
            source = ResourceSource.Pt,
            season = null,
        )
        assertEquals(2, results.resources.size)
        val best = results.resources[0]
        assertEquals("好剧 第二季", best.title)
        assertEquals("Good.S02E01-E08", best.detail)
        assertNull(best.rejection)
        val tagTexts = best.tags.map { it.text }.toSet()
        assertTrue(setOf("S02E01-E08", "洗版 P1", "免费", "H&R", "2160p").all { it in tagTexts })
        assertTrue(best.warnings.isNotEmpty())
        assertEquals("体积过大", results.resources[1].rejection)

        val acq = best.acquisition(DiscoveryItem(tmdbId = "7", kind = DiscoveryKind.Series, title = "剧"), season = null)
        assertEquals("/api/tv/discover/pt-resources/acquire", acq.path)
        assertTrue(acq.query.isEmpty())
        assertEquals("2", acq.body["guid"]?.jsonPrimitive?.content)
        assertEquals(2, acq.body["season"]?.jsonPrimitive?.int)
        assertEquals("tv", acq.body["media_type"]?.jsonPrimitive?.content)

        val disabled = ResourceResults.fromJson(
            parseObj("""{"enabled":false,"reason":"当前未启用内置 PT 模式","results":[]}"""),
            source = ResourceSource.Pt,
            season = null,
        )
        assertEquals("当前未启用内置 PT 模式", disabled.disabledReason)
        assertTrue(disabled.resources.isEmpty())
    }

    @Test
    fun re0AndChannel_parseCostsTagsAndQueryParams() {
        val series = DiscoveryItem(tmdbId = "7", kind = DiscoveryKind.Series, title = "剧", date = "2024-03-01")
        assertEquals(
            listOf("tmdb_id" to "7", "item_type" to "season", "q" to "剧", "limit" to "100"),
            ResourceSource.SharedPool.query(series, season = 4),
        )
        assertEquals(
            listOf("tmdb_id" to "7", "media_type" to "tv", "require_complete" to "false", "season" to "4"),
            ResourceSource.Re0.query(series, season = 4),
        )
        assertEquals(
            listOf("tmdb_id" to "7", "media_type" to "tv", "q" to "剧", "year" to "2024", "season_number" to "4"),
            ResourceSource.Channel.query(series, season = 4),
        )
        assertEquals(
            listOf("tmdb_id" to "7", "media_type" to "tv", "q" to "剧", "year" to "2024", "season" to "4"),
            ResourceSource.Pt.query(series, season = 4),
        )

        val re0Results = ResourceResults.fromJson(
            parseObj(
                """
                {
                  "items": [
                    {"slug":"x","title":"三至五季","unlock_points":3.0,"size":"35GB"},
                    {"slug":"y","title":"第一季","already_owned":true,"unlock_points":9}
                  ]
                }
                """.trimIndent(),
            ),
            source = ResourceSource.Re0,
            season = 4,
        )
        assertEquals(listOf(1, 0), re0Results.resources.map { it.warnings.size })
        assertTrue(re0Results.resources[0].tags.map { it.text }.contains("35GB"))
        val re0Req = re0Results.resources[0].acquisition(series, season = 4)
        assertEquals("/api/tv/discover/re0-resources/acquire", re0Req.path)
        assertEquals("x", re0Req.body["slug"]?.jsonPrimitive?.content)
        assertEquals(4, re0Req.body["season_number"]?.jsonPrimitive?.int)
    }

    @Test
    fun ingestStateAndNotices_deduplicateAndGroupEpisodes() {
        fun update(n: Int, series: String = "", outcome: String = "ingested") = IngestUpdate(
            eventId = "$n:sha",
            itemId = "item-$n",
            name = "第${n}集",
            seriesName = series,
            outcome = outcome,
        )

        var state = IngestState()
        val (first, s1) = state.unseen(listOf(update(1), update(1), update(2)))
        state = s1
        assertEquals(listOf("item-1", "item-2"), first.map { it.itemId })

        val restored = json.decodeFromString<IngestState>(json.encodeToString(state))
        assertEquals(state, restored)
        val (second, _) = restored.unseen(listOf(update(2), update(3)))
        assertEquals(listOf("item-3"), second.map { it.itemId })

        val grouped = IngestNotice.notices(listOf(update(1, series = "甲"), update(2, series = "甲"), update(3)))
        assertEquals(listOf("《甲》有更新", "已入库"), grouped.map { it.title })
        assertEquals(listOf("共 2 集", "第3集"), grouped.map { it.message })

        val many = IngestNotice.notices((1..6).map { update(it, series = "剧$it") })
        assertEquals(4, many.size)
        assertEquals("还有 3 部影视有更新", many.last().title)
        assertNull(many.last().itemId)

        val replaced = IngestNotice.notices(listOf(update(1, series = "甲", outcome = "replaced")))
        assertEquals("《甲》洗版成功", replaced.first().title)
    }

    @Test
    fun apiClient_discoveryEndpointsMatchIosProtocol() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val api = OsmApiClient(serverEntry = server.url("").toString().trimEnd('/'), accessToken = "tok", userId = "u1")

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"person":{"id":"99","name":"张","biography":"Bio"},"works":[{"id":"10","media_type":"movie","title":"电影A"}]}"""))
            val works = api.fetchDiscoveryWorks("99")
            val worksReq = server.takeRequest()
            assertEquals("/api/tv/discover/person/99/credits", worksReq.path)
            assertEquals("Bio", works.biography)
            assertEquals(listOf("movie:10"), works.works.map { it.id })

            server.enqueue(MockResponse().setResponseCode(204))
            val movie = DiscoveryItem(tmdbId = "550", kind = DiscoveryKind.Movie, title = "搏击俱乐部", posterPath = "/p.jpg", date = "1999-10-15")
            api.subscribe(movie)
            val subReq = server.takeRequest()
            assertEquals("/api/tv/discover/subscribe", subReq.path)
            val subBody = parseObj(subReq.body.readUtf8())
            assertEquals("550", subBody["tmdb_id"]?.jsonPrimitive?.content)
            assertEquals("movie", subBody["entity_type"]?.jsonPrimitive?.content)
            assertEquals("搏击俱乐部", subBody["name"]?.jsonPrimitive?.content)
            assertEquals(50, subBody["priority"]?.jsonPrimitive?.int)
        } finally {
            server.shutdown()
        }
    }
}
