package me.yummydroid.app.data

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class RepositoryMutationPagingTest {
    @Test
    fun malformedProfileListCannotClearTheLastConfirmedOfflineState() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        val storage = AccountVideoSubscriptionStorage(InMemoryPlaybackPreferences())
        val video = VideoVariant(1, 10, "Kodik", 4, "Studio", "1", "", 0, null, 0, subscribed = true)
        storage.rememberVideos(1, listOf(video))
        var body = """{"response":[{"anime_id":10,"unexpected":true}]}"""
        val repository = YummyAnimeRepository(authStorage = auth, subscriptionState = storage, api = api { 200 to body })
        assertFailsWith<kotlinx.serialization.SerializationException> { repository.getVideoSubscriptions(1) }
        assertTrue(storage.overlay(1, listOf(video)).single().subscribed)
        body = """{"response":[]}"""
        assertEquals(emptyList(), repository.getVideoSubscriptions(1))
        assertFalse(storage.overlay(1, listOf(video)).single().subscribed)
    }

    @Test
    fun profileSubscriptionRemovalUsesTheExactIdAndCommitsBeforeRefresh() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        val storage = AccountVideoSubscriptionStorage(InMemoryPlaybackPreferences())
        val requests = mutableListOf<String>()
        var deleted = 0
        val repository = YummyAnimeRepository(authStorage = auth, subscriptionState = storage, api = api { request ->
            requests += "${request.method} ${request.url.encodedPath}"
            assertEquals("Bearer a", request.header("Authorization"))
            when (request.url.encodedPath) {
                "/users/1/lists/6" -> 200 to """{"response":[{"anime_id":10,"subs":[
                    {"subscription_id":91,"player":"Kodik","player_id":4,"dubbing":"Субтитры"},
                    {"subscription_id":92,"player":"Kodik","player_id":4,"dubbing":"Озвучка Studio"}
                ]}]}"""
                "/anime/10/subscriptions/91" -> 200 to """{"response":{"deleted":$deleted}}"""
                else -> error("Unexpected endpoint")
            }
        })
        val subscriptions = repository.getVideoSubscriptions(1)
        val videos = subscriptions.mapIndexed { index, item ->
            VideoVariant(11L + index, 10, "Плеер Kodik", 4, item.dubbing, "1", "", 0, null, 0)
        }
        assertEquals(listOf(true, true), storage.overlay(1, videos).map { it.subscribed })
        assertFalse(repository.deleteVideoSubscription(subscriptions.first()))
        assertEquals(listOf(true, true), storage.overlay(1, videos).map { it.subscribed })
        deleted = 1
        assertTrue(repository.deleteVideoSubscription(subscriptions.first()))
        assertEquals(listOf(false, true), storage.overlay(1, videos).map { it.subscribed })
        assertEquals(listOf("GET /users/1/lists/6", "DELETE /anime/10/subscriptions/91", "DELETE /anime/10/subscriptions/91"), requests)
    }

    @Test
    fun titleSubscriptionFlagIsResolvedOnceForAllEpisodesAndKeepsSubtitlesSeparate() = runBlocking {
        val requests = mutableListOf<String>()
        val client = api { request ->
            requests += request.url.encodedPath
            assertEquals("Bearer a", request.header("Authorization"))
            when (request.url.encodedPath) {
                "/anime/title" -> 200 to """{"response":{"anime_id":10,"user":{"list":{"is_sub":true}},"videos":[
                    {"video_id":1,"index":1,"data":{"player":"Плеер Kodik","player_id":4,"dubbing":"Субтитры Studio"}},
                    {"video_id":2,"index":2,"data":{"player":"Плеер Kodik","player_id":4,"dubbing":"Озвучка Studio"}},
                    {"video_id":3,"index":3,"data":{"player":"Плеер Kodik","player_id":4,"dubbing":"Субтитры Studio"}}
                ]}}"""
                "/anime/10/subscriptions" -> 200 to """{"response":[
                    {"subscription_id":91,"player":"Kodik","player_id":4,"dubbing":"Субтитры Studio"}
                ]}"""
                else -> error("Unexpected endpoint")
            }
        }
        val videos = client.getAnimeWithVideos("title", "a").second
        assertEquals(mapOf(1L to true, 2L to false, 3L to true), videos.associate { it.id to it.subscribed })
        assertEquals(listOf("/anime/title", "/anime/10/subscriptions"), requests)
    }

    @Test
    fun contradictoryOrMissingSubscriptionStateNeverConfirmsTheWrite() = runBlocking {
        for (flag in listOf("true", "false", "null", "\"false\"")) {
            val client = api { 200 to """{"response":{"subscribed":$flag}}""" }
            assertEquals(flag == "true", client.subscribeVideo(10, "a"))
            assertEquals(flag == "false", client.unsubscribeVideo(10, "a"))
        }
        assertFalse(api { 200 to """{"response":{}}""" }.unsubscribeVideo(10, "a"))
    }

    @Test
    fun collectionLoadsBeyondFirstPageAndDeduplicatesOverlappingItems() = runBlocking {
        val offsets = mutableListOf<Int>()
        val client = api { request ->
            assertEquals("/collection/17", request.url.encodedPath)
            assertEquals("100", request.url.queryParameter("limit"))
            val offset = request.url.queryParameter("offset")!!.toInt()
            offsets += offset
            val ids = if (offset == 0) 1..100 else 100..102
            val rows = ids.joinToString(",") { """{"anime_id":$it}""" }
            200 to """{"response":{"id":17,"animes":[$rows]}}"""
        }
        val result = client.getCollection(17)
        assertEquals(listOf(0, 100), offsets)
        assertEquals((1L..102L).toList(), result.animes.map { it.id })
        assertEquals(102, result.animeCount)
    }

    @Test
    fun allAnimeMarksComeFromOneAccountListRequest() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        var calls = 0
        val repository = YummyAnimeRepository(authStorage = auth, api = api { request ->
            calls++
            assertEquals("/users/1/lists", request.url.encodedPath)
            assertEquals("Bearer a", request.header("Authorization"))
            200 to """{"response":[
                {"anime_id":10,"user":{"list":{"list":{"id":0},"is_fav":true}}},
                {"anime_id":20,"user":{"list":{"list":{"id":1}}}},
                {"anime_id":30,"user":{"list":{"list":{"id":2}}}},
                {"anime_id":40,"user":{"list":{"list":{"id":3}}}},
                {"anime_id":50,"user":{"list":{"list":{"id":5}}}},
                {"anime_id":60,"user":{"list":{"is_fav":true}}},
                {"anime_id":20,"user":{"list":{"is_fav":true}}},
                {"anime_id":70},
                {"anime_id":80,"user":{"list":{"list":{"id":99}}}},
                {"anime_id":0,"user":{"list":{"is_fav":true}}}
            ]}"""
        })
        assertEquals(mapOf(
            10L to UserAnimeMark(UserAnimeListMark.Watching, true),
            20L to UserAnimeMark(UserAnimeListMark.Planned, true),
            30L to UserAnimeMark(UserAnimeListMark.Watched),
            40L to UserAnimeMark(UserAnimeListMark.Dropped),
            50L to UserAnimeMark(UserAnimeListMark.Postponed),
            60L to UserAnimeMark(isFavorite = true),
        ), repository.getUserAnimeMarks(1))
        assertEquals(1, calls)
    }

    @Test
    fun bulkMarksRejectChangedAccountSession() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        var calls = 0
        val repository = YummyAnimeRepository(authStorage = auth, api = api {
            calls++
            auth.saveSession("b", UserProfile(2, "B", ""))
            200 to """{"response":[{"anime_id":10,"user":{"list":{"is_fav":true}}}]}"""
        })
        assertFailsWith<java.io.IOException> { repository.getUserAnimeMarks(1) }
        assertFailsWith<java.io.IOException> { repository.getUserAnimeMarks(1) }
        assertEquals(1, calls)
    }

    @Test
    fun historyFilteringConstrainsApiAndReturnedResultsToHistoryAndMarks() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        var searches = 0
        val repository = YummyAnimeRepository(authStorage = auth, api = api { request ->
            if (request.url.encodedPath.endsWith("/lists/0")) 200 to records(listOf(2, 3))
            else {
                searches++
                assertEquals(listOf("2"), request.url.queryParameterValues("ids"))
                assertEquals("Anime", request.url.queryParameter("q"))
                200 to records(listOf(2, 3, 99))
            }
        })
        val filters = BrowseFilters(userMarks = setOf("0"))
        assertEquals(listOf(2L), repository.filterHistory(setOf(1, 2), "Anime", filters).map { it.id })
        assertEquals(emptyList(), repository.filterHistory(emptySet(), "Anime", filters))
        assertEquals(emptyList(), repository.filterHistory(setOf(7), "Anime", filters))
        assertEquals(1, searches)
    }

    @Test
    fun allLabelMutationsKeepUnfilteredSearchPageContext() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        var searches = 0
        val repository = YummyAnimeRepository(authStorage = auth, api = api { request ->
            if (request.url.encodedPath == "/api/v1/anime" || request.url.queryParameter("q") != null) {
                searches++
                200 to records(listOf(1, 2).drop(request.url.queryParameter("offset")!!.toInt()).take(1))
            } else 200 to "{\"response\":{}}"
        })
        repository.search("Anime", BrowseFilters(), limit = 1)
        repository.setFavorite(10, true)
        repository.setFavorite(10, false)
        repository.setAnimeListMark(10, UserAnimeListMark.entries.first())
        repository.removeAnimeListMark(10)
        assertEquals(1, repository.search("Anime", BrowseFilters(), offset = 1, limit = 1).value.size)
        assertEquals(2, searches)
        assertEquals(0L, repository.contentRevision)
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun labelCompletionForPreviousAccountDoesNotInvalidateNewAccount() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        val repository = YummyAnimeRepository(authStorage = auth, api = api { request ->
            if (request.method == "PUT") auth.saveSession("b", UserProfile(2, "B", ""))
            200 to "{\"response\":{}}"
        })
        repository.setFavorite(10, true)
        assertEquals(0L, repository.animeMarksChanges.value.revision)
        assertEquals(0L, repository.accountContentChanges.value)
        assertEquals(0L, repository.contentRevision)
    }

    @Test
    fun subscriptionPersistenceRequiresSuccessfulResponseAndOriginalAccount() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        val subscriptions = AccountVideoSubscriptionStorage(InMemoryPlaybackPreferences())
        var accepted = false
        var switchAccount = false
        val video = VideoVariant(id = 11, animeId = 10, player = "CVH", dubbing = "Voice", episode = "1", url = "https://example.test/11", index = 1, durationSeconds = null, views = 0)
        subscriptions.rememberVideos(1, listOf(video.copy(subscribed = true)))
        val repository = YummyAnimeRepository(authStorage = auth, subscriptionState = subscriptions, api = api { request ->
            assertEquals("Bearer a", request.header("Authorization"))
            if (switchAccount) auth.saveSession("b", UserProfile(2, "B", ""))
            200 to "{\"response\":$accepted}"
        })
        assertFalse(repository.unsubscribeVideo(11))
        assertTrue(subscriptions.overlay(1, listOf(video)).single().subscribed)
        accepted = true
        assertTrue(repository.unsubscribeVideo(11))
        assertFalse(subscriptions.overlay(1, listOf(video)).single().subscribed)
        switchAccount = true
        assertTrue(repository.subscribeVideo(11))
        assertFalse(subscriptions.overlay(1, listOf(video)).single().subscribed)
        assertFalse(subscriptions.overlay(2, listOf(video)).single().subscribed)
    }

    @Test
    fun excludedPagesAdvanceByRawRecordsAndCachedPagesApplyFreshMembership() = runBlocking {
        val directory = Files.createTempDirectory("raw-pages").toFile()
        val cache = AnimeContentCacheStorage(directory)
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        var excluded = listOf(1, 2, 3)
        val offsets = mutableListOf<Int>()
        val repository = YummyAnimeRepository(authStorage = auth, contentCache = cache, api = api { request ->
            if (request.url.encodedPath.endsWith("/lists/0")) 200 to records(excluded)
            else {
                val offset = request.url.queryParameter("offset")!!.toInt()
                offsets += offset
                200 to records(when (offset) { 0 -> listOf(1, 2); 2 -> listOf(3, 4); else -> listOf(5) })
            }
        })
        try {
            val filters = BrowseFilters(excludedUserMarks = setOf("0"))
            val first = repository.getFeatured(filters, offset = 0, limit = 2)
            assertEquals(listOf(4L), first.value.map { it.id })
            assertEquals(AnimePageCursor(4, true), first.page)
            val second = repository.getFeatured(filters, offset = first.page!!.nextOffset, limit = 2)
            assertEquals(listOf(5L), second.value.map { it.id })
            assertEquals(AnimePageCursor(5, false), second.page)
            excluded = emptyList()
            val fresh = repository.getFeatured(filters, offset = 0, limit = 2)
            assertEquals(listOf(1L, 2L), fresh.value.map { it.id })
            assertEquals(listOf(0, 2, 4), offsets)
        } finally { cache.clear(); directory.deleteRecursively() }
    }

    @Test
    fun acknowledgedMarkWriteWithFailedRefreshPreservesUnrelatedCaches() = runBlocking {
        val directory = Files.createTempDirectory("mutation-cache").toFile()
        val cache = AnimeContentCacheStorage(directory)
        val other = AnimeContentCacheStorage(directory)
        val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("a", UserProfile(1, "A", "")) }
        val repository = YummyAnimeRepository(authStorage = auth, contentCache = cache, api = api { request ->
            if (request.method == "PUT") 200 to "{\"response\":{}}" else 503 to "unavailable"
        })
        try {
            cache.saveSchedule(ContentLanguage.Russian, emptyList())
            cache.saveVideos(ContentLanguage.Russian, 1L, 10L, emptyList())
            assertEquals(emptyList(), other.readVideos(ContentLanguage.Russian, 1L, 10L))
            val generation = cache.generation()
            assertFailsWith<CommittedMutationRefreshException> { repository.setFavorite(10, true) }
            assertEquals(emptyList(), cache.readVideos(ContentLanguage.Russian, 1L, 10L))
            assertEquals(emptyList(), other.readVideos(ContentLanguage.Russian, 1L, 10L))
            assertEquals(emptyList(), other.readSchedule(ContentLanguage.Russian))
            var published = false
            cache.publishIfCurrent(generation) { published = true }
            assertTrue(published)
            assertEquals(0L, repository.accountContentChanges.value)
            assertTrue(repository.animeMarksChanges.value.revision > 0)
        } finally { cache.clear(); directory.deleteRecursively() }
    }

    private fun records(ids: List<Int>): String = "{\"response\":[" + ids.joinToString(",") { "{\"anime_id\":$it,\"title\":\"Anime $it\"}" } + "]}"

    private fun api(respond: (Request) -> Pair<Int, String>) = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
        val (code, body) = respond(chain.request())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(body.toResponseBody()).build()
    }.build())
}
