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
