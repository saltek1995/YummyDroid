package me.yummydroid.app.data

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class NotificationRequestCancellationTest {
    @Test
    fun leavingDuringUnreadCountDoesNotReturnThePageWithAnUnknownCounter() = runBlocking {
        val paths = cancelSecondRequest("[]") { api ->
            api.viewerNotificationPage(1, "viewer", 0, 10)
        }
        assertEquals(listOf("/profile/notifications", "/profile"), paths)
    }

    @Test
    fun cancellingBatchDeletionClosesTheCurrentRequestAndLeavesLaterRowsAlone() = runBlocking {
        val paths = cancelSecondRequest("true") { api ->
            api.deleteNotificationSelection("viewer", linkedSetOf(5L, 7L, 11L))
        }
        assertEquals(listOf("/profile/notifications/5", "/profile/notifications/7"), paths)
    }

    private suspend fun cancelSecondRequest(
        firstResponse: String,
        operation: suspend (YummyAnimeApi) -> Unit,
    ): List<String> = coroutineScope {
        val paths = CopyOnWriteArrayList<String>()
        val started = CompletableDeferred<Call>()
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            })
            .addInterceptor { chain ->
                paths += chain.request().url.encodedPath
                if (paths.size == 2) {
                    started.complete(chain.call())
                    check(cancelled.await(5, TimeUnit.SECONDS)) { "In-flight request did not close" }
                    throw IOException("Request closed")
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("""{"response":$firstResponse}""".toResponseBody()).build()
            }.build()
        var returned = false
        val request = async {
            operation(YummyAnimeApi(client))
            returned = true
        }
        val call = withTimeout(5_000) { started.await() }
        request.cancel()
        withTimeout(5_000) { request.join() }
        assertTrue(call.isCanceled())
        assertFalse(returned)
        paths.toList()
    }
}
