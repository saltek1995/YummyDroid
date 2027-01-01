package me.yummydroid.app.data

import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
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

class ClientOfflineAccountActionsTest {
    private val directory = Files.createTempDirectory("client-account-actions").toFile()
    private val viewer = UserProfile(1, "Alice", "")
    private var session: ClientAuthSession? = ClientAuthSession("first-token", viewer)
    private var connected = true
    private var status: (Request) -> Int = { 200 }
    private val writes = mutableListOf<String>()
    private val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        if (request.method != "GET") writes += "${request.method} $path ${request.header("Authorization")}"
        val payload = if (path.endsWith("/rates")) "[]" else """{"list":1,"is_favorite":true}"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status(request)).message("fixture")
            .body("""{"response":$payload}""".toResponseBody()).build()
    }.build())

    private fun queue() = ClientOfflineAccountActions(directory, { session }, api, { connected })

    @AfterTest
    fun cleanUp() { directory.deleteRecursively() }

    @Test
    fun androidQueueSurvivesReopeningAndUsesAbsoluteTargetsForEachField() = runBlocking {
        val file = directory.resolve("1.json")
        file.writeText(
            """[{"type":"list","animeId":10,"mark":"Planned"},{"type":"favorite","animeId":10,"isFavorite":false}]""",
        )
        connected = false
        val first = queue()
        first.enqueueRating(1, 10, 8)
        first.enqueueFavorite(1, 10, true)
        first.enqueueRating(1, 10, null)
        assertEquals(3, first.enqueueList(1, 10, null))
        assertEquals(3, first.flush(1))
        assertTrue(writes.isEmpty())
        val edits = queue().pending(1)
        assertEquals(listOf(Favorite(10, true), Rating(10, null), ListMark(10, null)), edits)
        val cached = UserAnimeMark(UserAnimeListMark.Planned)
        assertEquals(UserAnimeMark(isFavorite = true), edits.overlayMark(10, cached))
        assertNull(edits.overlayRating(10, 9))
        assertEquals(9, edits.overlayRating(11, 9))
        assertFalse(file.readText().contains("first-token"))
        connected = true
        assertEquals(0, queue().flush(1))
        assertEquals(listOf(
            "PUT /anime/10/list/fav Bearer first-token",
            "DELETE /anime/10/rate Bearer first-token",
            "DELETE /anime/10/list Bearer first-token",
        ), writes)
    }

    @Test
    fun confirmedWriteIsRemovedEvenIfRefreshFailsAndUnconfirmedTailIsRetriedInOrder() = runBlocking {
        val queue = queue()
        queue.enqueueFavorite(1, 10, true)
        queue.enqueueRating(1, 11, 4)
        queue.enqueueList(1, 12, UserAnimeListMark.Planned)
        status = { if (it.method == "GET" || it.url.encodedPath.endsWith("/rate")) 503 else 200 }
        val applied = mutableListOf<OfflineAccountAction>()
        assertEquals(2, queue.flush(1) { edit, mark ->
            applied += edit
            assertNull(mark)
        })
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, true)), applied)
        status = { 200 }
        assertEquals(0, queue.flush(1) { edit, mark ->
            applied += edit
            if (edit is ListMark) assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), mark)
        })
        assertEquals(listOf(Favorite(10, true), Rating(11, 4), ListMark(12, UserAnimeListMark.Planned)), applied)
        assertEquals(listOf(
            "PUT /anime/10/list/fav Bearer first-token",
            "PUT /anime/11/rate Bearer first-token",
            "PUT /anime/11/rate Bearer first-token",
            "PUT /anime/12/list Bearer first-token",
        ), writes)
    }

    @Test
    fun onlyLostTransportSchedulesARetryAndTheNextResponseClearsIt() = runBlocking {
        val queue = queue()
        queue.enqueueList(1, 10, UserAnimeListMark.Planned)
        status = { throw java.net.UnknownHostException("offline") }
        assertEquals(1, queue.flush(1))
        assertTrue(queue.waitingForNetwork)
        status = { 401 }
        assertEquals(1, queue.flush(1))
        assertFalse(queue.waitingForNetwork)
        status = { 200 }
        assertEquals(0, queue.flush(1))
        assertFalse(queue.waitingForNetwork)
    }

    @Test
    fun changedSessionSuppressesCallbacksAndKeepsTheTailPrivateUntilTheViewerReturns() = runBlocking {
        val queue = queue()
        queue.enqueueFavorite(1, 10, true)
        queue.enqueueRating(1, 11, 4)
        status = {
            session = ClientAuthSession("other-token", UserProfile(2, "Bob", ""))
            200
        }
        assertEquals(1, queue.flush(1) { _, _ -> error("Stale callback") })
        assertTrue(queue.pending(1).isEmpty())
        assertEquals(0, queue.flush(1))
        assertFailsWith<IOException> { queue.enqueueFavorite(1, 12, false) }
        session = null
        assertTrue(queue.pending(1).isEmpty())
        assertEquals(0, queue.flush(1))
        session = ClientAuthSession("new-token", viewer)
        status = { 200 }
        assertEquals(listOf<OfflineAccountAction>(Rating(11, 4)), queue.pending(1))
        assertEquals(0, queue.flush(1))
        assertEquals(listOf(
            "PUT /anime/10/list/fav Bearer first-token",
            "PUT /anime/11/rate Bearer new-token",
        ), writes)
    }

    @Test
    fun sessionRenewedWhileWaitingForTheHostCannotUseTheOldToken() = runBlocking {
        val queue = ClientOfflineAccountActions(directory, { session }, api, mutate = { previous, _, write ->
            session = ClientAuthSession("new-token", viewer)
            write(previous.token)
        })
        queue.enqueueRating(1, 10, 4)
        assertEquals(1, queue.flush(1))
        assertTrue(writes.isEmpty())
        assertEquals(listOf<OfflineAccountAction>(Rating(10, 4)), queue.pending(1))
    }

    @Test
    fun newerEditDuringReplayWinsAndTheEarlierReplyCannotOverwriteIt() = runBlocking {
        val first = queue()
        first.enqueueFavorite(1, 10, true)
        status = {
            if (it.method == "PUT") runBlocking { queue().enqueueFavorite(1, 10, false) }
            200
        }
        val applied = mutableListOf<OfflineAccountAction>()
        assertEquals(0, first.flush(1) { edit, _ -> applied += edit })
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, false)), applied)
        assertEquals(listOf(
            "PUT /anime/10/list/fav Bearer first-token",
            "DELETE /anime/10/list/fav Bearer first-token",
        ), writes)
    }

    @Test
    fun confirmationCanReplaceTheNextEditAndRefillAnEmptyQueueFromAnotherHandle() = runBlocking {
        val first = ListMark(10, null)
        val replacement = Favorite(10, false)
        val added = Rating(10, 4)
        val sent = mutableListOf<OfflineAccountAction>()
        val replay = ClientOfflineAccountActions(directory, { session }, api, mutate = { _, action, _ ->
            sent += action
            null
        })
        replay.enqueue(1, first)
        replay.enqueueFavorite(1, 10, true)
        val other = queue()
        assertEquals(0, replay.flush(1) { edit, _ ->
            when (edit) {
                first -> other.enqueue(1, replacement)
                replacement -> other.enqueue(1, added)
                else -> Unit
            }
        })
        assertEquals(listOf(first, replacement, added), sent)
        assertTrue(other.pending(1).isEmpty())
    }

    @Test
    fun networkFailuresCanBeDeferredButCancellationRejectionAndCommittedWritesCannot() {
        for (error in listOf(UnknownHostException(), SocketException(), SocketTimeoutException(), EOFException())) {
            assertTrue(IOException(error).canDeferAccountEdit())
        }
        assertFalse(IOException("unknown").canDeferAccountEdit())
        assertTrue(IOException("unknown").canDeferAccountEdit(connected = false))
        for (error in listOf(
            ApiHttpException(403, "Rejected"),
            CaptchaRequiredException("Captcha"),
            CommittedMutationRefreshException(SocketException()),
            CancellationException(),
        )) {
            assertFalse(IOException(error).canDeferAccountEdit(connected = false))
        }
    }
}
