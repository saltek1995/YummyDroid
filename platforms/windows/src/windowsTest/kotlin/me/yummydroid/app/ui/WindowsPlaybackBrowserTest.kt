package me.yummydroid.app.ui

import com.sun.jna.Pointer
import com.sun.jna.WString
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.data.PageConfig
import me.yummydroid.app.data.PageRequest
import me.yummydroid.app.data.PageResponse

class WindowsPlaybackBrowserTest {
    @Test
    fun firstRequestWaitsForConfiguredMessageAndCannotBeForgedByPage() = browserTest { page ->
        val browserThread = Thread.currentThread()
        val messages = CopyOnWriteArrayList<Pair<String, List<String?>>>()
        val intercepted = CompletableDeferred<Pair<PageRequest, Thread>>()
        val error = CompletableDeferred<Pair<String, Int>>()
        page.load(config.copy(
            bridgeName = "PageBridge", bridgeMethods = setOf("init", "event"), initialBridgeMethod = "init",
            scriptOrigin = "https://frame.invalid", documentScript = "window.loaded = true;",
            message = { method, args -> messages.add(method to args) },
            httpError = { url, status -> error.complete(url to status) },
            intercept = {
                intercepted.complete(it to Thread.currentThread())
                PageResponse("text/html", "UTF-8", 201, "Created", mapOf("Cache-Control" to "no-store"), byteArrayOf(1, 2))
            },
        ))
        assertEquals("https://site.invalid:8443/__yummydroid_frame.html", url)
        assertEquals(config.html, html)
        assertTrue("""window["PageBridge"]""" in script)
        assertTrue("""if (location.origin === "https://frame.invalid") {""" in script)
        assertTrue("window.loaded = true;" in script)
        send("@agent\n126.0.1\nTest/126")
        send("@message\n@request\n77\nGET\nhttps://fake.invalid/\n")
        send("@message\n@agent\n1\nfake")
        send("@message\n{\"type\":\"host-error\"}")
        send("@message\n[\"other\"]")
        send("@message\n[\"init\",{}]")
        send("@request\n23\nGET\nhttps://frame.invalid/\nReferer: https://site.invalid:8443/\r\nX-Test: a:b\r\n")
        send("@error\n418\nhttps://frame.invalid/error")
        assertEquals("https://frame.invalid/error" to 418, error.await())
        assertFalse(intercepted.isCompleted)
        send("@message\n[\"init\",\"start\",null]")
        val reply = replies.receive()
        val (request, thread) = intercepted.await()
        assertTrue(thread !== browserThread)
        assertEquals(listOf("init" to listOf("start", null)), messages.toList())
        assertEquals("126.0.1", page.version)
        assertEquals("Test/126", page.userAgent)
        assertEquals("a:b", request.requestHeaders["X-Test"])
        assertEquals("https://site.invalid:8443/", request.requestHeaders["Referer"])
        assertEquals("GET", request.method)
        assertEquals(23L, reply.id)
        assertEquals(201, reply.status)
        assertEquals("Created", reply.reason)
        assertEquals("Content-Type: text/html; charset=UTF-8\r\nCache-Control: no-store", reply.headers)
        assertContentEquals(byteArrayOf(1, 2), reply.body)
        assertFalse(failure.isCompleted)
    }

    @Test
    fun passThroughMergesOnlyMatchingCookiesAndDoesNotRetainThemAfterClose() = browserTest { page ->
        val target = "https://frame.invalid/private/start"
        page.load(config.copy(intercept = { request ->
            if (request.method == "POST") {
                runBlocking(WindowsPlaybackBrowser.dispatcher) {
                    page.setCookie(target, "token=new; Secure; Path=/private")
                }
            }
            null
        }))
        send("@request\n1\nPOST\n$target\ncookie: token=old; other=kept\r\n")
        val reply = replies.receive()
        assertEquals(0, reply.status)
        assertNull(reply.body)
        assertEquals("Cookie: token=new; other=kept", reply.headers)
        assertEquals("token=new; other=kept", page.cookie(target))
        assertEquals("token=new", page.cookie("https://frame.invalid/private/next"))
        assertNull(page.cookie("https://frame.invalid/private2"))
        assertNull(page.cookie("https://other.invalid/private/start"))
        assertNull(page.cookie("http://frame.invalid/private/start"))
        send("@request\n2\nGET\nhttps://other.invalid/private/start\n")
        assertEquals("", replies.receive().headers)
        page.setCookie(target, "token=deleted; Max-Age=0; Path=/private")
        assertEquals("other=kept", page.cookie(target))
        assertNull(page.cookie("https://frame.invalid/private/next"))
        send("@request\n3\nGET\n$target\nCookie: token=old; other=kept\r\n")
        assertEquals("Cookie: other=kept", replies.receive().headers)
        page.close()
        assertNull(page.cookie(target))
    }

    @Test
    fun expiredCookieClearsOnlyMatchingWebViewHeadersUntilReplaced() = browserTest { page ->
        val target = "https://frame.invalid/private/start"
        val sibling = "https://frame.invalid/private/next"
        val outside = "https://frame.invalid/private2/start"
        val other = "https://other.invalid/private/start"
        page.load(config)
        for ((index, url) in listOf(target, sibling, outside, other).withIndex()) {
            send("@request\n${index + 1}\nGET\n$url\nCookie: token=old$index\r\n")
            assertEquals("", replies.receive().headers)
        }
        page.setCookie(target, "token=new; Secure; Path=/private")
        assertEquals("token=new", page.cookie(target))
        assertEquals("token=new", page.cookie(sibling))
        page.setCookie(target, "token=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; Path=/private")
        assertNull(page.cookie(target))
        assertNull(page.cookie(sibling))
        assertEquals("token=old2", page.cookie(outside))
        assertEquals("token=old3", page.cookie(other))
        send("@request\n5\nGET\n$target\nCookie: token=old0\r\n")
        assertEquals("Cookie: ", replies.receive().headers)
        assertNull(page.cookie(target))
        page.setCookie(target, "token=renewed; Secure; Path=/private")
        assertEquals("token=renewed", page.cookie(target))
        assertEquals("token=renewed", page.cookie(sibling))
    }

    @Test
    fun closingCancelsDeferredRequestsAndIgnoresLateCallbacks() = browserTest { page ->
        page.load(config.copy(bridgeName = "Bridge", bridgeMethods = setOf("begin"), initialBridgeMethod = "begin"))
        send("@request\n11\nGET\nhttps://frame.invalid/\n")
        yield()
        page.evaluate("window.start()")
        page.close()
        page.close()
        page.evaluate("window.stop()")
        send("@message\n[\"begin\"]")
        send("""{"type":"host-error"}""")
        yield()
        assertEquals(listOf("window.start()"), scripts)
        assertEquals(1, closed)
        assertFalse(failure.isCompleted)
        assertTrue(replies.tryReceive().isFailure)
    }

    @Test
    fun invalidBaseFailsBeforeCreationAndNativeFailureReachesSession() = browserTest { page ->
        assertFailsWith<IllegalArgumentException> { page.load(config.copy(baseUrl = "http://site.invalid")) }
        assertNull(url)
        page.load(config.copy(baseUrl = "https://SITE.invalid:443/"))
        assertEquals("https://site.invalid/__yummydroid_frame.html", url)
        send("""{"type":"host-error"}""")
        assertTrue(failure.await() is java.io.IOException)
    }

    private fun browserTest(block: suspend Host.(WindowsPlaybackPage) -> Unit) {
        runBlocking {
            withTimeout(5_000) {
                withContext(WindowsPlaybackBrowser.dispatcher) {
                    val host = Host()
                    WindowsPlaybackPage(File(".")) { host }.use { host.block(it) }
                }
            }
        }
    }

    private data class Reply(
        val id: Long, val status: Int, val reason: String, val headers: String, val body: ByteArray?,
    )

    private class Host : WindowsWebApi {
        val failure = CompletableDeferred<Throwable>()
        val config = PageConfig(
            baseUrl = "https://site.invalid:8443/path?query", html = "<body>fixture</body>",
            intercept = { null }, failed = { failure.complete(it) },
        )
        val replies = Channel<Reply>(Channel.UNLIMITED)
        val scripts = mutableListOf<String>()
        var url: String? = null
        var html = ""
        var script = ""
        var closed = 0
        private lateinit var listener: WindowsWebApi.Listener

        fun send(event: String) = listener.invoke(WString(event))

        override fun ydCreateWithFilter(
            parent: Pointer?, directory: WString, url: WString, html: WString, script: WString,
            frameMessages: Int, userAgent: WString?, listener: WindowsWebApi.Listener,
            filter: WindowsWebApi.RequestFilter?,
        ): Pointer {
            assertNull(parent)
            assertEquals(2, frameMessages)
            assertNull(filter)
            this.url = url.toString()
            this.html = html.toString()
            this.script = script.toString()
            this.listener = listener
            return Pointer(2)
        }

        override fun ydRespond(
            handle: Pointer, id: Long, status: Int, reason: WString, headers: WString, body: ByteArray?, size: Int,
        ) {
            assertEquals(body?.size ?: 0, size)
            replies.trySend(Reply(id, status, reason.toString(), headers.toString(), body))
        }

        override fun ydBounds(handle: Pointer, x: Int, y: Int, width: Int, height: Int) = Unit
        override fun ydAd(handle: Pointer, active: Int) = Unit
        override fun ydEval(handle: Pointer, script: WString) { scripts.add(script.toString()) }
        override fun ydClose(handle: Pointer) { closed++ }
    }
}
