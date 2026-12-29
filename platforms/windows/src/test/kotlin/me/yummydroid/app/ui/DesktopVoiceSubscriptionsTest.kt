package me.yummydroid.app.ui

import me.yummydroid.app.LoadedAnimeDetails
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopVoiceSubscriptionsTest {
    private val requests = mutableListOf<String>()
    private val title = """{"anime_id":7,"title":"Аниме","anime_status":{"title":"Онгоинг"},"videos":[
        {"video_id":9,"index":2,"subscribed":true,"data":{"player":"Kodik","player_id":3,"dubbing":"Studio"}},
        {"video_id":8,"index":1,"data":{"player":"Kodik","player_id":3,"dubbing":"Озвучка Studio"}},
        {"video_id":6,"index":1,"data":{"player":"Kodik","player_id":3,"dubbing":"Субтитры Studio"}},
        {"video_id":5,"index":1,"data":{"player":"Sibnet","player_id":4,"dubbing":"Studio"}},
        {"video_id":0,"data":{"player":"Kodik","dubbing":"Unavailable"}},
        {"video_id":4,"data":{"player":"Kodik","dubbing":"Kodik"}}]}"""

    private fun api(token: String = "session", reply: (String) -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer $token", request.header("Authorization"))
            val path = "${request.method} ${request.url.encodedPath}"
            requests += path
            val payload = reply(path)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }

    @Test
    fun onlySignedInViewersWithAnOngoingTitleAndUsableSourcesSeeTheAction() = runBlocking {
        val (info, videos) = api { title }.getAnimeWithVideos(7, "session")
        val details = LoadedAnimeDetails(info, videos)
        assertTrue(details.canManageVoiceSubscriptions("session"))
        assertFalse(details.canManageVoiceSubscriptions(null))
        assertFalse(details.canManageVoiceSubscriptions(" "))
        assertFalse(details.copy(details = info.copy(status = "Завершён")).canManageVoiceSubscriptions("session"))
        assertFalse(details.copy(videos = videos.map { it.copy(animeId = 8) }).canManageVoiceSubscriptions("session"))
        assertFalse(details.copy(videos = emptyList()).canManageVoiceSubscriptions("session"))
    }

    @Test
    fun toggleUsesTheFirstEpisodeAndOnlyChangesTheMatchingPlayerAndTrack() = runBlocking {
        val state = DesktopVoiceSubscriptions(api { path ->
            when (path) {
                "GET /anime/7" -> title
                "DELETE /video/8/subscribe" -> """{"subscribed":false}"""
                "PUT /video/6/subscribe" -> """{"subscribed":true}"""
                else -> error("Unexpected request $path")
            }
        }, "session", 7)
        state.refresh()
        val rows = assertNotNull(state.rows)
        assertEquals(setOf(5L, 6L, 8L), rows.map { it.id }.toSet())
        val dub = rows.single { it.id == 8L }
        assertTrue(dub.subscribed)
        val mutation = launch(start = CoroutineStart.UNDISPATCHED) { state.toggle(dub) }
        state.toggle(dub)
        mutation.join()
        state.toggle(dub)
        assertTrue(assertNotNull(state.rows).none { it.subscribed })
        state.toggle(rows.single { it.id == 6L })
        assertEquals(6L, assertNotNull(state.rows).single { it.subscribed }.id)
        assertEquals(listOf("GET /anime/7", "DELETE /video/8/subscribe", "PUT /video/6/subscribe"), requests)
    }

    @Test
    fun failedLoadsAndUnconfirmedWritesAreRetryableWithoutChangingTheLastConfirmedState() = runBlocking {
        val state = DesktopVoiceSubscriptions(api {
            when (requests.size) {
                1, 3 -> throw IOException()
                2 -> title
                4 -> """{"subscribed":false}"""
                else -> """{"subscribed":true}"""
            }
        }, "session", 7)
        state.refresh()
        assertTrue(state.loadFailed)
        state.refresh()
        assertFalse(state.loadFailed)
        val row = assertNotNull(state.rows).single { it.id == 5L }
        repeat(2) {
            state.toggle(row)
            assertSame(row, state.failed)
            assertNull(state.pending)
            assertFalse(assertNotNull(state.rows).single { it.id == 5L }.subscribed)
        }
        state.toggle(row)
        assertNull(state.failed)
        assertTrue(assertNotNull(state.rows).single { it.id == 5L }.subscribed)
        assertEquals(List(3) { "PUT /video/5/subscribe" }, requests.drop(2))
    }

    @Test
    fun previousAccountAndRefreshedRowsAreIgnoredEvenWhenTheirIdsMatch() = runBlocking {
        val first = DesktopVoiceSubscriptions(api { title }, "session", 7)
        first.refresh()
        val original = assertNotNull(first.rows).first()
        first.refresh()
        first.toggle(original)
        val second = DesktopVoiceSubscriptions(api("next") { title }, "next", 7)
        second.refresh()
        second.toggle(original)
        assertEquals(List(3) { "GET /anime/7" }, requests)
    }

    @Test
    fun cancellationReleasesTheRowWithoutReportingAFailure() = runBlocking {
        val state = DesktopVoiceSubscriptions(api {
            if (it == "GET /anime/7") title else throw CancellationException()
        }, "session", 7)
        state.refresh()
        val row = assertNotNull(state.rows).first()
        assertFailsWith<CancellationException> { state.toggle(row) }
        assertNull(state.failed)
        assertNull(state.pending)
        assertSame(row, assertNotNull(state.rows).first())
    }
}
