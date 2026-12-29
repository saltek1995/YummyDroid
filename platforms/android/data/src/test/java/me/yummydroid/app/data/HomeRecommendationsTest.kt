package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeRecommendationsTest {
    private val requests = mutableListOf<Request>()
    private val account = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("signed-in", UserProfile(12, "Reader", ""))
    }

    @Test
    fun feedUsesOnlyTheViewerSessionAndPreservesRecommendationOrder() = runBlocking {
        val repo = repository(
            """{"new":[{"anime_id":1,"title":"Other section"}],"recommends":[
                {"anime_id":5,"title":"First","poster":{"big":"//img.example/5.webp"},"rating":8.4},
                {"anime_id":0,"title":"No id"},{"anime_id":2,"title":"Second"},
                {"anime_id":5,"title":"Duplicate"},{"anime_id":8,"title":" "},
                {"anime_id":7,"title":"Missing from catalog"}
            ]}""",
        ) { request ->
            assertEquals(listOf("5", "2", "7"), request.url.queryParameterValues("ids"))
            assertEquals("3", request.url.queryParameter("limit"))
            """[{"anime_id":2,"poster":{"big":"//img.example/2.webp"},"rating":{"average":7.8}},
                {"anime_id":4,"title":"Unrelated"},
                {"anime_id":5,"title":"Other","poster":{"big":"//other.example/5.webp"},"rating":6.2,
                 "year":2024,"type":{"name":"TV"},"anime_status":{"title":"Completed"},"views":512}]"""
        }
        val previews = mutableListOf<List<Anime>>()
        val recommendations = repo.getHomeRecommendations(12) {
            assertEquals("/feed", requests.single().url.encodedPath)
            previews += it
        }
        repo.getHomeRecommendations(null)

        assertEquals(listOf(5L, 2L, 7L), previews.single().map { it.id })
        assertNull(previews.single().first().year)
        assertEquals(listOf("First", "Second", "Missing from catalog"), recommendations.map { it.title })
        assertEquals("https://img.example/5.webp", recommendations.first().posterUrl)
        assertEquals("2024 • TV • Completed", recommendations.first().meta)
        assertEquals(512L, recommendations.first().views)
        assertEquals(8.4, recommendations.first().rating)
        assertEquals("https://img.example/2.webp", recommendations[1].posterUrl)
        assertEquals(7.8, recommendations[1].rating)
        assertEquals(previews.single().last(), recommendations.last())
        assertEquals(listOf("/feed", "/anime", "/feed", "/anime"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "GET" })
        assertTrue(requests.filter { it.url.encodedPath == "/feed" }.all { it.url.query == null })
        assertEquals(listOf("Bearer signed-in", "Bearer signed-in", null, null), requests.map { it.header("Authorization") })
    }

    @Test
    fun upcomingTitlesUseOnlyAnnouncementsInFeedOrderAndTheSelectedViewer() = runBlocking {
        val repo = repository(
            """{"recommends":[{"anime_id":2,"title":"Other section"}],"announcements":[
                {"anime_id":5,"title":"First","poster":{"big":"//img.example/5.webp"}},
                {"anime_id":0,"title":"No id"},{"anime_id":3,"title":"Second"},
                {"anime_id":5,"title":"Duplicate"},{"anime_id":8,"title":" "}
            ]}""",
        )
        assertFailsWith<IllegalStateException> { repo.getUpcomingTitles(13) }
        val titles = repo.getUpcomingTitles(12)
        repo.getUpcomingTitles(null)
        assertEquals(listOf(5L, 3L), titles.map { it.id })
        assertEquals("https://img.example/5.webp", titles.first().posterUrl)
        assertEquals(listOf("Bearer signed-in", null), requests.map { it.header("Authorization") })
        assertTrue(requests.all { it.method == "GET" && it.url.encodedPath == "/feed" && it.url.query == null })
    }

    @Test
    fun similarPicksUseTheExistingTitleEndpointWithoutListingTheSeed() = runBlocking {
        val repo = repository("""[{"anime_id":42,"title":"Seed"},{"anime_id":99,"title":"Another"}]""") {
            assertEquals(listOf("99"), it.url.queryParameterValues("ids"))
            """[{"anime_id":99,"year":2025}]"""
        }
        val similar = repo.getHomeRecommendations(null, similarTo = 42)
        assertEquals(listOf(99L), similar.map { it.id })
        assertEquals(2025, similar.single().year)
        assertEquals(listOf("/anime/42/recommendations", "/anime"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.header("Authorization") == null })
    }

    @Test
    fun completeAndEmptyFeedsSkipBothThePreviewAndCatalogLookup() = runBlocking {
        val full = repository("""{"recommends":[$completeCard]}""")
        assertEquals(1, full.getHomeRecommendations(null) { error("Unexpected preview") }.size)
        assertTrue(repository("{}").getHomeRecommendations(null) { error("Unexpected preview") }.isEmpty())
        assertEquals(listOf("/feed", "/feed"), requests.map { it.url.encodedPath })
    }

    @Test
    fun onlyOneBoundedBatchOfSparseTitlesIsRequestedWithoutDroppingTheTail() = runBlocking {
        val cards = (1..101).joinToString { """{"anime_id":$it,"title":"Item $it"}""" }
        val repo = repository("""{"recommends":[$completeCard,$cards]}""") {
            assertEquals((1..100).map(Int::toString), it.url.queryParameterValues("ids"))
            "[]"
        }
        val titles = repo.getHomeRecommendations(null)
        assertEquals(102, titles.size)
        assertEquals("Item 101", titles.last().title)
        assertEquals(listOf("/feed", "/anime"), requests.map { it.url.encodedPath })
    }

    @Test
    fun optionalLookupFailuresKeepTheFeedButCancellationPropagates() = runBlocking {
        val feed = """{"recommends":[{"anime_id":2,"title":"Second"}]}"""
        val unavailable = repository(feed) { throw IOException("offline") }
        val invalid = repository(feed) { "invalid JSON" }
        for (repo in listOf(unavailable, invalid)) {
            val title = repo.getHomeRecommendations(null).single()
            assertEquals("Second", title.title)
            assertEquals("", title.meta)
            assertNull(title.rating)
        }
        val cancelled = repository(feed) { throw CancellationException("Viewer changed") }
        assertFailsWith<CancellationException> { cancelled.getHomeRecommendations(null) }
        Unit
    }

    @Test
    fun wrongViewerAndInvalidHistorySeedNeverIssueRequests() = runBlocking {
        val repo = repository("{}")
        assertFailsWith<IllegalStateException> { repo.getHomeRecommendations(13) }
        assertFailsWith<IllegalStateException> { repo.getHomeRecommendations(13, similarTo = 42) }
        assertFailsWith<IllegalArgumentException> { repo.getHomeRecommendations(null, similarTo = 0) }
        assertTrue(requests.isEmpty())
    }

    private val completeCard = """{"anime_id":200,"title":"Complete","year":2024,"type":{"name":"TV"},
        "poster":{"big":"//img.example/200.webp"},"rating":8.4,"views":123,"anime_status":{"title":"Completed"}}"""

    private fun repository(
        fixture: String,
        metadata: (Request) -> String = { throw AssertionError("Unexpected catalog lookup") },
    ): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val response = if (request.url.encodedPath == "/anime") metadata(request) else fixture
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = account)
    }
}
