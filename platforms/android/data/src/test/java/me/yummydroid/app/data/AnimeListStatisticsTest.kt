package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class AnimeListStatisticsTest {
    private val requests = mutableListOf<Request>()

    @Test
    fun publicTitleCountsUseDisplayOrderAndKeepOverlappingListsSeparate() = runBlocking {
        val repository = repository(
            """[
                {"list_id":3,"count":3},{"list_id":6,"count":27},{"list_id":4,"count":12},
                {"list_id":1,"count":11},{"list_id":5,"count":0},{"list_id":2,"count":4294967296},
                {"list_id":0,"count":18},{"list_id":19,"count":20}
            ]""",
        )
        val stats = repository.getAnimeListStatistics(42)
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("/anime/42/lists", request.url.encodedPath)
        assertNull(request.header("Authorization"))
        assertEquals(UserAnimeListMark.displayOrder, stats.statuses.keys.toList())
        assertEquals(listOf(18L, 11L, 4294967296L, 0L, 3L), stats.statuses.values.toList())
        assertEquals(12L, stats.favorites)
        assertEquals(27L, stats.subscriptions)
    }

    @Test
    fun omittedOrInvalidRowsDoNotCreateZeroesOrInflateCounts() = runBlocking {
        val repository = repository(
            """[
                {"list_id":0,"count":0},{"list_id":0,"count":0},{"list_id":2},
                {"list_id":-1,"count":8},{"count":3},{"list_id":3,"count":-1},{"list_id":4,"count":null}
            ]""",
        )
        assertEquals(
            AnimeListStatistics(statuses = mapOf(UserAnimeListMark.Watching to 0L)),
            repository.getAnimeListStatistics(42),
        )
    }

    @Test
    fun unknownListsAreEmptyAndInvalidTitlesNeverRequestStatistics() = runBlocking {
        val repository = repository("""[{"list_id":8,"count":100}]""")
        assertTrue(repository.getAnimeListStatistics(0).isEmpty)
        assertTrue(repository.getAnimeListStatistics(-1).isEmpty)
        assertTrue(requests.isEmpty())
        assertTrue(repository.getAnimeListStatistics(42).isEmpty)
        assertEquals(1, requests.size)
    }

    private fun repository(rows: String): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$rows}""".toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client))
    }
}
