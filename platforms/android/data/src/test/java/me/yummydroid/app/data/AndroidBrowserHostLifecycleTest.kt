package me.yummydroid.app.data

import android.app.Application
import android.graphics.Rect
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Looper
import android.util.Log
import android.webkit.BrowserNetworkFailure
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.tls.HeldCertificate
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
// Keep the JVM's providers for the other data tests. Robolectric's bundled Conscrypt
// cannot verify the JDK's provider jars after it is installed process-wide.
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(
    manifest = Config.NONE, application = Application::class, sdk = [35],
    shadows = [AndroidBrowserHostLifecycleTest.Features::class, AndroidBrowserHostLifecycleTest.Scripts::class],
)
class AndroidBrowserHostLifecycleTest {
    private val app = RuntimeEnvironment.getApplication()
    private val host = AndroidPlaybackBrowserHost(app)
    private val main = shadowOf(Looper.getMainLooper())
    private val origin = "https://player.test"
    private val url = "$origin/episode"
    private val failures = mutableListOf<Throwable>()
    private val document = PageConfig(
        baseUrl = url, html = "<p>offline</p>", userAgent = "OfflineFixture/1",
        loadImages = false, intercept = { null }, failed = { failures += it },
    )

    @AfterTest
    fun resetBrowserFeatures() {
        Features.documentStart = false
    }

    @Test
    fun localPageUsesThePlayerPolicyAndKeepsGuestCookiesOnTheirOwnHost() = runBlocking {
        host.newPage().use { page ->
            val view = page.view
            // Robolectric's WebView provider ignores setFrame. Observe the actual layout request instead.
            var viewport: Rect? = null
            view.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                viewport = Rect(left, top, right, bottom)
            }
            page.load(document)
            val loaded = shadowOf(view).lastLoadDataWithBaseURL
            assertEquals(url, loaded.baseUrl)
            assertEquals(document.html, loaded.data)
            assertEquals(app.packageName, page.applicationId)
            assertEquals(document.userAgent, page.userAgent)
            assertEquals(1280 to 720, view.measuredWidth to view.measuredHeight)
            assertEquals(Rect(0, 0, 1280, 720), viewport)
            assertFalse(view.settings.allowFileAccess)
            assertFalse(view.settings.allowContentAccess)
            assertTrue(view.settings.supportMultipleWindows())
            assertTrue(view.settings.blockNetworkImage)
            assertFalse(view.settings.loadsImagesAutomatically)
            page.setCookie(url, "session=guest; Path=/")
            assertEquals("session=guest", page.cookie(url))
            assertNull(page.cookie("https://other.test/episode"))
            host.logTiming("OfflinePage loaded document")
            val entry = ShadowLog.getLogsForTag("OfflinePage").single()
            assertEquals(Log.INFO, entry.type)
            assertEquals("loaded document", entry.msg)
        }
    }

    @Test
    fun playerFramesRejectTopLevelNavigationAndPreserveInterceptedRequestAndResponseDetails() {
        val requests = mutableListOf<PageRequest>()
        val body = byteArrayOf(0, 27, -1)
        val headers = mapOf("Content-Range" to "bytes 0-2/12")
        val response = PageResponse("video/mp4", "binary", 206, "Partial Content", headers, body)
        host.newPage().use { page ->
            page.load(document.copy(intercept = {
                requests += it
                if (it.url == url) response else null
            }))
            val view = page.view
            val client = shadowOf(view).webViewClient
            assertTrue(client.shouldOverrideUrlLoading(view, request(mainFrame = true)))
            assertTrue(client.shouldOverrideUrlLoading(view, request("file:///private/movie")))
            assertFalse(client.shouldOverrideUrlLoading(view, request()))
            val result = assertNotNull(client.shouldInterceptRequest(view, request()))
            assertEquals(PageRequest(url, "GET", mapOf("Range" to "bytes=0-2")), requests.single())
            assertEquals(response.mimeType, result.mimeType)
            assertEquals(response.encoding, result.encoding)
            assertEquals(206, result.statusCode)
            assertEquals(response.reason, result.reasonPhrase)
            assertEquals(headers, result.responseHeaders)
            assertContentEquals(body, result.data.readBytes())
            assertNull(client.shouldInterceptRequest(view, request("$origin/other")))
            assertTrue(failures.isEmpty())
        }
    }

    @Test
    fun invalidResponsesAndInterceptorExceptionsFailOnTheMainQueueWithAnEmptyBody() {
        val failure = IOException("offline")
        host.newPage().use { page ->
            page.load(document.copy(intercept = {
                if (it.url == url) throw failure
                PageResponse("text/plain", "UTF-8", 302, "Found", emptyMap(), "unsafe".toByteArray())
            }))
            val view = page.view
            val client = shadowOf(view).webViewClient
            for (resource in listOf(url, "$origin/redirect")) {
                val response = assertNotNull(client.shouldInterceptRequest(view, request(resource)))
                assertEquals("text/plain", response.mimeType)
                assertEquals(-1, response.data.read())
            }
            assertTrue(failures.isEmpty())
            main.idle()
            assertEquals(2, failures.size)
            assertSame(failure, failures.first())
            assertIs<IllegalArgumentException>(failures.last())
        }
    }

    @Test
    fun cancellingOwnerDropsPendingFailuresAndPreventsReloadOrFurtherInterception() = runBlocking {
        val page = host.newPage()
        val view = page.view
        val browser = shadowOf(view)
        var intercepted = 0
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            page.use {
                it.load(document.copy(intercept = {
                    intercepted++
                    throw IOException("cancelled request")
                }))
                it.evaluate("before()")
                awaitCancellation()
            }
        }
        val client = browser.webViewClient
        assertEquals(-1, assertNotNull(client.shouldInterceptRequest(view, request())).data.read())
        owner.cancelAndJoin()
        main.idle()
        assertTrue(owner.isCancelled)
        page.evaluate("after()")
        page.close()
        assertEquals("before()", browser.lastEvaluatedJavascript)
        assertTrue(browser.wasDestroyCalled())
        assertFailsWith<IllegalStateException> { page.load(document) }
        assertEquals(-1, assertNotNull(client.shouldInterceptRequest(view, request())).data.read())
        assertEquals(1, intercepted)
        assertTrue(client.onRenderProcessGone(view, null))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun rendererLossReportsOneFailureAndStopsScriptsEvenBeforeClose() {
        host.newPage().use { page ->
            page.load(document)
            val browser = shadowOf(page.view)
            page.evaluate("first()")
            assertTrue(browser.webViewClient.onRenderProcessGone(page.view, null))
            assertEquals("Player browser renderer stopped", assertIs<IOException>(failures.single()).message)
            page.evaluate("second()")
            assertEquals("first()", browser.lastEvaluatedJavascript)
            page.close()
            assertTrue(browser.wasDestroyCalled())
        }
    }

    @Test
    fun httpAndCertificateErrorsRetainTheResourceUrlAndClosedPagesStillRejectTls() {
        val failures = mutableListOf<Triple<String, Int, String>>()
        val timeout = BrowserNetworkFailure()
        val http = mutableListOf<Pair<String, Int>>()
        val tls = mutableListOf<Pair<String, Int>>()
        val certificate = HeldCertificate.Builder().commonName("player.test").build().certificate
        val error = SslError(SslError.SSL_UNTRUSTED, SslCertificate(certificate), url)
        val response = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
        host.newPage().use { page ->
            page.load(document.copy(
                httpError = { resource, status -> http += resource to status },
                networkError = { resource, code, message -> failures += Triple(resource, code, message) },
                tlsError = { resource, code -> tls += resource to code },
            ))
            val view = page.view
            val client = shadowOf(view).webViewClient
            client.onReceivedError(view, request(), null)
            client.onReceivedError(view, null, timeout)
            assertTrue(failures.isEmpty())
            client.onReceivedHttpError(view, null, response)
            client.onReceivedHttpError(view, request(), null)
            assertTrue(http.isEmpty())
            repeat(2) {
                val handler = Shadow.newInstanceOf(SslErrorHandler::class.java)
                client.onReceivedError(view, request(), timeout)
                client.onReceivedHttpError(view, request(), response)
                client.onReceivedSslError(view, handler, error)
                assertTrue(shadowOf(handler).wasCancelCalled())
                assertFalse(shadowOf(handler).wasProceedCalled())
                page.close()
            }
            assertEquals(listOf(Triple(url, timeout.errorCode, "Timed out")), failures)
            assertEquals(listOf(url to 403), http)
            assertEquals(listOf(url to SslError.SSL_UNTRUSTED), tls)
        }
    }

    @Test
    fun eachBridgeExposesOnlyItsOwnAnnotatedMethodsAndForwardsNullableArguments() {
        val bridges = listOf(
            mapOf("failed" to listOf(null)),
            mapOf(
                "captureResponse" to listOf(url, "application/json", "{}"),
                "handoffSession" to listOf("guest"), "captureSession" to listOf(null),
            ),
            mapOf(
                "environment" to listOf("offline"), "metadata" to listOf("{}"),
                "ready" to listOf(null), "trace" to listOf("loading"), "failed" to listOf("offline"),
            ),
        )
        for (calls in bridges) {
            val messages = mutableListOf<Pair<String, List<String?>>>()
            host.newPage().use { page ->
                page.load(document.copy(
                    bridgeName = "Probe", bridgeMethods = calls.keys,
                    message = { name, args -> messages += name to args },
                ))
                val browser = shadowOf(page.view)
                val bridge = assertNotNull(browser.getJavascriptInterface("Probe"))
                val exposed = bridge.javaClass.methods.filter {
                    it.isAnnotationPresent(JavascriptInterface::class.java)
                }.associateBy { it.name }
                assertEquals(calls.keys, exposed.keys)
                for ((name, args) in calls) exposed.getValue(name).invoke(bridge, *args.toTypedArray())
                assertEquals(calls.toList(), messages)
                page.close()
                assertNull(browser.getJavascriptInterface("Probe"))
            }
        }
    }

    @Test
    fun unavailableDocumentStartSupportRejectsDiscoveryBeforeLoadingAnything() {
        host.newPage().use { page ->
            assertFalse(page.supportsDocumentStartScript)
            assertFailsWith<IOException> {
                page.load(document.copy(documentScript = "probe()", scriptOrigin = origin))
            }
            assertNull(shadowOf(page.view).lastLoadDataWithBaseURL)
        }
    }

    @Test
    fun discoveryRegistersOnlyTheRequestedOriginAndRemovesItsScriptExactlyOnce() {
        Features.documentStart = true
        host.newPage().use { page ->
            assertTrue(page.supportsDocumentStartScript)
            page.load(document.copy(documentScript = "probe()", scriptOrigin = origin))
            val registration = assertIs<Registration>(page.view.tag)
            assertEquals("probe()", registration.script)
            assertEquals(setOf(origin), registration.origins)
            assertEquals(0, registration.removals)
            page.close()
            page.close()
            assertEquals(1, registration.removals)
        }
    }

    private val PlaybackPage.view: WebView get() = ReflectionHelpers.getField(this, "view")

    private fun request(resource: String = url, mainFrame: Boolean = false) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(resource)
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = mapOf("Range" to "bytes=0-2")
        override fun isForMainFrame() = mainFrame
        override fun hasGesture() = false
        override fun isRedirect() = false
    }

    // Robolectric has no Chromium provider. Model the AndroidX script registration at its API boundary.
    @Implements(value = WebViewFeature::class, isInAndroidSdk = false)
    class Features {
        companion object {
            var documentStart = false

            @JvmStatic @Implementation
            fun isFeatureSupported(feature: String) = feature == WebViewFeature.DOCUMENT_START_SCRIPT && documentStart

        }
    }

    private class Registration(val script: String, val origins: Set<String>) : ScriptHandler {
        var removals = 0
        override fun remove() { removals++ }
    }

    @Implements(value = WebViewCompat::class, isInAndroidSdk = false)
    class Scripts {
        companion object {
            @JvmStatic @Implementation
            fun addDocumentStartJavaScript(view: WebView, script: String, origins: Set<String>): ScriptHandler =
                Registration(script, origins).also { view.tag = it }
        }
    }
}
