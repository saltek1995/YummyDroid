package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ProfileNotificationDeletionTest {
    private val auth = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("first", UserProfile(42, "user", ""))
    }
    private val requests = mutableListOf<Request>()

    private fun repository(reply: (Int) -> Pair<Int, Boolean>): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, accepted) = reply(requests.size)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body("""{"response":$accepted}""".toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
    }

    @Test
    fun httpSuccessWithFalseIsRetainedAndOnlyPerIdDeletesAreSent() = runBlocking {
        val repository = repository { index ->
            when (index) {
                2 -> 200 to false
                3 -> 404 to false
                else -> 200 to true
            }
        }
        val result = repository.deleteSelectedProfileNotifications(42, linkedSetOf(8L, 3L, -1L, 0L, 6L, 9L))
        assertEquals(setOf(8L, 9L), result.deletedIds)
        assertNull(result.failure)
        assertEquals(listOf(8, 3, 6, 9).map { "/profile/notifications/$it" }, requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "DELETE" && it.header("Authorization") == "Bearer first" })
    }

    @Test
    fun captchaStopsFurtherRequestsAndDoesNotLoseEarlierSuccess() = runBlocking {
        val repository = repository { index -> if (index == 2) 420 to false else 200 to true }
        val result = repository.deleteSelectedProfileNotifications(42, linkedSetOf(1L, 2L, 3L))
        assertIs<CaptchaRequiredException>(result.failure)
        assertEquals(setOf(1L), result.deletedIds)
        assertEquals(2, requests.size)
    }

    @Test
    fun changedAccountReceivesNoPendingDeletes() = runBlocking {
        val repository = repository {
            auth.saveSession("second", UserProfile(55, "other", ""))
            200 to true
        }
        assertTrue(repository.deleteSelectedProfileNotifications(55, setOf(1L)).deletedIds.isEmpty())
        val result = repository.deleteSelectedProfileNotifications(42, linkedSetOf(2L, 3L))
        assertEquals(setOf(2L), result.deletedIds)
        assertEquals("Bearer first", requests.single().header("Authorization"))
        assertEquals("/profile/notifications/2", requests.single().url.encodedPath)
    }
}
