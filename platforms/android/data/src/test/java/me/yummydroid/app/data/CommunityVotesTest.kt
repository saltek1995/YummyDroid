package me.yummydroid.app.data

import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class CommunityVotesTest {
    private val directory = Files.createTempDirectory("community-votes").toFile()
    private val alice = UserProfile(1, "Alice", "")
    private val bob = UserProfile(2, "Bob", "")
    private val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("token-a", alice) }
    private val post = VoteTarget(VoteKind.Post, 9)
    private val comment = AnimeComment(
        id = 9, userId = 19, userName = "", avatarUrl = "", text = "hello",
        createdAtSeconds = 0, likes = 7, dislikes = 0, childrenCount = 0,
    )
    private var online = true
    private var status = 200
    private var response = """{"likes":8,"dislikes":1,"success":true,"vote":1}"""
    private var intercept: (Request) -> Unit = {}
    private val requests = CopyOnWriteArrayList<Request>()
    private val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        intercept(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .body("""{"response":$response}""".toResponseBody()).build()
    }.build())

    private fun repository() = YummyAnimeRepository(
        api = api, authStorage = auth, isNetworkAvailable = { online }, communityVoteDirectory = directory,
    )

    @AfterTest
    fun cleanUp() { directory.deleteRecursively() }

    @Test
    fun persistsOneAbsoluteChoicePerTargetIncludingRemovalAndReplaysEachSchemaOnce() = runBlocking {
        online = false
        val repo = repository()
        assertEquals(comment, repo.voteComment(1, comment, 1))
        repo.voteComment(1, comment, -1)
        repo.voteReading(1, 23, 9, 1)
        repo.voteReading(1, null, 9, 0)
        repo.voteBloggerVideo(1, 9, 1)
        val collection = ViewedCollection(
            AnimeCollectionSummary(9, "list", "", "", "", 0, 0, 0, 1, 0), viewerId = 1, vote = -1,
        )
        assertEquals(collection, repo.voteCollection(1, collection, -1))
        assertTrue(requests.isEmpty())
        assertFalse(directory.resolve("1.json").readText().contains("token-a"))
        val queue = repository().communityVotes
        queue.restore(1)
        assertEquals(5, queue.state.value.pending.size)
        assertEquals(-1, queue.state.value.pending[VoteTarget(VoteKind.Comment, 9)])
        assertEquals(0, queue.state.value.pending[VoteTarget(VoteKind.Collection, 9)])
        online = true
        listOf(async { queue.flush(1) }, async { queue.flush(1) }).awaitAll()
        assertTrue(queue.state.value.pending.isEmpty())
        assertTrue(queue.state.value.rejected.isEmpty())
        assertTrue(requests.all { it.header("Authorization") == "Bearer token-a" })
        assertEquals(
            listOf(
                """PUT /comments/9/vote {"action":-1}""",
                """PUT /reviews/9/vote {"action":1}""",
                "DELETE /posts/9/vote",
                """PUT /bloggers/videos/9/vote {"action":"1"}""",
                "DELETE /collection/9/vote",
            ),
            requests.map { request ->
                val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
                "${request.method} ${request.url.encodedPath} $body".trim()
            },
        )
    }

    @Test
    fun lostResponseRetriesAnAbsolutePutAndPublishesOnlyConfirmedCounts() = runBlocking {
        val repo = repository()
        val queue = repo.communityVotes
        intercept = { throw SocketTimeoutException() }
        assertNull(repo.voteReading(1, null, 9, 1))
        queue.flush(1)
        assertEquals(mapOf(post to 1), queue.state.value.pending)
        assertNull(queue.state.value.confirmation(post))
        intercept = {}
        queue.flush(1)
        assertEquals(1L, queue.state.value.profileId)
        assertEquals(ReadingVotes(8, 1, 1), queue.state.value.confirmation(post)?.result)
        assertEquals(true, queue.state.value.confirmation(post)?.replayed)
        assertEquals(listOf("PUT", "PUT", "PUT"), requests.map { it.method })
        assertTrue(queue.state.value.pending.isEmpty())
    }

    @Test
    fun newerTapsBeatBothALateDirectTimeoutAndALateReplayAcknowledgement() = runBlocking {
        val repo = repository()
        val queue = repo.communityVotes
        intercept = {
            runBlocking { repo.voteReading(1, null, 9, -1) }
            throw SocketTimeoutException()
        }
        assertNull(repo.voteReading(1, null, 9, 1))
        assertEquals(mapOf(post to -1), queue.state.value.pending)
        intercept = { runBlocking { repo.voteReading(1, null, 9, 0) } }
        queue.flush(1)
        assertEquals(mapOf(post to 0), queue.state.value.pending)
        intercept = {}
        queue.flush(1)
        assertEquals(listOf("PUT", "PUT", "DELETE"), requests.map { it.method })
        assertTrue(queue.state.value.pending.isEmpty())
    }

    @Test
    fun directSuccessConsumesOnlyTheMatchingQueuedChoiceAndPreservesTheOtherTargetsInOrder() = runBlocking {
        val repo = repository()
        val second = repository()
        intercept = {
            runBlocking {
                assertNull(repo.voteReading(1, null, 10, 1))
                assertNull(repo.voteReading(1, null, 9, 1))
                assertNull(second.voteReading(1, 23, 9, 1))
            }
        }

        assertEquals(ReadingVotes(8, 1, 1), repo.voteReading(1, null, 9, 1))

        val state = repo.communityVotes.state.value
        val remaining = listOf(VoteTarget(VoteKind.Post, 10), VoteTarget(VoteKind.Review, 9))
        assertEquals(remaining, state.pending.keys.toList())
        assertEquals(false, state.confirmation(post)?.replayed)
        intercept = {}
        val reopened = repository().communityVotes
        reopened.restore(1)
        assertEquals(remaining, reopened.state.value.pending.keys.toList())
        reopened.flush(1)
        assertEquals(
            listOf("/posts/9/vote", "/posts/10/vote", "/reviews/9/vote"),
            requests.map { it.url.encodedPath },
        )
    }

    @Test
    fun directSuccessRefreshesANewerChoiceQueuedByAnotherHandle() = runBlocking {
        val repo = repository()
        val second = repository()
        val queue = repo.communityVotes
        queue.restore(1)
        intercept = { runBlocking { assertNull(second.voteReading(1, null, 9, 0)) } }

        repo.voteReading(1, null, 9, 1)

        val state = queue.state.value
        assertEquals(ReadingVotes(8, 1, 1), state.confirmation(post)?.result)
        assertEquals(false, state.confirmation(post)?.replayed)
        assertEquals(mapOf(post to 0), state.pending)
        assertEquals(0, state.selection(post, -1))
        intercept = {}
        queue.flush(1)
        assertEquals(listOf("PUT", "DELETE"), requests.map { it.method })
        assertTrue(queue.state.value.pending.isEmpty())
    }

    @Test
    fun lateDirectSuccessCannotConsumeAnIdenticalChoiceFromAReplacementSession() = runBlocking {
        val repo = repository()
        intercept = {
            auth.saveSession("replacement", alice)
            runBlocking { assertNull(repo.voteReading(1, null, 9, 1)) }
        }

        assertFailsWith<IllegalStateException> { repo.voteReading(1, null, 9, 1) }

        assertNull(repo.communityVotes.state.value.confirmation(post))
        val reopened = repository().communityVotes
        reopened.restore(1)
        assertEquals(mapOf(post to 1), reopened.state.value.pending)
    }

    @Test
    fun damagedQueueDuringDirectSubmissionPreventsPublishingTheAcknowledgement() = runBlocking {
        val repo = repository()
        val file = directory.resolve("1.json")
        intercept = {
            runBlocking { assertNull(repo.voteReading(1, null, 9, 1)) }
            file.writeText("[")
        }

        assertFailsWith<IllegalArgumentException> { repo.voteReading(1, null, 9, 1) }

        assertEquals("[", file.readText())
        assertEquals(mapOf(post to 1), repo.communityVotes.state.value.pending)
        assertNull(repo.communityVotes.state.value.confirmation(post))
    }

    @Test
    fun resubmittingTheSameChoiceFromANewHandleKeepsItsPlaceWithoutRewritingTheQueue() = runBlocking {
        online = false
        val owner = repository()
        owner.voteReading(1, null, 9, 1)
        owner.voteReading(1, null, 10, -1)
        val file = directory.resolve("1.json")
        val stored = file.readText() + "\n"
        file.writeText(stored)
        val second = repository()
        online = true

        assertNull(second.voteReading(1, null, 9, 1))

        assertEquals(stored, file.readText())
        assertEquals(owner.communityVotes.state.value.pending, second.communityVotes.state.value.pending)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun duplicateChoiceDuringReplayDoesNotMoveTheNextVoteAheadOrSendTwice() = runBlocking {
        val owner = repository()
        val second = repository()
        online = false
        owner.voteReading(1, null, 9, 1)
        owner.voteReading(1, null, 10, -1)
        online = true
        intercept = {
            if (requests.size == 1) {
                runBlocking { assertNull(second.voteReading(1, null, 9, 1)) }
                assertEquals(listOf(post, VoteTarget(VoteKind.Post, 10)), second.communityVotes.state.value.pending.keys.toList())
            }
        }

        owner.communityVotes.flush(1)

        assertEquals(2, requests.size)
        assertTrue(owner.communityVotes.state.value.pending.isEmpty())
        second.communityVotes.restore(1)
        assertTrue(second.communityVotes.state.value.pending.isEmpty())
    }

    @Test
    fun replaySkipsAQueuedVoteReplacedWhileAnotherVoteIsBeingSent() = runBlocking {
        val repo = repository()
        val queue = repo.communityVotes
        online = false
        repo.voteReading(1, null, 9, 1)
        repo.voteReading(1, null, 10, -1)
        online = true
        intercept = { runBlocking { repo.voteReading(1, null, 10, 0) } }
        queue.flush(1)
        assertEquals(listOf("PUT"), requests.map { it.method })
        assertEquals(mapOf(VoteTarget(VoteKind.Post, 10) to 0), queue.state.value.pending)
        intercept = {}
        queue.flush(1)
        assertEquals(listOf("PUT", "DELETE"), requests.map { it.method })
        assertTrue(queue.state.value.pending.isEmpty())
    }

    @Test
    fun switchingAccountsStopsReplayAndIsolatesTheUnsentTailFromTheNextViewer() = runBlocking {
        val repo = repository()
        val queue = repo.communityVotes
        online = false
        repo.voteReading(1, null, 9, 1)
        repo.voteReading(1, null, 10, -1)
        online = true
        intercept = { auth.saveSession("token-b", bob) }
        queue.flush(1)
        queue.restore(2)
        assertEquals(CommunityVoteState(profileId = 2), queue.state.value)
        assertFailsWith<IllegalStateException> { repo.voteReading(1, null, 10, 1) }
        queue.flush(1)
        assertEquals(1, requests.size)
        online = false
        repo.voteReading(2, null, 9, -1)
        auth.saveSession("new-a", alice)
        queue.restore(1)
        assertEquals(mapOf(VoteTarget(VoteKind.Post, 10) to -1), queue.state.value.pending)
        online = true
        intercept = {}
        queue.flush(1)
        assertEquals(listOf("Bearer token-a", "Bearer new-a"), requests.map { it.header("Authorization") })
        auth.saveSession("token-b", bob)
        queue.restore(2)
        assertEquals(mapOf(post to -1), queue.state.value.pending)
    }

    @Test
    fun lateTimeoutCannotEnqueueForAReplacementSessionEvenWithTheSameProfileId() = runBlocking {
        val repo = repository()
        intercept = {
            auth.saveSession("replacement", alice)
            throw SocketTimeoutException()
        }
        assertFailsWith<IllegalStateException> { repo.voteReading(1, null, 9, 1) }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancellationNeverCreatesADeferredVoteAndCannotAcknowledgeAQueuedOne() = runBlocking {
        val repo = repository()
        intercept = { throw IOException(CancellationException("closed")) }
        assertFailsWith<CancellationException> { repo.voteReading(1, null, 9, 1) }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
        online = false
        repo.voteReading(1, null, 9, -1)
        online = true
        assertFailsWith<CancellationException> { repo.communityVotes.flush(1) }
        assertEquals(mapOf(post to -1), repo.communityVotes.state.value.pending)
    }

    @Test
    fun serverRefusalsAndCaptchaAreNeverQueuedAndRejectedReplayDoesNotBlockNextTarget() = runBlocking {
        val repo = repository()
        status = 403
        assertFailsWith<ApiHttpException> { repo.voteReading(1, null, 9, 1) }
        status = 420
        assertFailsWith<CaptchaRequiredException> { repo.voteReading(1, null, 9, 1) }
        status = 200
        response = """{"likes":1,"dislikes":0,"success":false}"""
        assertFailsWith<IllegalStateException> { repo.voteComment(1, comment, 1) }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
        online = false
        repo.voteReading(1, null, 9, 1)
        repo.voteReading(1, null, 10, 1)
        online = true
        intercept = { response = if (it.url.encodedPath == "/posts/9/vote") "{}" else """{"likes":4,"dislikes":0}""" }
        repo.communityVotes.flush(1)
        assertEquals(setOf(post), repo.communityVotes.state.value.rejected)
        assertTrue(repo.communityVotes.state.value.pending.isEmpty())
        repo.communityVotes.flush(1)
        assertEquals(5, requests.size)
    }

    @Test
    fun damagedQueueIsNotOverwritten() = runBlocking {
        val file = directory.resolve("1.json")
        file.writeText("[")
        val repo = repository()
        assertFailsWith<IllegalArgumentException> { repo.voteReading(1, null, 9, 1) }
        assertEquals("[", file.readText())
        assertTrue(requests.isEmpty())
    }
}
