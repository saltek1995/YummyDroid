package me.yummydroid.app.data

import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.OfflineAccountAction.Favorite
import me.yummydroid.app.data.OfflineAccountAction.ListMark
import me.yummydroid.app.data.OfflineAccountAction.Rating
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class OfflineAccountActionsTest {
    private val directory = Files.createTempDirectory("account-actions").toFile()
    private val profile = UserProfile(1, "Alice", "")
    private val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("token-a", profile) }
    private var online = true
    private var status: (Request) -> Int = { 200 }
    private val writes = mutableListOf<String>()
    private val repository = YummyAnimeRepository(
        authStorage = auth,
        isNetworkAvailable = { online },
        api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            if (request.method != "GET") writes += "${request.method} $path ${request.header("Authorization")}"
            val payload = if (path.endsWith("/rates")) "[]" else "{}"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status(request)).message("fixture")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()),
    )

    private fun queue() = OfflineAccountActions(directory, repository)

    @AfterTest
    fun cleanUp() { directory.deleteRecursively() }

    @Test
    fun latestValuePerFieldSurvivesReopeningAndExplicitRemovalsOverrideCachedValues() = runBlocking {
        online = false
        val first = queue()
        first.enqueueList(1, 10, UserAnimeListMark.Planned)
        first.enqueueRating(1, 10, 7)
        first.enqueueFavorite(1, 10, true)
        first.enqueueList(1, 10, null)
        first.enqueueFavorite(1, 11, false)
        assertEquals(4, first.enqueueRating(1, 10, null))
        val pending = queue().pending(1)
        assertEquals(listOf(Favorite(10, true), ListMark(10, null), Favorite(11, false), Rating(10, null)), pending)
        val cached = UserAnimeMark(UserAnimeListMark.Planned)
        assertEquals(UserAnimeMark(isFavorite = true), pending.overlayMark(10, cached))
        assertNull(pending.overlayMark(12, null))
        assertNull(pending.overlayRating(10, 8))
        assertEquals(8, pending.overlayRating(11, 8))
        assertEquals(
            mapOf(10L to UserAnimeMark(isFavorite = true), 12L to cached),
            pending.overlayMarks(mapOf(10L to cached, 11L to UserAnimeMark(isFavorite = true), 12L to cached)),
        )
        assertFalse(directory.listFiles()!!.single().readText().contains("token-a"))
        assertEquals(4, first.flush(1))
        assertTrue(writes.isEmpty())
        online = true
        assertEquals(0, queue().flush(1))
        assertEquals(listOf(
            "PUT /anime/10/list/fav Bearer token-a",
            "DELETE /anime/10/list Bearer token-a",
            "DELETE /anime/11/list/fav Bearer token-a",
            "DELETE /anime/10/rate Bearer token-a",
        ), writes)
    }

    @Test
    fun failedWriteKeepsItselfAndTheTailButFailedRefreshDoesNotRepeatAnAcknowledgedWrite() = runBlocking {
        queue().enqueueList(1, 10, UserAnimeListMark.Watched)
        queue().enqueueRating(1, 10, 9)
        queue().enqueueFavorite(1, 20, true)
        status = { if (it.method == "GET" || it.url.encodedPath.endsWith("/rate")) 503 else 200 }
        val applied = mutableListOf<OfflineAccountAction>()
        assertEquals(2, queue().flush(1) { edit, mark ->
            assertNull(mark)
            applied += edit
        })
        assertEquals(listOf<OfflineAccountAction>(ListMark(10, UserAnimeListMark.Watched)), applied)
        assertEquals(listOf(Rating(10, 9), Favorite(20, true)), queue().pending(1))
        status = { 200 }
        assertEquals(0, queue().flush(1))
        assertEquals(0, queue().flush(1))
        assertEquals(listOf(
            "PUT /anime/10/list Bearer token-a",
            "PUT /anime/10/rate Bearer token-a",
            "PUT /anime/10/rate Bearer token-a",
            "PUT /anime/20/list/fav Bearer token-a",
        ), writes)
        assertEquals(1L, repository.animeMarksChanges.value.userId)
        assertTrue(repository.accountContentChanges.value > 0)
    }

    @Test
    fun delayedLogoutDoesNotDeleteAnotherActiveViewer() {
        auth.saveSession("token-b", UserProfile(2, "Bob", ""))
        repository.logoutProfile(1)
        assertEquals("token-b", auth.readToken())
        repository.logoutProfile(2)
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
    }

    @Test
    fun switchingAccountsStopsReplayAndNeverExposesAnotherProfilesQueue() = runBlocking {
        queue().enqueueFavorite(1, 10, true)
        queue().enqueueRating(1, 12, 4)
        status = {
            if (it.method == "PUT") auth.saveSession("token-b", UserProfile(2, "Bob", ""))
            200
        }
        assertEquals(1, queue().flush(1) { _, _ -> error("The previous viewer must not receive callbacks") })
        assertTrue(queue().pending(1).isEmpty())
        assertFailsWith<IOException> { queue().enqueueRating(1, 10, 5) }
        assertEquals(0, queue().flush(1))
        status = { 200 }
        queue().enqueueRating(2, 12, 6)
        assertEquals(listOf(Rating(12, 6)), queue().pending(2))
        auth.clear()
        assertFailsWith<IOException> { queue().enqueueFavorite(2, 10, true) }
        assertEquals(0, queue().flush(2))
        auth.saveSession("token-new", profile)
        assertEquals(listOf(Rating(12, 4)), queue().pending(1))
        assertEquals(0, queue().flush(1))
        assertEquals(listOf("PUT /anime/10/list/fav Bearer token-a", "PUT /anime/12/rate Bearer token-new"), writes)
    }

    @Test
    fun replacementDuringReplayCannotBeRemovedByThePreviousAcknowledgement() = runBlocking {
        queue().enqueueFavorite(1, 10, true)
        status = {
            if (it.method == "PUT") runBlocking { queue().enqueueFavorite(1, 10, false) }
            200
        }
        val applied = mutableListOf<OfflineAccountAction>()
        assertEquals(0, queue().flush(1) { edit, _ -> applied += edit })
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, false)), applied)
        assertEquals(listOf("PUT /anime/10/list/fav Bearer token-a", "DELETE /anime/10/list/fav Bearer token-a"), writes)
        assertTrue(queue().pending(1).isEmpty())
    }

    @Test
    fun duplicateDuringReplayKeepsTheOriginalPositionAndIsSentOnlyOnce() = runBlocking {
        queue().enqueueRating(1, 10, 8)
        queue().enqueueList(1, 12, UserAnimeListMark.Planned)
        status = {
            if (it.method == "PUT" && it.url.encodedPath.endsWith("/rate")) {
                runBlocking { queue().enqueueRating(1, 10, 8) }
            }
            200
        }
        val applied = mutableListOf<OfflineAccountAction>()
        assertEquals(0, queue().flush(1) { edit, _ -> applied += edit })
        assertEquals(listOf(Rating(10, 8), ListMark(12, UserAnimeListMark.Planned)), applied)
        assertEquals(listOf("PUT /anime/10/rate Bearer token-a", "PUT /anime/12/list Bearer token-a"), writes)
        assertTrue(queue().pending(1).isEmpty())
    }

    @Test
    fun replacingTheNextEditDuringConfirmationSkipsTheObsoleteWrite() = runBlocking {
        queue().enqueueList(1, 10, null)
        queue().enqueueFavorite(1, 10, true)
        assertEquals(0, queue().flush(1) { edit, _ ->
            if (edit is ListMark) queue().enqueueFavorite(1, 10, false)
        })
        assertEquals(listOf("DELETE /anime/10/list Bearer token-a", "DELETE /anime/10/list/fav Bearer token-a"), writes)
        assertTrue(queue().pending(1).isEmpty())
    }

    @Test
    fun renewedLoginCannotReceiveAnOldReplyAndResumesOnlyTheRemainingWrites() = runBlocking {
        queue().enqueueRating(1, 10, 7)
        queue().enqueueFavorite(1, 12, true)
        status = {
            if (it.method == "PUT") auth.saveSession("token-new", profile)
            200
        }
        assertEquals(1, queue().flush(1) { _, _ -> error("Stale reply after session renewal") })
        assertEquals(listOf<OfflineAccountAction>(Favorite(12, true)), queue().pending(1))
        status = { 200 }
        assertEquals(0, queue().flush(1))
        assertEquals(listOf("PUT /anime/10/rate Bearer token-a", "PUT /anime/12/list/fav Bearer token-new"), writes)
    }

    @Test
    fun cancellationPropagatesAndOnlyAnAcknowledgedWriteCanBeRemoved() = runBlocking {
        queue().enqueueFavorite(1, 10, true)
        queue().enqueueRating(1, 12, 4)
        status = { throw CancellationException("during PUT") }
        assertFailsWith<CancellationException> { queue().flush(1) }
        assertEquals(listOf(Favorite(10, true), Rating(12, 4)), queue().pending(1))
        status = { if (it.method == "GET") throw CancellationException("during refresh") else 200 }
        assertFailsWith<CancellationException> { queue().flush(1) }
        assertEquals(listOf(Rating(12, 4)), queue().pending(1))
    }

    @Test
    fun unavailableStorageCannotReportAnEditAsSaved() = runBlocking {
        val blocked = directory.resolve("not-a-directory").apply { writeText("unchanged") }
        val queue = OfflineAccountActions(blocked, repository)
        assertFailsWith<IOException> { queue.enqueueFavorite(1, 10, true) }
        assertEquals("unchanged", blocked.readText())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun invalidEditsAndDamagedStorageDoNotSilentlyReplaceSavedData() = runBlocking {
        assertFailsWith<IllegalArgumentException> { queue().enqueueList(1, 0, null) }
        assertFailsWith<IllegalArgumentException> { queue().enqueueRating(1, 10, 11) }
        queue().enqueueFavorite(1, 10, true)
        val saved = directory.listFiles()!!.single()
        saved.writeText("[{")
        assertFailsWith<IOException> { queue().flush(1) }
        assertFailsWith<IOException> { queue().enqueueFavorite(1, 10, false) }
        assertEquals("[{", saved.readText())
        assertTrue(writes.isEmpty())
    }
}
