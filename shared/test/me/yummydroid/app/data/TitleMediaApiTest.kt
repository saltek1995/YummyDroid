package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class TitleMediaApiTest {
    private val requests = mutableListOf<Request>()

    private fun titleMediaRows(path: String): String = when (path) {
        "/anime/42/trailers" -> """[
            {"anime_id":42,"number":"1","iframe_url":"//youtube.com/embed/abc_123-xyz?autoplay=1"},
            {"anime_id":42,"iframe_url":"https://youtu.be/abc_123-xyz"},
            {"anime_id":41,"iframe_url":"https://vkvideo.ru/video8_9"},
            {"anime_id":42,"iframe_url":"https://vkvideo.ru.evil.test/video8_9"}
        ]"""
        "/anime/42/lists" -> """[
            {"list_id":4,"count":3},{"list_id":0,"count":0},{"list_id":3,"count":-1},
            {"list_id":6,"count":7},{"list_id":9,"count":1}
        ]"""
        else -> error("Unexpected title request $path")
    }

    private fun titleMediaResponse(request: Request): Response {
        requests += request
        val rows = titleMediaRows(request.url.encodedPath)
        return Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK")
            .body("""{"response":$rows}""".toResponseBody())
            .build()
    }

    @Test
    fun publicTitleMediaUsesOnlyTheSelectedTitleAndCanonicalVideoPages() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { titleMediaResponse(it.request()) }.build()
        val api = YummyAnimeApi(client)
        assertTrue(api.getAnimeTrailers(0).isEmpty())
        assertTrue(api.getAnimeListStatistics(-1).isEmpty)
        assertTrue(requests.isEmpty())
        assertEquals(
            listOf(AnimeTrailer("1", "", "YouTube", "https://www.youtube.com/watch?v=abc_123-xyz")),
            api.getAnimeTrailers(42),
        )
        assertEquals(
            AnimeListStatistics(mapOf(UserAnimeListMark.Watching to 0L), favorites = 3L, subscriptions = 7L),
            api.getAnimeListStatistics(42),
        )
        assertEquals(listOf("/anime/42/trailers", "/anime/42/lists"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == null })
    }
}
