package me.yummydroid.app.data

import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class VoteConfirmationTest {
    private val post = VoteTarget(VoteKind.Post, 11)

    @Test
    fun aConfirmationOutlivesTheRowButNotAFresherServerSnapshot() {
        val old = ReadingVotes(7, 0)
        val accepted = ReadingVotes(8, 0, 1)
        val state = CommunityVoteState(42).confirmed(post, accepted, replayed = true)
        val fresh = ReadingVotes(12, 1, -1)

        assertEquals(accepted, state.confirmation(post, old.voteRevision)?.result)
        assertEquals(1, state.selection(post, old.vote, old.voteRevision))
        assertNull(state.confirmation(post, fresh.voteRevision))
        assertEquals(-1, state.selection(post, fresh.vote, fresh.voteRevision))
        assertNull(state.confirmation(VoteTarget(VoteKind.Comment, post.id)))
        assertFalse("voteRevision" in AppJson.encodeToString(fresh))
    }

    @Test
    fun pendingAndRejectedChangesKeepTheLastConfirmedTotalsUntilTheViewerChanges() = runBlocking {
        var online = true
        var response = """{"response":{"likes":8,"dislikes":1}}"""
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            if (!online) throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build())
        val directory = Files.createTempDirectory("shared-vote-confirmations").toFile()
        try {
            val queue = CommunityVotes(api, directory, token = { "test-$it" })
            queue.restore(42)
            val confirmed = ReadingVotes(8, 1, 1)
            assertEquals(confirmed, queue.submit(42, post, 1))
            online = false
            assertNull(queue.submit(42, post, -1))
            assertEquals(-1, queue.state.value.selection(post, 0))
            assertEquals(confirmed, queue.state.value.confirmation(post)?.result)
            online = true
            response = """{"response":{"success":false}}"""
            queue.flush(42)
            assertTrue(post in queue.state.value.rejected)
            assertEquals(1, queue.state.value.selection(post, 0))
            assertEquals(confirmed, queue.state.value.confirmation(post)?.result)
            queue.restore(7)
            assertNull(queue.state.value.confirmation(post))
            assertEquals(0, queue.state.value.selection(post, 0))
        } finally {
            directory.deleteRecursively()
        }
    }
}
