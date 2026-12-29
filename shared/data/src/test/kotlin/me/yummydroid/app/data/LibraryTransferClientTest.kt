package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class LibraryTransferClientTest {
    private val change = LibraryChange(
        LibraryEntry(animeId = 12, externalId = 123, title = "Title", status = null),
        UserAnimeListMark.Planned,
    )

    private fun response(request: Request, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body("{\"response\":$body}".toResponseBody())
        .build()

    @Test
    fun directEditWaitsForTheTransferPutAfterItsPreflightHasStarted() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<Request>()
        val preflightStarted = CompletableDeferred<Unit>()
        val releasePreflight = CompletableDeferred<Unit>()
        val putStarted = CompletableDeferred<Unit>()
        val releasePut = CompletableDeferred<Unit>()
        val followUpStarted = CompletableDeferred<Unit>()
        val releaseFollowUp = CompletableDeferred<Unit>()
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            when (requests.size) {
                1 -> {
                    preflightStarted.complete(Unit)
                    runBlocking { withTimeout(5_000) { releasePreflight.await() } }
                    response(request, "{\"list\":null}")
                }
                2 -> {
                    putStarted.complete(Unit)
                    runBlocking { withTimeout(5_000) { releasePut.await() } }
                    response(request, "true")
                }
                3 -> {
                    followUpStarted.complete(Unit)
                    runBlocking { withTimeout(5_000) { releaseFollowUp.await() } }
                    response(request, "{\"list\":1}")
                }
                else -> response(request, "{\"list\":2}")
            }
        }.build())
        val client = LibraryTransferClient(api, tokenForProfile = { "session" }, mutate = { _, action -> action("session") })

        val transfer = async(start = CoroutineStart.UNDISPATCHED) {
            client.applyLibraryChanges(42, listOf(change)) { _, _ -> }
        }
        withTimeout(5_000) { preflightStarted.await() }
        val direct = async(start = CoroutineStart.UNDISPATCHED) {
            api.setAnimeListMark(change.entry.animeId, UserAnimeListMark.Watched, "session")
        }
        assertFalse(direct.isCompleted)

        releasePreflight.complete(Unit)
        withTimeout(5_000) { putStarted.await() }
        assertEquals(listOf("GET", "PUT"), requests.map { it.method })
        assertFalse(direct.isCompleted)

        releasePut.complete(Unit)
        withTimeout(5_000) { followUpStarted.await() }
        assertFalse(direct.isCompleted)
        releaseFollowUp.complete(Unit)
        transfer.await()
        direct.await()
        assertEquals(listOf("GET", "PUT", "GET", "PUT", "GET"), requests.map { it.method })
    }

    @Test
    fun stopOrCredentialInvalidationBeforeWritePreventsThePut() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<Request>()
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            response(request, "{\"list\":null}")
        }.build())
        var token: String? = "session"
        val client = LibraryTransferClient(api, tokenForProfile = { token }, mutate = { _, action -> action("session") })

        var stop = false
        client.applyLibraryChanges(42, listOf(change), beforeWrite = { stop = true }, shouldStop = { stop }) { _, _ -> }
        assertEquals(listOf("GET"), requests.map { it.method })

        requests.clear()
        assertFailsWith<IllegalStateException> {
            client.applyLibraryChanges(42, listOf(change), beforeWrite = { token = null }) { _, _ -> }
        }
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun failedConfirmationAfterCommittedPutDoesNotRetryTheWrite() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<Request>()
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            when (request.method) {
                "PUT" -> response(request, "true")
                else -> if (requests.size == 1) response(request, "{\"list\":null,\"is_favorite\":true}")
                    else throw IOException("confirmation failed")
            }
        }.build())
        val client = LibraryTransferClient(api, tokenForProfile = { "session" }, mutate = { _, action -> action("session") })
        val changed = mutableListOf<UserAnimeMark>()

        client.applyLibraryChanges(42, listOf(change)) { _, mark -> changed += mark }

        assertEquals(listOf("GET", "PUT", "GET"), requests.map { it.method })
        assertEquals(listOf(UserAnimeMark(UserAnimeListMark.Planned, true)), changed)
        assertTrue(requests.all { it.header("Authorization") == "Bearer session" })
    }
}
