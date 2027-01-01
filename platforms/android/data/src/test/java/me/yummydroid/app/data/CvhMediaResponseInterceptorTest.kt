package me.yummydroid.app.data

import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.GzipSink
import okio.buffer

class CvhMediaResponseInterceptorTest {
    @Test
    fun failedIpRouteRecoversOnOriginalHost() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setBody("media"))
            server.enqueue(MockResponse().setBody("next"))
            val lookedUpHosts = mutableListOf<String>()
            val client = OkHttpClient.Builder()
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        lookedUpHosts += hostname
                        return if (hostname == "primary.test") listOf(
                            InetAddress.getByName("127.0.0.2"),
                            InetAddress.getByName("127.0.0.1"),
                        ) else listOf(InetAddress.getByName("127.0.0.1"))
                    }
                })
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .addInterceptor(CvhMediaResponseInterceptor("primary.test"))
                .build()
            client.newCall(request(server)).execute().use { assertEquals("media", it.body.string()) }
            client.newCall(request(server, "/next")).execute().use { assertEquals("next", it.body.string()) }
            assertEquals(listOf("primary.test"), lookedUpHosts)
            assertEquals(2, server.requestCount)
            repeat(2) { assertEquals("primary.test:${server.port}", server.takeRequest().getHeader("Host")) }
        }
    }

    @Test
    fun errorsKeepOriginalHostSignedRangeAndHeaders() {
        for (status in listOf(403, 404, 408, 500, 502, 503, 504)) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(status).setBody("failed"))
                server.enqueue(MockResponse().setBody("audio"))
                val client = client()
                val path = "/video/a%2Fb.m4s?token=x%2By&track=video"
                val request = request(server, path).newBuilder()
                    .header("Range", "bytes=123-456").header("Referer", "https://player.test/")
                    .header("X-Playback", "preserved").build()
                client.newCall(request).execute().use {
                    assertEquals(status, it.code)
                    assertEquals("failed", it.body.string())
                }
                assertEquals(1, server.requestCount)
                val primary = server.takeRequest()
                assertEquals("primary.test:${server.port}", primary.getHeader("Host"))
                assertEquals(path, primary.path)
                assertEquals("bytes=123-456", primary.getHeader("Range"))
                assertEquals("https://player.test/", primary.getHeader("Referer"))
                assertEquals("preserved", primary.getHeader("X-Playback"))
                client.newCall(request(server, "/audio/segment.m4s?track=audio")).execute().use {
                    assertEquals("audio", it.body.string())
                }
                assertEquals("primary.test:${server.port}", server.takeRequest().getHeader("Host"))
                assertEquals(2, server.requestCount)
            }
        }
    }

    @Test
    fun restrictionsReturnTheOriginalResponse() {
        for ((status, retryAfter) in listOf(429 to null, 503 to "120", 403 to "120", 200 to "120")) {
            MockWebServer().use { server ->
                val response = MockResponse().setResponseCode(status).setBody("restricted")
                if (retryAfter != null) response.setHeader("Retry-After", retryAfter)
                server.enqueue(response)
                val client = client()
                client.newCall(request(server)).execute().use { assertEquals(status, it.code) }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun disconnectSurfacesAndTheNextRequestKeepsItsOwnUrl() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            server.enqueue(MockResponse().setBody("next request"))
            val client = client()
            assertFailsWith<IOException> { client.newCall(request(server)).execute() }
            assertEquals(1, server.requestCount)
            client.newCall(request(server, "/next")).execute().use { assertEquals("next request", it.body.string()) }
            server.takeRequest()
            val next = server.takeRequest()
            assertEquals("primary.test:${server.port}", next.getHeader("Host"))
            assertEquals("/next", next.path)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun partialBodyFailurePreservesPrimaryHostAndResumeRange() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abcdef").setHeader("Content-Length", "20")
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
            server.enqueue(MockResponse().setResponseCode(206).setBody("remaining"))
            val client = client()
            val received = Buffer()
            client.newCall(request(server)).execute().use { response ->
                assertFailsWith<IOException> {
                    while (response.body.source().read(received, 3L) != -1L) { /* Read until EOF or disconnect. */ }
                }
            }
            assertEquals(6L, received.size)
            assertEquals(1, server.requestCount)
            val resumed = request(server).newBuilder().header("Range", "bytes=${received.size}-").build()
            client.newCall(resumed).execute().use { assertEquals(206, it.code) }
            server.takeRequest()
            val resumedRequest = server.takeRequest()
            assertEquals("primary.test:${server.port}", resumedRequest.getHeader("Host"))
            assertEquals("bytes=6-", resumedRequest.getHeader("Range"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun earlyHttp2EndOfStreamIsReportedEvenWhenTheConnectionStaysOpen() {
        MockWebServer().use { server ->
            val protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            server.protocols = protocols
            server.enqueue(MockResponse().setResponseCode(206).setBody("abc")
                .setHeader("Content-Range", "bytes 0-5/12").setHeader("Content-Length", "6"))
            val client = client().newBuilder().protocols(protocols).build()
            val partial = request(server).newBuilder().header("Range", "bytes=0-5").build()

            client.newCall(partial).execute().use { response ->
                val source = response.body.source()
                assertEquals("abc", source.readUtf8(3))
                val failure = assertFailsWith<EOFException> { source.exhausted() }
                assertEquals("Truncated CVH response body", failure.message)
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun cancellationTlsAndProtocolFailuresAreNeverRetried() {
        for (kind in listOf("cancel", "wrapped cancellation", "tls", "protocol")) {
            var attempts = 0
            val client = client().newBuilder()
                .addInterceptor { chain ->
                    attempts++
                    when (kind) {
                        "cancel" -> { chain.call().cancel(); throw IOException("Canceled") }
                        "wrapped cancellation" -> throw IOException(java.util.concurrent.CancellationException())
                        "tls" -> throw SSLHandshakeException("certificate failure")
                        else -> throw ProtocolException("invalid protocol")
                    }
                }.build()
            assertFailsWith<IOException> {
                client.newCall(Request.Builder().url("http://primary.test/media").build()).execute()
            }
            assertEquals(1, attempts)
        }
    }

    @Test
    fun unrelatedHostAndHeadResponsesBypassProviderCodes() {
        MockWebServer().use { server ->
            val client = client()
            server.enqueue(MockResponse().setResponseCode(403).setBody("8"))
            client.newCall(request(server).newBuilder().url(server.url("/other")).build()).execute().use {
                assertEquals(403, it.code)
                assertEquals("8", it.body.string())
            }
            server.enqueue(MockResponse().setResponseCode(403))
            client.newCall(request(server).newBuilder().head().build()).execute().use { assertEquals(403, it.code) }
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun monitoredBodyPreservesTransparentGzipDecoding() {
        MockWebServer().use { server ->
            val encoded = Buffer()
            GzipSink(encoded).buffer().use { it.writeUtf8("decoded media bytes") }
            server.enqueue(MockResponse().setBody(encoded).setHeader("Content-Encoding", "gzip"))
            client()
                .newCall(request(server)).execute().use {
                    assertEquals("decoded media bytes", it.body.string())
                }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun signedAccessCodesStopOnPrimaryAndPreserveActualStatusAndReason() {
        val reasons = mapOf(
            1 to "media link expired",
            8 to "request rate limited",
            10 to "User-Agent changed",
            11 to "Referer rejected",
            18 to "IP address changed",
            21 to "media host changed",
        )
        for ((reason, description) in reasons) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(403).setBody(" $reason\n")
                    .setHeader("Retry-After", "120"))
                val startedAt = System.currentTimeMillis()
                val client = client()
                val failure = assertFailsWith<CvhMediaAccessException> {
                    client.newCall(request(server)).execute()
                }
                assertEquals(403, failure.responseCode)
                assertEquals(reason, failure.reasonCode)
                assertEquals("CVH: $description (HTTP 403, code $reason)", failure.message)
                assertEquals(if (reason == 8) 429 else 403, failure.statusCode)
                kotlin.test.assertTrue(failure.retryAtEpochMs!! >= startedAt + 120_000L)
                assertEquals(1, server.requestCount)
                assertEquals("primary.test:${server.port}", server.takeRequest().getHeader("Host"))
            }
        }
    }

    @Test
    fun unrecognizedReasonKeepsItsStatusAndCodeInTheDiagnostic() {
        val failure = CvhMediaAccessException(401, 99, null)
        assertEquals(401, failure.statusCode)
        assertEquals("CVH: media access denied (HTTP 401, code 99)", failure.message)
    }

    @Test
    fun floodCodeIsRecognizedOnServiceUnavailableWithoutRetry() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setBody("8"))
            val failure = assertFailsWith<CvhMediaAccessException> {
                client().newCall(request(server)).execute()
            }
            assertEquals(503, failure.responseCode)
            assertEquals(8, failure.reasonCode)
            assertEquals(429, failure.statusCode)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun htmlJsonAndLongNumericLookingPrefixesAreNotAccessCodes() {
        for (body in listOf("<html>8</html>", "{\"code\":8}", "\"8\"", "8.0", "80", "+8", "08",
            "8" + " ".repeat(63) + "<html>unrelated upstream failure</html>")) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(403).setBody(body))
                client().newCall(request(server)).execute().use {
                    assertEquals(403, it.code)
                    assertEquals(body, it.body.string())
                }
                assertEquals(1, server.requestCount)
            }
        }
    }

    private fun client() = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
        })
        .retryOnConnectionFailure(false)
        .readTimeout(1, TimeUnit.SECONDS)
        .addInterceptor(CvhMediaResponseInterceptor("primary.test")).build()

    private fun request(server: MockWebServer, path: String = "/media?token=signed") = Request.Builder()
        .url(server.url(path).newBuilder().host("primary.test").build()).build()
}
