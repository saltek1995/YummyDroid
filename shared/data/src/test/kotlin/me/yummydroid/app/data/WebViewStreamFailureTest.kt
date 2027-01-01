package me.yummydroid.app.data

import java.io.IOException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.WebViewStreamResolverTest.DiscoveryBrowser
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class WebViewStreamFailureTest {
    private val source = "https://site.test/embed/1"
    private val runtimePage = "https://alloha.example/embed/1"
    private val manifest = PageRequest("https://alloha.example/player/master.m3u8", "GET", emptyMap())

    // Coroutine stack-trace recovery may wrap an IOException in another copy of that exception.
    private fun Throwable.rootCause(): Throwable = generateSequence(this) { it.cause }.last()

    @Test
    fun synchronousLoadFailureClosesTheBrowserAndPropagatesTheCause() = runBlocking {
        val failure = IOException("Page load failed")
        val browser = DiscoveryBrowser(loadFailure = failure)

        assertSame(failure, assertFailsWith<IOException> { browser.resolve(source) }.rootCause())
        assertTrue(browser.closed.isCompleted)
    }

    @Test
    fun pageFailureStopsInterceptionAndIgnoresLaterFailures() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val result = async { assertFailsWith<IOException> { browser.resolve(source) } }
            val config = browser.loaded.await()
            val first = IOException("Browser closed")

            config.failed(first)
            config.failed(IOException("Late callback"))
            assertSame(first, result.await().rootCause())
            assertTrue(browser.closed.isCompleted)
            assertEquals("text/plain", config.intercept(manifest)?.mimeType)
        }
    }

    @Test
    fun interceptedRefusalStopsBothPlaybackAndDownloadDiscovery() = runBlocking {
        withTimeout(5_000) {
            val download = DownloadSourceRequestPolicy(restrict = { code, _ -> DownloadSourceCoolingDown(1_000L, code) })
            for (policy in listOf(PlaybackResolveRequestPolicy(), download)) {
                val browser = respondingBrowser(429)
                val result = async(policy) { assertFailsWith<IOException> { browser.resolve(source) } }
                val response = browser.loaded.await().intercept(manifest)

                assertEquals("text/plain", response?.mimeType)
                assertTrue(response?.body?.isEmpty() == true)
                assertSame(assertFailsWith<IOException> { policy.beforeRequest() }, result.await().rootCause())
                assertTrue(browser.closed.isCompleted)
            }
        }
    }

    @Test
    fun unsupportedRedirectBecomesAResolutionErrorOnTheCallingCoroutine() = runBlocking {
        withTimeout(5_000) {
            val browser = respondingBrowser(302)
            val result = async { assertFailsWith<IOException> { browser.resolve(source) } }
            val response = browser.loaded.await().intercept(manifest)

            assertTrue(response?.body?.isEmpty() == true)
            val failure = result.await()
            assertEquals("Could not read player response", failure.message)
            assertEquals("Player returned unsupported HTTP 302", failure.rootCause().message)
            assertTrue(browser.closed.isCompleted)
        }
    }

    private fun respondingBrowser(code: Int) = DiscoveryBrowser { request ->
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("Fixture").body("".toResponseBody()).build()
    }

    @Test
    fun timeoutWithoutMediaIdentifiesTheFailedDiscoveryStage() = runBlocking {
        val generic = expireDiscovery(source) { _, _ -> }
        assertTrue(generic.message.orEmpty().contains(source))
        val runtime = expireDiscovery(runtimePage) { _, _ -> }
        assertTrue(runtime.message.orEmpty().startsWith("Alloha: no stream"))
    }

    @Test
    fun runtimeMediaWithoutAReadySessionDoesNotEscapeAtTheDeadline() = runBlocking {
        val failure = expireDiscovery(runtimePage) { config, _ ->
            config.message("captureResponse", listOf(manifest.url, "application/x-mpegURL", "#EXTM3U"))
        }
        assertTrue(failure.message.orEmpty().contains("session initialization did not complete"))
    }

    @Test
    fun missingFinalHandoffDoesNotReturnAProvisionalSession() = runBlocking {
        val failure = expireDiscovery(runtimePage) { config, browser ->
            val nonce = requireNotNull(config.documentScript).substringAfter("__yummyCaptureNonce = \"").substringBefore('"')
            val body = """{"currentSource":{"quality":{"720":"https://cdn.test/selected.m3u8"}}}"""
            config.message("captureResponse", listOf(runtimePage, "application/json", body))
            config.message("captureSession", listOf(readySession(runtimePage, nonce)))
            browser.handoff.await()
        }
        assertTrue(failure.message.orEmpty().contains("final session capture did not complete"))
        assertTrue(failure.message.orEmpty().contains("handoffPending=true"))
    }

    private suspend fun expireDiscovery(
        page: String,
        prepare: suspend (PageConfig, DiscoveryBrowser) -> Unit,
    ): IOException = withTimeout(5_000) {
        val scheduler = BrowserScheduler()
        scheduler.asCoroutineDispatcher().use { dispatcher ->
            val browser = DiscoveryBrowser(dispatcher)
            val result = async { assertFailsWith<IOException> { browser.resolve(page) } }
            prepare(browser.loaded.await(), browser)
            scheduler.execute(scheduler.deadline.await())
            result.await().also { assertTrue(browser.closed.isCompleted) }
        }
    }

    // Let the test fire the browser deadline after preceding callbacks have run on its queue.
    private class BrowserScheduler : ScheduledThreadPoolExecutor(1) {
        val deadline = CompletableDeferred<Runnable>()

        init {
            executeExistingDelayedTasksAfterShutdownPolicy = false
        }

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            val future = super.schedule(command, delay, unit)
            if (unit.toMillis(delay) == STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS) {
                deadline.complete(Runnable { if (future.cancel(false)) command.run() })
            }
            return future
        }
    }
}

internal fun readySession(page: String, nonce: String) = """{
    "pageUrl":"$page","captureNonce":"$nonce","providerReadiness":{"contentOnly":true},
    "socketUrl":"wss://socket.test/channel?sid=one&v=2.1","startTemplate":"{\"type\":\"playback_start\"}",
    "telemetry":{"token":"t","domain":"site.test","fileId":"file","pageEpochMs":1,"statInfo":{},
        "envelope":{"token":"t","domain":"site.test","clientSessionId":"s","clientRequestId":"r","env":{}}}
}"""
