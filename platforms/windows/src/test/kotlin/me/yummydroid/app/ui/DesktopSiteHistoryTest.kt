package me.yummydroid.app.ui

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.PositionDelivery
import me.yummydroid.app.sendPendingPosition
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopSiteHistoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val alice = UserProfile(1, "Alice", "")
    private val bob = UserProfile(2, "Bob", "")

    @Test
    fun pageWithoutVideoIdsIsVisibleImmediatelyAndLaterPagesAreStillRead() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(alice.id, progress(7, 77))
        val nextPage = CountDownLatch(1)
        val state = state(shelf, requests) { request ->
            when (request.url.queryParameter("offset")?.toInt()) {
                0 -> historyReply(request,
                    """{"anime_id":10,"date":300,"title":"Title 10","ep_title":"3","end_time":48,"duration":120}""",
                    """{"anime_id":10,"date":200,"title":"Title 10","ep_title":"2"}""")
                100 -> {
                    check(nextPage.await(5, TimeUnit.SECONDS))
                    historyReply(request, """{"anime_id":10,"video_id":0,"date":100,"ep_title":"1"}""")
                }
                200 -> historyReply(request, """{"anime_id":11,"date":150,"title":"Title 11"}""")
                300 -> historyReply(request)
                else -> throw AssertionError("Unexpected history offset")
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        state.select(BrowseSection.History)
        try {
            await { requests.size >= 2 }
            assertTrue(state.historyLoading)
            assertEquals(listOf(10L, 7L), state.items.map { it.id })
        } finally {
            nextPage.countDown()
        }
        await { !state.historyLoading }
        assertEquals(listOf(10L, 11L, 7L), state.items.map { it.id })
        assertEquals("3", state.history.first().episode)
        assertEquals(48_000L, state.history.first().positionMs)
        assertEquals(0L, state.history.first().videoId)
        assertEquals(4, requests.size)
        assertEquals(listOf(10L, 11L, 7L), shelf.history(alice.id).map { it.anime.id })
        assertFalse(state.sync)
    }

    @Test
    fun freshLoginFetchesAllSiteHistoryPagesWithoutEnablingProgressSync() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, requests) { request ->
            when (request.url.queryParameter("offset")?.toInt()) {
                0 -> historyReply(request, historyRow(10, 300), historyRow(11, 200), historyRow(10, 100))
                100 -> historyReply(request, historyRow(12, 150), historyRow(11, 120))
                200 -> historyReply(request)
                else -> throw AssertionError("Unexpected history offset ${request.url}")
            }
        }

        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading && requests.count { it.url.encodedPath == "/video/watch-history" } == 3 }

        assertTrue(state.siteHistory)
        assertFalse(state.sync)
        assertTrue(shelf.siteHistoryEnabled(alice.id))
        assertEquals(listOf(0, 100, 200), requests.filter { it.url.encodedPath == "/video/watch-history" }
            .map { it.url.queryParameter("offset")?.toInt() })
        assertEquals(listOf(10L, 11L, 12L), state.history.map { it.anime.id })
        assertTrue(requests.filter { it.url.encodedPath.startsWith("/video/") }
            .all { it.method == "GET" })

        state.select(BrowseSection.History)
        assertEquals(listOf(10L, 11L, 12L), state.items.map { it.id })
    }

    @Test
    fun historyPreferenceIsPerAccountAndLegacyDisabledSyncKeepsSiteHistoryOff() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.setSyncEnabled(bob.id, false)
        val state = state(shelf, requests) { request -> historyPage(request, historyRow(10, 300)) }
        state.start()

        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        state.changeSiteHistory(false, state.sessionRevision)
        assertFalse(state.siteHistory)
        assertEquals(false, shelf.siteHistoryEnabled(alice.id))
        val fetchedBeforeDisabledLogin = requests.size
        state.login(bob, "bob-token", remember = false)
        assertFalse(state.siteHistory)
        assertFalse(state.sync)
        assertEquals(fetchedBeforeDisabledLogin, requests.size)

        state.login(alice, "alice-token", remember = false)
        assertFalse(state.siteHistory)
        delay(20)
        assertEquals(fetchedBeforeDisabledLogin, requests.size)
        state.changeSiteHistory(true, state.sessionRevision)
        await { !state.historyLoading && requests.size == fetchedBeforeDisabledLogin + 2 }
        assertEquals(true, shelf.siteHistoryEnabled(alice.id))

        state.changeSync(true)
        assertTrue(state.sync)
    }

    @Test
    fun guestHistoryIsIsolatedAndAutoFetchNeverUploadsProgress() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, progress(90, 9))
        val state = state(shelf, requests) { request -> historyPage(request, historyRow(20, 500)) }
        state.start()
        state.select(BrowseSection.History)
        assertEquals(listOf(90L), state.items.map { it.id })
        assertTrue(requests.isEmpty())

        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        assertEquals(listOf(20L), state.history.map { it.anime.id })
        assertEquals(listOf(90L), shelf.history(0).map { it.anime.id })
        assertTrue(requests.all { it.method == "GET" })
    }

    @Test
    fun staleHistoryResponseCannotReplaceTheNewViewer() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val aliceArrived = CompletableDeferred<Unit>()
        val finishAlice = CountDownLatch(1)
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, requests) { request ->
            if (request.url.queryParameter("offset")?.toInt() == 100) {
                historyReply(request)
            } else if (request.header("Authorization") == "Bearer alice-token") {
                aliceArrived.complete(Unit)
                check(finishAlice.await(5, TimeUnit.SECONDS))
                historyReply(request, historyRow(10, 500))
            } else historyPage(request, historyRow(20, 600))
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        withTimeout(5_000) { aliceArrived.await() }
        try {
            state.login(bob, "bob-token", remember = false)
            await { !state.historyLoading && state.history.singleOrNull()?.anime?.id == 20L }
        } finally {
            finishAlice.countDown()
        }
        assertEquals(bob, state.profile)
        assertEquals(listOf(20L), state.history.map { it.anime.id })
    }

    @Test
    fun damagedGuestHistoryKeepsVisibleItemsUntilSuccessfulRefresh() = runBlocking {
        val directory = temporary.newFolder()
        val shelf = DesktopShelf(directory)
        shelf.save(0, progress(7, 7))
        val state = state(shelf, mutableListOf()) { error("No site history for guests") }
        state.start()
        await { !state.historyLoading && state.history.isNotEmpty() }
        val file = directory.resolve("history-0.json")
        val original = file.readText()
        file.writeText("{")
        state.refreshHistoryNow()
        await { state.historyError != null }
        assertEquals(listOf(7L), state.history.map { it.anime.id })
        assertEquals("{", file.readText())
        file.writeText(original)
        shelf.save(0, progress(8, 8))
        state.refreshHistoryNow()
        await { state.historyError == null && state.history.size == 2 }
    }

    @Test
    fun failedHistoryFetchKeepsVisibleItemsAndReloadRetriesIt() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(alice.id, progress(7, 7))
        var attempts = 0
        val state = state(shelf, requests) { request ->
            attempts++
            if (attempts == 1) {
                response(request, 503, "{}")
            } else {
                historyPage(request, historyRow(8, 800))
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        state.select(BrowseSection.History)
        await { !state.historyLoading && state.historyError != null }
        assertEquals(listOf(7L), state.items.map { it.id })

        state.reload()
        await { !state.historyLoading && state.historyError == null }
        assertEquals(listOf(8L, 7L), state.items.map { it.id })
        assertEquals(3, requests.size)
    }

    @Test
    fun completeSiteSnapshotCanRemoveAConfirmedPositionWithoutLosingAnUnsentOne() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(alice.id, progress(30, 300).copy(updatedAt = 900_000L, positionMs = 0L))
        shelf.save(alice.id, progress(8, 80))
        var onSite = true
        val state = state(shelf, requests) { request ->
            if (onSite) historyPage(request, historyRow(30, 900)) else historyReply(request)
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading && state.history.size == 2 }
        assertTrue(shelf.history(alice.id).single { it.anime.id == 30L }.reflectedOnSite)
        onSite = false
        state.refreshHistoryNow()
        await { !state.historyLoading }
        assertEquals(listOf(8L), state.history.map { it.anime.id })
        assertTrue(requests.all { it.method == "GET" })
        assertEquals(listOf(8L), shelf.history(alice.id).map { it.anime.id })
    }

    @Test
    fun refreshNowCoalescesAnInFlightFetchAndLaterAuthoritativelyClearsRemoteRows() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val arrived = CompletableDeferred<Unit>()
        val finishFirst = CountDownLatch(1)
        var first = true
        var siteHasRows = true
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, requests) { request ->
            when (request.url.queryParameter("offset")?.toInt()) {
                0 -> if (first) {
                    first = false
                    arrived.complete(Unit)
                    check(finishFirst.await(5, TimeUnit.SECONDS))
                    historyReply(request, historyRow(30, 900))
                } else if (siteHasRows) {
                    historyReply(request, historyRow(30, 900))
                } else {
                    historyReply(request)
                }
                100 -> historyReply(request)
                else -> throw AssertionError("Unexpected history offset ${request.url}")
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        withTimeout(5_000) { arrived.await() }
        state.refreshHistoryNow()
        state.refreshHistoryNow()
        assertEquals(1, requests.size)
        try {
            finishFirst.countDown()
            await { !state.historyLoading && state.history.singleOrNull()?.anime?.id == 30L }
        } finally {
            finishFirst.countDown()
        }
        assertEquals(2, requests.size)

        siteHasRows = false
        state.refreshHistoryNow()
        await { !state.historyLoading && state.history.isEmpty() }
        assertEquals(3, requests.size)
    }

    @Test
    fun onlyACompleteResponseSurvivesRestartAndAnEmptySuccessIsAuthoritative() = runBlocking {
        val root = temporary.newFolder()
        val requests = CopyOnWriteArrayList<Request>()
        suspend fun restart(reply: (Request) -> Response): DesktopState {
            val window = state(DesktopShelf(root), requests, reply)
            window.start()
            window.login(alice, "session", remember = false)
            await { !window.historyLoading }
            return window
        }
        restart { historyPage(it, historyRow(7, 100)) }
        val offline = restart { response(it, 503, "{}") }
        assertTrue(offline.historyError != null)
        assertEquals(listOf(7L), offline.history.map { it.anime.id })
        val partial = restart {
            if (it.url.queryParameter("offset") == "0") historyReply(it, historyRow(8, 200))
            else response(it, 503, "{}")
        }
        assertTrue(partial.historyError != null)
        assertEquals(listOf(7L), partial.history.map { it.anime.id })
        assertEquals(listOf(7L), DesktopShelf(root).history(alice.id).map { it.anime.id })
        assertTrue(DesktopShelf(root).history(bob.id).isEmpty())
        restart { historyReply(it) }
        assertTrue(restart { response(it, 503, "{}") }.history.isEmpty())
        assertTrue(DesktopShelf(root).pending(alice.id).isEmpty())
    }

    @Test
    fun staleSnapshotCannotAcknowledgeAnInterveningWriteFromAnotherWindow() {
        val root = temporary.newFolder()
        val first = DesktopShelf(root)
        val second = DesktopShelf(root)
        first.save(alice.id, progress(10, 100))
        val before = first.readHistory(alice.id)
        val old = before.pending.single()
        val staged = me.yummydroid.app.ReconciledHistory(emptyList(), mapOf(old to null))
        second.save(alice.id, progress(10, 100).copy(updatedAt = 200, positionMs = 80))
        assertEquals(null, first.commitAccountHistory(alice.id, before, staged) { true })
        val reopened = DesktopShelf(root)
        assertEquals(80L, reopened.history(alice.id).single().positionMs)
        assertEquals(80L, reopened.pending(alice.id).single().progress?.positionMs)
    }

    @Test
    fun anotherWindowReplacingOnlyMirrorsStopsDeliveryAndRejectsLateAcknowledgement() = runBlocking {
        val root = temporary.newFolder()
        val first = DesktopShelf(root)
        val second = DesktopShelf(root)
        val entry = progress(10, 100)
        val mode = SiteHistoryMode.Synchronize
        first.saveOnline(alice.id, entry, mode, listOf(100, 101))
        val change = first.pending(alice.id).single()
        val sent = mutableListOf<Long>()
        val result = sendPendingPosition(
            change, { it == alice.id }, { first.pending(alice.id) },
            send = {
                sent += it.videoId
                second.saveOnline(alice.id, entry, mode, listOf(100, 102))
                true
            },
            markSent = { first.markSent(it) },
        )
        assertEquals(PositionDelivery.Skipped, result)
        assertEquals(listOf(100L), sent)
        assertFalse(first.markSent(change))
        assertEquals(change.copy(videoIds = listOf(100, 102)), DesktopShelf(root).pending(alice.id).single())
    }

    private suspend fun state(
        shelf: DesktopShelf,
        requests: MutableList<Request>,
        history: (Request) -> Response,
    ): DesktopState {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when (request.url.encodedPath) {
                "/anime" -> response(request, 200, "{\"response\":[]}")
                "/video/watch-history" -> {
                    assertEquals("GET", request.method)
                    requests += request
                    history(request)
                }
                else -> throw AssertionError("Unexpected request ${request.method} ${request.url}")
            }
        }.build()
        val scope = CoroutineScope(currentCoroutineContext())
        return DesktopState(scope, DesktopCatalog(YummyAnimeApi(client)), shelf,
            DesktopPlayback(), DesktopDownloads(scope, temporary.newFolder()))
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(1)
    }

    private fun historyReply(request: Request, vararg rows: String) =
        response(request, 200, "{\"response\":[${rows.joinToString()}]}")

    private fun historyPage(request: Request, vararg rows: String) = when (request.url.queryParameter("offset")?.toInt()) {
        0 -> historyReply(request, *rows)
        100 -> historyReply(request)
        else -> throw AssertionError("Unexpected history offset ${request.url}")
    }

    private fun historyRow(id: Long, date: Long) =
        """{"anime_id":$id,"video_id":${id * 10},"title":"Title $id","ep_title":"1","date":$date}"""

    private fun response(request: Request, code: Int, body: String) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("Test").body(body.toResponseBody()).build()

    private fun progress(animeId: Long, videoId: Long) = DesktopProgress(
        Anime(animeId, "Title $animeId", "", "", "", null, null, views = 0, status = "", type = "",
            genres = emptyList(), blockedIn = emptyList()),
        videoId, "1", "Voice", 10, 100, animeId,
    )
}
