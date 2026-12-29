package me.yummydroid.app.ui

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.assertFailsWith
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.data.VoteKind
import me.yummydroid.app.data.VoteTarget
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopVoteSessionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun successThenOfflineRemovalKeepsConfirmedTotalsAndOriginalOwnerReplaysIt() = runBlocking {
        val target = VoteTarget(VoteKind.Post, 9)
        val requests = CopyOnWriteArrayList<Request>()
        var online = true
        val api = voteApi { request ->
            requests += request
            if (!online) throw IOException("offline")
            assertEquals("Bearer token", request.header("Authorization"))
            assertEquals("/posts/9/vote", request.url.encodedPath)
            when (request.method) {
                "PUT" -> "{\"likes\":8,\"dislikes\":1}"
                "DELETE" -> "{\"likes\":7,\"dislikes\":2}"
                else -> throw AssertionError(request.method)
            }
        }
        val directory = temporary.newFolder()
        val session = DesktopVoteSession(1, api, directory, { "token" })

        assertEquals(ReadingVotes(8, 1, 1), session.submit(target, 1))
        online = false
        assertNull(session.submit(target, -1))
        assertNull(session.submit(target, 0))
        assertTrue(session.pending(target))
        assertEquals(ReadingVotes(8, 1, 1), session.totals(target))
        assertEquals(0, session.selection(target, 1))
        assertEquals(listOf("PUT", "PUT"), requests.map { it.method })

        val otherOwner = DesktopVoteSession(2, api, directory, { "token" })
        val otherObserver = launch { otherOwner.observe() }
        try {
            otherOwner.awaitRestored()
            assertEquals(2, requests.size)
        } finally {
            otherObserver.cancelAndJoin()
        }

        online = true
        val hiddenArticle = ReadingVotes(8, 1, 1)
        val restored = DesktopVoteSession(1, api, directory, { "token" })
        val observer = launch { restored.observe() }
        try {
            await { restored.totals(target) == ReadingVotes(7, 2, 0) && !restored.pending(target) }
            assertEquals(listOf("PUT", "PUT", "DELETE"), requests.map { it.method })
            assertFalse(restored.rejected(target))
            assertEquals(0, restored.selection(target, 1))
            val reopened = restored.readingVoting(target, hiddenArticle)
            assertEquals(ReadingVotes(7, 2, 0), reopened.totals)
            assertEquals(0, reopened.choice())
            val refreshed = restored.readingVoting(target, ReadingVotes(12, 4, -1))
            assertNull(refreshed.totals)
            assertEquals(-1, refreshed.choice())
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun staleTokenCannotSubmitOrWrite() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val token: () -> String? = { null }
        val session = DesktopVoteSession(1, voteApi { request ->
            requests += request
            throw AssertionError("Unexpected request")
        }, temporary.newFolder(), token)

        assertFailsWith<IllegalStateException> { session.submit(VoteTarget(VoteKind.Post, 9), 1) }
        assertTrue(requests.isEmpty())
        assertTrue(temporary.root.walkTopDown().none { it.name == "1.json" })
    }

    @Test
    fun restoredVoteThatIsPermanentlyRejectedIsNotRetried() = runBlocking {
        val target = VoteTarget(VoteKind.Post, 9)
        val attempts = AtomicInteger()
        val api = voteApi {
            if (attempts.incrementAndGet() == 1) throw IOException("offline")
            "{}"
        }
        val directory = temporary.newFolder()
        assertNull(DesktopVoteSession(1, api, directory, { "token" }).submit(target, 1))

        val wait = CompletableDeferred<Long>()
        val restored = DesktopVoteSession(1, api, directory, { "token" }) { interval ->
            wait.complete(interval)
            awaitCancellation()
        }
        val observer = launch { restored.observe() }
        try {
            await { restored.rejected(target) }
            assertTrue(restored.rejected(target))
            assertFalse(restored.pending(target))
            assertNull(restored.totals(target))
            assertFalse(wait.isCompleted)
        } finally {
            observer.cancelAndJoin()
        }
        assertEquals(2, attempts.get())
    }

    @Test
    fun retryWaitIsUsedOnlyForPendingVotes() = runBlocking {
        val waits = CompletableDeferred<Long>()
        val empty = DesktopVoteSession(1, voteApi { throw AssertionError("Unexpected request") }, temporary.newFolder(), { "token" }) { interval ->
            waits.complete(interval)
            awaitCancellation()
        }
        val emptyObserver = launch { empty.observe() }
        try {
            empty.awaitRestored()
            assertFalse(waits.isCompleted)
        } finally {
            emptyObserver.cancelAndJoin()
        }

        val calls = AtomicInteger()
        val pendingWait = CompletableDeferred<Long>()
        val session = DesktopVoteSession(1, voteApi {
            calls.incrementAndGet()
            throw IOException("offline")
        }, temporary.newFolder(), { "token" }) { interval ->
            pendingWait.complete(interval)
            awaitCancellation()
        }
        assertNull(session.submit(VoteTarget(VoteKind.Post, 9), 1))
        val observer = launch { session.observe() }
        try {
            val interval = withTimeout(1_000) { pendingWait.await() }
            assertEquals(15_000L, interval)
            assertEquals(2, calls.get())
        } finally {
            observer.cancelAndJoin()
        }
    }

    private fun voteApi(reply: (Request) -> String) = me.yummydroid.app.data.YummyAnimeApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{\"response\":${reply(request)}}".toResponseBody()).build()
        }.build(),
    )

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) kotlinx.coroutines.yield()
    }
}
