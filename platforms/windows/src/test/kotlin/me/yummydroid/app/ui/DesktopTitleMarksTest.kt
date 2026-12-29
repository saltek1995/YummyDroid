package me.yummydroid.app.ui

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.ClientAuthSession
import me.yummydroid.app.data.UserProfile
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class DesktopTitleMarksTest {
    private val requests = mutableListOf<String>()
    private val updates = mutableListOf<Pair<Int?, Double?>>()
    private val projections = mutableListOf<Pair<UserAnimeMark, UserAnimeMark>>()
    private val published = mutableListOf<Pair<Int, UserAnimeMark>>()
    private var invalidations = 0

    @get:Rule val folder = TemporaryFolder()

    private suspend fun CoroutineScope.marks(
        connected: () -> Boolean = { true }, reply: (Request) -> String,
    ): DesktopTitleMarks {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            requests += request.method + " " + path
            assertEquals(if (path.endsWith("/rates")) null else "Bearer session", request.header("Authorization"))
            val payload = reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()
        val api = YummyAnimeApi(client)
        val account = DesktopAccountEdits(
            this, folder.newFolder(), api, ClientAuthSession("session", UserProfile(1, "Alice", "")), 1L,
            active = { true }, online = { true }, connected = connected,
            cached = { null }, invalidate = { invalidations++ },
            ratingChanged = { _, _ -> fail("Unexpected replay") }, saveFailed = { fail("Unexpected queue error") },
            markChanged = { _, visible, confirmed ->
                projections += visible to confirmed
                if (visible == confirmed && published.lastOrNull()?.second != confirmed) published += invalidations to confirmed
            },
        )
        val observer = launch { account.observe() }
        try {
            withTimeout(5_000) { while (account.state.loading) delay(5) }
        } finally {
            observer.cancelAndJoin()
        }
        return DesktopTitleMarks(
            api, "session", 41L, 7, 7.5, { invalidations++ },
            { rating, average -> updates += rating to average }, account = account,
        )
    }

    private fun Request.payload() = Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8()

    @Test fun connectionLossDuringTheInitialReadStillAllowsLocalEdits() = runBlocking {
        var connected = true
        val state = marks(connected = { connected }) {
            connected = false
            """{"list":0,"is_favorite":true}"""
        }
        state.load()
        assertEquals(UserAnimeMark(), state.mark)
        state.selectList(UserAnimeListMark.Planned)
        state.toggleFavorite()
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), state.mark)
        assertEquals(listOf("GET /anime/41/list"), requests)
        state.dispose()
    }

    @Test fun aChallengeKeepsTheConfirmedMarkWithoutPretendingTheConnectionFailed() = runBlocking {
        val state = marks { request ->
            if (request.method == "GET") """{"list":1}"""
            else throw me.yummydroid.app.data.CaptchaRequiredException("verify")
        }
        state.load()
        state.selectList(UserAnimeListMark.Watching)
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned), state.mark)
        assertTrue(state.notice.orEmpty().contains("CAPTCHA"))
        assertEquals(1, requests.count { it.startsWith("PUT ") })
        assertEquals(0, invalidations)
    }

    @Test fun listAndFavoriteUseTheLatestServerStateAndSkipUnchangedSelections() = runBlocking {
        val replies = ArrayDeque(listOf(
            """{"list":1}""", """{"list":0}""", """{"list":0,"is_favorite":true}""",
            """{"is_favorite":true}""", "{}",
        ))
        val state = marks { request ->
            if (request.method == "PUT" && request.url.encodedPath.endsWith("/list")) {
                assertTrue(request.payload().contains("\"list\":0"))
            }
            if (request.method == "GET") replies.removeFirst() else "{}"
        }
        state.load()
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned), state.mark)
        state.selectList(UserAnimeListMark.Planned)
        state.selectList(UserAnimeListMark.Watching)
        state.setFavorite(true)
        state.setFavorite(true)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watching, true), state.mark)
        state.selectList(null)
        assertEquals(UserAnimeMark(isFavorite = true), state.mark)
        state.setFavorite(false)
        assertEquals(UserAnimeMark(), state.mark)
        assertEquals(4, invalidations)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watching) to UserAnimeMark(UserAnimeListMark.Planned), projections[1])
        assertEquals(9, projections.size)
        assertEquals(listOf(
            0 to UserAnimeMark(UserAnimeListMark.Planned),
            1 to UserAnimeMark(UserAnimeListMark.Watching),
            2 to UserAnimeMark(UserAnimeListMark.Watching, true),
            3 to UserAnimeMark(isFavorite = true),
            4 to UserAnimeMark(),
        ), published)
        assertEquals(listOf(
            "GET /anime/41/list", "PUT /anime/41/list", "GET /anime/41/list",
            "PUT /anime/41/list/fav", "GET /anime/41/list",
            "DELETE /anime/41/list", "GET /anime/41/list",
            "DELETE /anime/41/list/fav", "GET /anime/41/list",
        ), requests)
    }

    @Test fun ratingUsesThePersonalScoreAndTheUpdatedPublicAverageIndependently() = runBlocking {
        val state = marks { request ->
            when (request.method) {
                "PUT" -> {
                    assertEquals("""{"rate":10}""", request.payload())
                    "{}"
                }
                "GET" -> if (request.url.encodedPath == "/anime/41") """{"anime_id":41,"title":"Title","user_rating":10}"""
                else if (updates.isEmpty()) """[{"rating":10,"count":1},{"rating":6,"count":3}]""" else "[]"
                else -> "{}"
            }
        }
        state.rate(7)
        state.rate(0)
        state.rate(11)
        state.rate(10)
        assertEquals(10, state.rating)
        assertEquals(7.0, requireNotNull(state.average), 0.0)
        state.rate(null)
        state.rate(null)
        assertNull(state.rating)
        assertNull(state.average)
        assertEquals(listOf(10 to 7.0, null to null), updates)
        assertTrue(published.isEmpty())
        assertEquals(2, invalidations)
        assertEquals(listOf(
            "PUT /anime/41/rate", "GET /anime/41/rates", "GET /anime/41", "DELETE /anime/41/rate", "GET /anime/41/rates",
        ), requests)
    }

    @Test fun committedWritesSurviveFailedRefreshWithoutRepeatingTheMutation() = runBlocking {
        val state = marks { request ->
            if (requests.size == 1) """{"list":2}"""
            else if (request.method == "GET") throw IOException("private server message")
            else "{}"
        }
        state.load()
        state.setFavorite(true)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watched, true), state.mark)
        assertEquals(1 to UserAnimeMark(UserAnimeListMark.Watched, true), published.last())
        assertTrue(requireNotNull(state.notice).contains("сохранено"))
        state.rate(8)
        assertEquals(listOf(8 to 7.5), updates)
        assertFalse(requireNotNull(state.notice).contains("private"))
        assertEquals(2, invalidations)
        assertEquals(2, requests.count { it.startsWith("PUT") })
    }

    @Test fun readFailuresAllowRetryAndRejectedWritesLeaveConfirmedDataIntact() = runBlocking {
        val state = marks {
            if (requests.size == 2) """{"list":3}""" else throw IOException("private server message")
        }
        state.load()
        assertFalse(requireNotNull(state.notice).contains("private"))
        state.setFavorite(true)
        state.selectList(UserAnimeListMark.Watching)
        assertEquals(1, requests.size)
        state.load()
        assertNull(state.notice)
        state.selectList(null)
        state.rate(null)
        assertEquals(UserAnimeMark(UserAnimeListMark.Dropped), state.mark)
        assertEquals(7, state.rating)
        assertFalse(state.busy)
        assertEquals(0, invalidations)
        val previous = UserAnimeMark(UserAnimeListMark.Dropped)
        assertEquals(listOf(0 to previous), published)
        assertEquals(listOf(previous to previous, UserAnimeMark() to previous, previous to previous), projections)
        assertTrue(updates.isEmpty())
    }

    @Test fun cancellationReleasesTheBusyFlagAndDoesNotShowAnError() = runBlocking {
        val state = marks { throw CancellationException() }
        assertThrows(CancellationException::class.java) { runBlocking { state.load() } }
        assertFalse(state.busy)
        assertNull(state.notice)
        assertEquals(0, invalidations)
    }

    @Test fun favoriteUsesTheLastConfirmationAfterASiteErrorAndIgnoresDisposedActions() = runBlocking {
        val state = marks {
            when (requests.size) {
                1 -> """{"list":1}"""
                2 -> throw IOException()
                3 -> "{}"
                4 -> """{"list":1,"is_favorite":true}"""
                else -> error("Unexpected request")
            }
        }
        state.toggleFavorite()
        state.load()
        state.load()
        assertNotNull(state.notice)
        state.toggleFavorite()
        assertNull(state.notice)
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), state.mark)
        state.dispose()
        state.toggleFavorite()
        state.selectList(null)
        state.load()
        assertEquals(1, invalidations)
        assertEquals(listOf(
            "GET /anime/41/list", "GET /anime/41/list", "PUT /anime/41/list/fav", "GET /anime/41/list",
        ), requests)
    }
}
