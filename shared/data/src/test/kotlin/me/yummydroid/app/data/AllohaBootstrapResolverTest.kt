package me.yummydroid.app.data

import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class AllohaBootstrapResolverTest {
    private val source = "https://player.test/embed"
    private val site = "https://site.test/"
    private val document = """
        <meta name="viewporti" content="seed"><script src="/build/app.test.js"></script>
        <script>
            const userParam = {token:'fixture', domain:'site.test'};
            const movie = {type:'movie'};
            const fileList = JSON.parse('{"active":{"id":"1"}}');
        </script>
    """

    @Test fun unsupportedRequestsStayLocalAndMissingBrowserLanguageClosesThePage() {
        val browser = Browser()
        val failure = browser.resolveFailure { page ->
            val unrelated = page.intercept(PageRequest("https://other.test/script.js", "GET", emptyMap()))
            assertTrue(requireNotNull(unrelated).body.isEmpty())
            for (method in listOf("POST", "HEAD", "GET")) {
                val response = page.intercept(PageRequest(source, method, emptyMap()))
                assertTrue(requireNotNull(response).body.isEmpty())
            }
        }
        assertIs<UnsupportedAllohaBootstrap>(failure)
        assertTrue(browser.requests.isEmpty())
    }

    @Test fun browserLoadFailureClosesThePageWithoutFetchingTheDocument() {
        val browser = Browser(loadFailure = IOException("Page unavailable"))
        val failure = browser.resolveFailure {}
        assertEquals("Page unavailable", assertIs<IOException>(failure).message)
        assertTrue(browser.requests.isEmpty())
    }

    @Test fun failedDocumentFetchPreservesHttpStatusAndClosesThePage() {
        val browser = Browser()
        val failure = browser.resolveFailure { it.loadDocument() }
        assertEquals(429, assertIs<PlaybackHttpException>(failure).statusCode)
        val request = browser.requests.single()
        assertEquals(source, request.url.toString())
        assertEquals("en-GB,en;q=0.9", request.header("Accept-Language"))
        assertEquals("cross-site", request.header("Sec-Fetch-Site"))
        assertNull(request.header("Host"))
    }

    @Test fun documentFetchReturnsTheIsolatedPageAndPropagatesBrowserFailure() {
        val browser = Browser(document)
        val failure = browser.resolveFailure { page ->
            val response = page.loadDocument()
            assertEquals("text/html", response.mimeType)
            assertEquals("no-store", response.headers["Cache-Control"])
            assertTrue("window.__yummyBootstrap=" in response.body.decodeToString())
            page.failed(IOException("Page closed"))
        }
        assertEquals("Page closed", assertIs<IOException>(failure).message)
        assertEquals(1, browser.requests.size)
    }

    @Test fun unknownProgramReceivesThePageCookieButCannotVerifyTheSession() {
        val browser = Browser(document)
        val events = mutableMapOf<String, String>()
        val diagnostics = AllohaBootstrapDiagnostics { name, value -> events[name] = value }
        val failure = browser.resolveFailure(diagnostics) { page ->
            val html = page.loadDocument().body.decodeToString()
            val config = html.substringAfter("window.__yummyBootstrap=").substringBefore(";</script>")
            val url = VIDEO_RESOLVER_JSON.parseToJsonElement(config).jsonObject.getValue("guardVerificationUrl")
            val verification = page.intercept(PageRequest(url.jsonPrimitive.content, "GET", emptyMap()))
            assertTrue(requireNotNull(verification).body.isEmpty())
        }
        assertIs<UnsupportedAllohaBootstrap>(failure)
        assertEquals(document, events["providerHtml"])
        assertEquals(browser.program, events["providerProgram"])
        assertEquals(listOf(source, "https://player.test/build/app.test.js"), browser.requests.map { it.url.toString() })
        val script = browser.requests.last()
        assertEquals("fixture=1", script.header("Cookie"))
        assertEquals(source, script.header("Referer"))
        assertEquals("script", script.header("Sec-Fetch-Dest"))
        assertEquals("same-origin", script.header("Sec-Fetch-Site"))
    }

    @Test fun metadataPostIsBlockedUntilTheProgramHasBeenVerified() {
        val browser = Browser(document)
        val failure = browser.resolveFailure { page ->
            page.loadDocument()
            val response = page.intercept(PageRequest("https://player.test/bnsi/metadata", "POST", emptyMap()))
            assertTrue(requireNotNull(response).body.isEmpty())
        }
        assertIs<UnsupportedAllohaBootstrap>(failure)
        assertEquals(source, browser.requests.single().url.toString())
    }

    @Test fun onlyProviderMetadataErrorsReachTheRequestPolicy() {
        val events = mutableMapOf<String, String>()
        val diagnostics = AllohaBootstrapDiagnostics { name, value -> events[name] = value }
        val statuses = mutableListOf<Int>()
        val blocked = IOException("Request paused")
        val policy = ResponsePolicy { status ->
            statuses.add(status)
            if (status == 429) throw blocked
        }
        val failure = Browser().resolveFailure(diagnostics + policy) { page ->
            page.networkError(source, -2, "Unreachable")
            page.tlsError(source, 3)
            page.httpError("https://other.test/bnsi/metadata", 403)
            page.httpError("https://player.test/icon", 404)
            page.httpError("https://player.test/bnsi/metadata", 429)
        }
        assertEquals(blocked.message, assertIs<IOException>(failure).message)
        assertEquals(listOf(429), statuses)
        fun event(name: String) = VIDEO_RESOLVER_JSON.parseToJsonElement(events.getValue(name)).jsonObject
        assertEquals("Unreachable", event("browserNetworkError").getValue("description").jsonPrimitive.content)
        assertEquals("3", event("browserTlsError").getValue("code").jsonPrimitive.content)
        assertEquals("429", event("browserHttpError").getValue("status").jsonPrimitive.content)
    }

    @Test fun bridgeIgnoresUnrelatedMessagesAndReportsTheMetadataStatus() {
        val events = mutableListOf<String>()
        val diagnostics = AllohaBootstrapDiagnostics { name, _ -> events.add(name) }
        val statuses = mutableListOf<Int>()
        val failure = Browser().resolveFailure(diagnostics + ResponsePolicy { statuses.add(it) }) { page ->
            page.message("trace", listOf("invalid"))
            page.message("failed", listOf("""{"nonce":"other","status":401}"""))
            page.message("trace", listOf("""{"nonce":"${page.nonce}"}"""))
            page.message("failed", listOf("""{"nonce":"${page.nonce}","status":403}"""))
        }
        assertEquals(403, assertIs<PlaybackHttpException>(failure).statusCode)
        assertEquals(listOf(403), statuses)
        assertEquals(listOf("metadataRequest", "bootstrapFailure"), events)
    }

    @Test fun failureWithoutStatusLimitsTheReportedStage() {
        val stage = "x".repeat(50)
        val failure = Browser().resolveFailure { page ->
            page.message("failed", listOf("""{"nonce":"${page.nonce}","stage":"$stage"}"""))
        }
        assertEquals("Alloha bootstrap failed at ${stage.take(40)}", assertIs<IOException>(failure).message)
    }

    @Test fun requestPolicyFailureTakesPrecedenceOverTheReportedStatus() {
        val blocked = IOException("Request paused")
        val failure = Browser().resolveFailure(ResponsePolicy { throw blocked }) { page ->
            page.message("failed", listOf("""{"nonce":"${page.nonce}","status":429}"""))
        }
        assertEquals(blocked.message, assertIs<IOException>(failure).message)
    }

    @Test fun readyWithoutPlaybackMetadataDoesNotOpenAStream() {
        val failure = Browser(document).resolveFailure { page ->
            page.loadDocument()
            page.message("ready", listOf("""{"nonce":"${page.nonce}","metadata":{"hlsSource":[]}}"""))
        }
        assertEquals("Alloha bootstrap returned no stream", assertIs<IOException>(failure).message)
    }

    @Test fun malformedMetadataStopsTheSessionBeforeReady() {
        val failure = Browser(document).resolveFailure { page ->
            page.loadDocument()
            page.message("metadata", listOf("""{"nonce":"${page.nonce}","body":"[]"}"""))
        }
        assertIs<IllegalArgumentException>(failure)
    }

    @Test fun evenCompletePlaybackMetadataCannotStartAnUnverifiedSession() {
        val browser = Browser(document)
        val events = mutableMapOf<String, String>()
        val diagnostics = AllohaBootstrapDiagnostics { name, value -> events[name] = value }
        val metadata = """{"hlsSource":[{"audioId":"active","quality":{"720":"https://media.test/episode.m3u8"}}]}"""
        val failure = browser.resolveFailure(diagnostics) { page ->
            page.loadDocument()
            page.message("metadata", listOf("""{"nonce":"${page.nonce}","body":${JsonPrimitive(metadata)}}"""))
            page.message("ready", listOf("""{
                "nonce":"${page.nonce}","languages":["en-GB"],
                "metadata":{"pnr":"wss://control.test/channel","pnk":"fixture"},
                "environment":{},"statType":"mgpo","statInfo":{},"pageEpochMs":1000
            }"""))
        }
        assertIs<IllegalArgumentException>(failure)
        assertEquals(metadata, events["metadataResponse"])
        assertTrue("bootstrapReady" in events)
        assertTrue("https://control.test/channel?sid=fixture&v=2.1" in browser.cookieLookups)
        assertEquals(source, browser.requests.single().url.toString())
    }

    private val PageConfig.nonce get() = html.substringAfter("nonce:\"").substringBefore('"')

    private fun PageConfig.loadDocument(): PageResponse {
        message("environment", listOf("""{"nonce":"$nonce","languages":["en-GB"]}"""))
        return requireNotNull(intercept(PageRequest(source, "GET", mapOf("Host" to "ignored.test"))))
    }

    private class ResponsePolicy(private val handle: (Int) -> Unit) : HttpRequestPolicy() {
        override fun beforeRequest() = Unit
        override fun onResponse(statusCode: Int) = handle(statusCode)
    }

    private inner class Browser(
        private val document: String? = null,
        private val loadFailure: IOException? = null,
    ) : PlaybackBrowserHost, PlaybackPage {
        override val dispatcher = Dispatchers.Default.limitedParallelism(1)
        override val userAgent = "Test browser"
        override val version = "130"
        private val loaded = CompletableDeferred<PageConfig>()
        private var closed = false
        private val cookies = mutableMapOf<String, String>()
        val cookieLookups = mutableListOf<String>()
        val program = "/* Unrecognized program */"
        val requests = mutableListOf<Request>()

        override fun newPage() = this
        override fun load(config: PageConfig) {
            loaded.complete(config)
            loadFailure?.let { throw it }
        }
        override fun cookie(url: String): String? {
            cookieLookups.add(url)
            return url.urlOrigin()?.let(cookies::get)
        }
        override suspend fun setCookie(url: String, value: String) { cookies[requireNotNull(url.urlOrigin())] = value }
        override fun evaluate(script: String) = Unit
        override fun close() { closed = true }

        fun resolveFailure(
            context: CoroutineContext = EmptyCoroutineContext,
            interact: (PageConfig) -> Unit,
        ): Throwable = runBlocking {
            withTimeout(5_000) {
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    requests.add(chain.request())
                    val isDocument = chain.request().url.toString() == source
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(if (document == null) 429 else 200).message("Fixture")
                        .apply { if (isDocument && document != null) header("Set-Cookie", "fixture=1") }
                        .body((if (isDocument) document.orEmpty() else program).toResponseBody()).build()
                }.build()
                val resolver = ClientStreamResolver(client)
                val inspector = PlayerMetadataInspector(resolver.subtitleMetadataParser, resolver.playbackRequestHeaders) { site }
                val bootstrap = AllohaBootstrapResolver(this@Browser, client, inspector)
                val result = async(context) { runCatching { bootstrap.resolve(source, site, PreferredQuality.P720) } }
                val config = loaded.await()
                interact(config)
                val failure = checkNotNull(result.await().exceptionOrNull())
                assertTrue(closed)
                assertTrue(requireNotNull(config.intercept(PageRequest(source, "GET", emptyMap()))).body.isEmpty())
                failure
            }
        }
    }
}
