package me.yummydroid.app.data

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class TenraiEpisodeSourceTest {
    private val requests = mutableListOf<Request>()
    private var now = 0L

    // Intercept before DNS. Advancing the clock also avoids wall-clock rate-limit sleeps.
    private fun source(respond: (Request) -> Response): TenraiEpisodeSource {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            now += 1_000L
            requests += chain.request()
            respond(chain.request())
        }.build()
        return TenraiEpisodeSource(client) { now }
    }

    private fun Request.response(json: String, status: Int = 200) = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
        .body(json.toResponseBody()).build()

    @Test
    fun detailsAcceptOnlyTheExplicitMyAnimeListIdAndRemainReadableWithMalformedIds() {
        fun details(ids: String) = Json.decodeFromString(
            AnimeDto.serializer(), """{"anime_id":4,"title":"Test","remote_ids":$ids}""",
        ).toDetails(Locale.ROOT)

        assertEquals(27L, details("""{"myanimelist_id":27,"shikimori_id":19}""").myAnimeListId)
        assertEquals(27L, details("""{"myanimelist_id":"27"}""").myAnimeListId)
        assertNull(AnimeDto(animeId = 4).toDetails(Locale.ROOT).myAnimeListId)
        for (invalid in listOf(
            "null", "[]", "false", """{"shikimori_id":27}""", """{"myanimelist_id":{"id":12}}""",
            """{"myanimelist_id":[12]}""", """{"myanimelist_id":0}""", """{"myanimelist_id":"2.2"}""",
            """{"myanimelist_id":"-5"}""", """{"myanimelist_id":"9223372036854775808"}""",
        )) {
            val anime = details(invalid)
            assertEquals("Test", anime.title)
            assertNull(anime.myAnimeListId, invalid)
        }
    }

    @Test
    fun matchesOnlyExplicitFlagsByEpisodeNumberAcrossPagesAndCachesByMalId() = runBlocking {
        val source = source { request ->
            request.response(when (request.url.query) {
                "filler=true&page=1" -> """{"pagination":{"has_next_page":true},"data":[
                    {"mal_id":1181,"filler":true,"recap":false,"title":"Ignored"},
                    {"mal_id":0,"filler":true},{"mal_id":5.5,"filler":true},
                    {"mal_id":"6","filler":true},{"mal_id":3,"filler":"true"},
                    {"mal_id":4,"title":"Filler","filler":false},null]}"""
                "filler=true&page=2" -> """{"pagination":{"has_next_page":false},"data":[
                    {"mal_id":1210,"filler":true}]}"""
                "recap=true&page=1" -> """{"data":[{"mal_id":7,"recap":true}]}"""
                else -> error("Unexpected query")
            })
        }
        val labels = EpisodeLabels(setOf(1181, 1210), setOf(7))
        assertEquals(EpisodeLabels(), source.labels(0))
        assertEquals(labels, source.labels(42))
        assertEquals(labels, source.labels(42))
        assertEquals(3, requests.size)
        assertTrue(requests.all {
            it.url.isHttps && it.url.host == "api.tenrai.org" && it.url.encodedPath == "/v1/anime/42/episodes" &&
                it.method == "GET" && it.header("Authorization") == null && it.header("Cookie") == null
        })
        source.labels(43)
        assertEquals(6, requests.size)
        now += TimeUnit.HOURS.toMillis(13)
        assertEquals(labels, source.labels(42))
        assertEquals(9, requests.size)
    }

    @Test
    fun boundsPaginationAndKeepsOnlyVerifiedRowsOnFailure() = runBlocking {
        val source = source { request ->
            request.response(
                if (request.url.queryParameter("recap") != null) "broken"
                else """{"pagination":{"has_next_page":true},"data":[{"mal_id":8,"filler":true}]}""",
            )
        }
        repeat(2) { assertEquals(EpisodeLabels(setOf(8)), source.labels(6)) }
        assertEquals(4, requests.size)
        now += TimeUnit.MINUTES.toMillis(6)
        source.labels(6)
        assertEquals(8, requests.size)
    }

    @Test
    fun rateLimitAlsoPausesOtherTitles() = runBlocking {
        val source = source { it.response("{}", 429).newBuilder().header("Retry-After", "90").build() }
        assertEquals(EpisodeLabels(), source.labels(6))
        now += 80_000L
        assertEquals(EpisodeLabels(), source.labels(7))
        assertEquals(1, requests.size)
        now += 12_000L
        source.labels(7)
        assertEquals(2, requests.size)
    }

    @Test
    fun unavailableRecapPageKeepsFillersAndPausesOnlyUncachedTitlesUntilTheDefaultDeadline() = runBlocking {
        val source = source { request ->
            if (requests.size == 2) request.response("{}", 503).newBuilder().header("Retry-After", "bad").build()
            else request.response("""{"data":[{"mal_id":8,"filler":true}]}""")
        }
        val partial = EpisodeLabels(setOf(8))
        assertEquals(partial, source.labels(6))
        now += 59_999L
        assertEquals(partial, source.labels(6))
        assertEquals(EpisodeLabels(), source.labels(7))
        assertEquals(2, requests.size)
        now++
        assertEquals(partial, source.labels(7))
        assertEquals(4, requests.size)
    }

    @Test
    fun oversizedButValidSecondPageIsRejectedBeforeAddingItsRows() = runBlocking {
        val source = source { request ->
            request.response(
                if (requests.size == 1) """{"pagination":{"has_next_page":true},"data":[{"mal_id":2,"filler":true}]}"""
                else """{"data":[{"mal_id":3,"filler":true}]}""".padEnd(1_048_577),
            )
        }
        assertEquals(EpisodeLabels(setOf(2)), source.labels(6))
        assertEquals(2, requests.size)
    }

    @Test
    fun cancellationPropagatesAndDoesNotPopulateTheCache() = runBlocking {
        val source = source { request ->
            if (requests.size == 1) throw CancellationException("Left the episode grid")
            request.response("""{"data":[]}""")
        }
        assertFailsWith<CancellationException> { source.labels(6) }
        assertEquals(EpisodeLabels(), source.labels(6))
        assertEquals(3, requests.size)
    }
}
