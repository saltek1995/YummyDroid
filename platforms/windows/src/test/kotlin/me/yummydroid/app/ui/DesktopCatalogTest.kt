package me.yummydroid.app.ui

import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.ClientAuthSession
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.data.libraryTitlesById
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopCatalogTest {
    private val viewer = UserProfile(42, "Viewer", "")
    private val libraryViewer = ClientAuthSession("session", viewer)

    private fun catalog(code: Int = 200, reply: (Request) -> String): DesktopCatalog {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .body((if (code == 200) """{"response":$body}""" else body).toResponseBody()).build()
        }.build()
        return DesktopCatalog(YummyAnimeApi(client))
    }

    @Test
    fun createsDefaultClientOnDesktopWithoutAndroidContext() {
        assertNotNull(DesktopCatalog().api)
    }

    @Test
    fun usesSharedSearchFiltersAndDoesNotKeepThePreviousToken() = runBlocking {
        val requests = mutableListOf<Request>()
        val catalog = catalog {
            requests += it
            """[{"anime_id":7,"title":"Test","poster":{"big":"//example.test/7.jpg"}}]"""
        }
        val filters = BrowseFilters(sort = AnimeSort.Rating, fromYear = 2024, genres = setOf("drama"))
        val title = catalog.search(" А & B+ ", filters, 24, "session").value.single()
        assertEquals("https://example.test/7.jpg", title.posterUrl)
        val search = requests.single()
        assertEquals("Bearer session", search.header("Authorization"))
        assertEquals("/anime", search.url.encodedPath)
        assertEquals("А & B+", search.url.queryParameter("q"))
        assertEquals("rating", search.url.queryParameter("sort"))
        assertEquals("2024", search.url.queryParameter("from_year"))
        assertEquals("drama", search.url.queryParameter("genres"))
        assertEquals(CatalogPageRequest.DEFAULT_LIMIT.toString(), search.url.queryParameter("limit"))
        assertEquals("24", search.url.queryParameter("offset"))

        catalog.search(" ", BrowseFilters(), 0, null)
        assertNull(requests.last().url.queryParameter("q"))
        assertNull(requests.last().header("Authorization"))
    }

    @Test
    fun viewerFiltersSkipHiddenPagesAndNeverFallBackToAnUnfilteredGuestCatalog() = runBlocking {
        val size = CatalogPageRequest.DEFAULT_LIMIT
        val offsets = mutableListOf<Int>()
        fun titles(ids: IntRange) = ids.joinToString(prefix = "[", postfix = "]") {
            """{"anime_id":$it,"title":"Title $it"}"""
        }
        val catalog = catalog { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when {
                request.url.encodedPath.endsWith("/lists/0") -> titles(1..(size + 1))
                else -> {
                    val offset = requireNotNull(request.url.queryParameter("offset")).toInt()
                    offsets += offset
                    titles((offset + 1)..minOf(offset + size, size + 3))
                }
            }
        }
        val filter = BrowseFilters(excludedUserMarks = setOf("0"))
        val page = catalog.search("", filter, 0, "session", viewer.id)
        assertEquals(listOf(size + 2L, size + 3L), page.value.map { it.id })
        assertEquals(size + 3, page.page?.nextOffset)
        assertEquals(false, page.page?.canLoadMore)
        assertTrue(catalog.search("", filter, 0, null).value.isEmpty())
        assertEquals(listOf(0, size), offsets)
    }

    @Test
    fun recommendationsKeepTheFirstValidTitlePerIdInFeedOrder() = runBlocking {
        val catalog = catalog { request ->
            assertEquals("GET", request.method)
            assertEquals("Bearer session", request.header("Authorization"))
            if (request.url.encodedPath == "/anime") {
                assertEquals(listOf("9", "3"), request.url.queryParameterValues("ids"))
                return@catalog """[{"anime_id":3,"year":2025},{"anime_id":9,"title":"Other","rating":8.4}]"""
            }
            assertEquals("/feed", request.url.encodedPath)
            assertNull(request.url.query)
            """{"new":[{"anime_id":1,"title":"Other section"}],"recommends":[
                {"anime_id":9,"title":"First","poster":{"big":"//example.test/9.jpg"}},
                {"anime_id":0,"title":"No id"},{"anime_id":3,"title":" "},
                {"anime_id":3,"title":"Second"},{"anime_id":9,"title":"Duplicate"}
            ]}"""
        }
        val titles = catalog.recommendations("session")
        assertEquals(listOf(9L, 3L), titles.map { it.id })
        assertEquals(listOf("First", "Second"), titles.map { it.title })
        assertEquals("https://example.test/9.jpg", titles.first().posterUrl)
        assertEquals(8.4, checkNotNull(titles.first().rating), 0.0)
        assertEquals(2025, titles.last().year)
    }

    @Test
    fun guestRecommendationsDropThePreviousTokenAndAllowAnEmptyFeed() = runBlocking {
        val headers = mutableListOf<String?>()
        val catalog = catalog { request ->
            assertEquals("/feed", request.url.encodedPath)
            headers += request.header("Authorization")
            "{}"
        }
        catalog.recommendations("session")
        assertTrue(catalog.recommendations(null).isEmpty())
        assertEquals(listOf("Bearer session", null), headers)
    }

    @Test
    fun scheduleKeepsBroadcastTimesAndDetailsIncludeVideoVariants() = runBlocking {
        val catalog = catalog { request ->
            when (request.url.encodedPath) {
                "/anime/schedule" -> {
                    assertNull(request.header("Authorization"))
                    """[{"anime_id":7,"title":"Test","episodes":{"aired":3,"count":12,"prev_date":100,"next_date":200}}]"""
                }
                "/anime/7" -> {
                    assertEquals("true", request.url.queryParameter("need_videos"))
                    assertEquals("Bearer session", request.header("Authorization"))
                    """{"anime_id":7,"title":"Test","videos":[{"video_id":9,"number":"3",
                        "iframe_url":"//example.test/video","data":{"player":"Player","dubbing":"Voice"}}]}"""
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
        val airing = catalog.schedule().single()
        assertEquals(3, airing.airedEpisodes)
        assertEquals(12, airing.totalEpisodes)
        assertEquals(100L, airing.previousEpisodeAtSeconds)
        assertEquals(200L, airing.nextEpisodeAtSeconds)
        val details = catalog.details(airing.anime.id, "session")
        assertEquals("Test", details.info.title)
        assertEquals("3", details.videos.single().episode)
        assertEquals("https://example.test/video", details.videos.single().url)
    }

    @Test
    fun loginPreservesPasswordAndProfileUsesReturnedToken() = runBlocking {
        val catalog = catalog { request ->
            when (request.url.encodedPath) {
                "/profile/login" -> {
                    assertEquals("POST", request.method)
                    assertNull(request.header("Authorization"))
                    val json = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                    assertTrue(json.contains("\"login\":\"viewer\""))
                    assertTrue(json.contains("\"password\":\" secret \""))
                    """{"success":true,"token":"session"}"""
                }
                "/profile" -> {
                    assertEquals("Bearer session", request.header("Authorization"))
                    """{"id":42,"nickname":"Viewer"}"""
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
        val session = catalog.login(" viewer ", " secret ")
        assertEquals("session", session.token)
        assertEquals(viewer, session.profile)
    }

    @Test
    fun libraryIncludesFavoritesAndListsInCatalogRankOrderWithoutDuplicates() = runBlocking {
        val catalog = catalog { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when (request.url.encodedPath) {
                "/users/42/lists" -> """[
                    {"anime_id":9,"user":{"list":{"is_fav":true}}},
                    {"anime_id":7,"user":{"list":{"list":{"id":0}}}},
                    {"anime_id":7,"user":{"list":{"is_fav":true}}},
                    {"anime_id":5}]"""
                "/anime" -> {
                    assertEquals(listOf("9", "7"), request.url.queryParameterValues("ids"))
                    """[{"anime_id":7,"title":"A"},{"anime_id":9,"title":"B"}]"""
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
        val page = catalog.libraryPage(libraryViewer, checkNotNull(LibrarySection.All.filters), 0, 36)
        assertEquals(listOf(7L, 9L), page.value.map { it.id })
    }

    @Test
    fun fullListLookupUsesBoundedQueriesAndIncludesTheLastBatch() = runBlocking {
        val ids = (1L..101L).toList()
        val batches = mutableListOf<Int>()
        val catalog = catalog { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> ids.joinToString(prefix = "[", postfix = "]") {
                    """{"anime_id":$it,"user":{"list":{"is_fav":true}}}"""
                }
                "/anime" -> {
                    val batch = request.url.queryParameterValues("ids")
                    batches += batch.size
                    batch.joinToString(prefix = "[", postfix = "]") { """{"anime_id":$it,"title":"Test"}""" }
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
        assertEquals(ids, catalog.api.libraryTitlesById(ids, "session").map { it.id })
        assertEquals(listOf(100, 1), batches)
    }

    @Test
    fun emptyLibraryNeverLoadsTheCatalogAndUnrelatedTitlesAreRejected() = runBlocking {
        val empty = catalog { request ->
            assertEquals("/users/42/lists", request.url.encodedPath)
            "[]"
        }
        assertTrue(empty.libraryPage(libraryViewer, checkNotNull(LibrarySection.All.filters), 0, 36).value.isEmpty())
        val unrelated = catalog { request ->
            if (request.url.encodedPath == "/users/42/lists") {
                """[{"anime_id":7,"user":{"list":{"is_fav":true}}}]"""
            } else {
                """[{"anime_id":99,"title":"Unrelated"}]"""
            }
        }
        val failure = runCatching { unrelated.libraryPage(libraryViewer, checkNotNull(LibrarySection.All.filters), 0, 36) }
        assertTrue(failure.exceptionOrNull() is IOException)
    }

    @Test
    fun safeLoginChallengeRetainsOnlyTheMatchingOneTimeRetry() = runBlocking {
        val bodies = mutableListOf<String>()
        val challenged = catalog(420) { request ->
            bodies += Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()
            """{"error_title":"private-value"}"""
        }
        suspend fun attempt(name: String): CaptchaRequiredException =
            runCatching { challenged.login(name, "private-value") }.exceptionOrNull() as CaptchaRequiredException
        val challenge = attempt("first")
        assertFalse(challenge.stackTraceToString().contains("private-value"))
        challenged.api.submitCaptchaResponse(challenge, "confirmed")
        attempt("second")
        attempt("first")
        attempt("first")
        assertEquals(listOf(false, false, true, false), bodies.map { it.contains("confirmed") })
    }

    @Test
    fun failuresHidePrivateContentAndPreserveHttpStatusAndCancellation() = runBlocking {
        val denied = catalog(401) { """{"error_title":"private-value"}""" }
        val failure = runCatching { denied.login("viewer", "private-value") }.exceptionOrNull()
        assertEquals(401, (failure as ApiHttpException).statusCode)
        assertFalse(failure.stackTraceToString().contains("private-value"))
        val offline = catalog { throw IOException("private-value") }
        val network = runCatching { offline.profile("private-value") }.exceptionOrNull()
        assertTrue(network is IOException)
        assertFalse(checkNotNull(network).stackTraceToString().contains("private-value"))
        val cancelled = catalog { throw CancellationException() }
        assertTrue(runCatching { cancelled.schedule() }.exceptionOrNull() is CancellationException)
    }
}
