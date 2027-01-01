package me.yummydroid.app.data

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineBrowserPageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val host = AndroidPlaybackBrowserHost(context)

    @Test
    fun localDocumentExposesOnlyItsOwnBridgeAndEvaluatesOnTheBrowserDispatcher() = onBrowserThread {
        val document = LocalDocument()
        host.newPage().use { page ->
            assertEquals(context.packageName, page.applicationId)
            page.load(document.config)
            assertEquals("loaded", document.ready.await())
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            assertEquals(document.config.userAgent, page.userAgent)
            page.evaluate("""
                Probe.trace([document.getElementById('sample').textContent,
                    navigator.userAgent, typeof Probe.captureResponse].join('|'));
            """.trimIndent())
            assertEquals("offline|OfflineFixture/1|undefined", document.reply.await())
        }
    }

    @Test
    fun cancellingThePageOwnerClosesTheBrowserAndPreventsReload() = onBrowserThread {
        val document = LocalDocument()
        val page = host.newPage()
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            page.use {
                it.load(document.config)
                document.ready.await()
                awaitCancellation()
            }
        }
        document.ready.await()
        owner.cancelAndJoin()
        assertTrue(owner.isCancelled)
        val reload = runCatching { page.load(document.config) }
        assertTrue(reload.exceptionOrNull() is IllegalStateException)
        page.evaluate("Probe.trace('closed')")
        page.close()
    }

    @Test
    fun unsupportedBridgeIsRejectedBeforeLoadingTheDocument() = onBrowserThread {
        val config = LocalDocument().config.copy(bridgeMethods = setOf("ready", "unknown"))
        host.newPage().use { page ->
            val load = runCatching { page.load(config) }
            assertTrue(load.exceptionOrNull() is IllegalStateException)
        }
    }

    private fun onBrowserThread(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(15_000) { withContext(host.dispatcher, block) }
    }

    private class LocalDocument {
        val ready = CompletableDeferred<String?>()
        val reply = CompletableDeferred<String?>()
        val config = PageConfig(
            baseUrl = "https://127.0.0.1/",
            html = """
                <!doctype html>
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'">
                <p id="sample">offline</p>
                <script>Probe.ready('loaded');</script>
            """.trimIndent(),
            userAgent = "OfflineFixture/1",
            loadImages = false,
            bridgeName = "Probe",
            bridgeMethods = setOf("environment", "metadata", "ready", "trace", "failed"),
            message = { method, args ->
                when (method) {
                    "ready" -> ready.complete(args.singleOrNull())
                    "trace" -> reply.complete(args.singleOrNull())
                    else -> Unit
                }
            },
            intercept = { PageResponse("text/plain", ByteArray(0)) },
            failed = { failure ->
                ready.completeExceptionally(failure)
                reply.completeExceptionally(failure)
            },
        )
    }
}
