package me.yummydroid.app.ui

import androidx.compose.ui.graphics.asSkiaBitmap
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopImageSourceTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = "https://artwork.example.test/posters/cover"

    @Test
    fun relativeAndCrossHostRedirectsDecodeRealImagesWithMissingOrGenericMetadata() = runBlocking {
        val png = picture(81, 123)
        for (type in listOf(null, "application/octet-stream", "image/png", "text/html")) {
            val seen = mutableListOf<String>()
            val source = offline { request ->
                seen += request.url.toString()
                assertTrue(request.header("Accept").orEmpty().contains("image/webp"))
                assertNull(request.header("Authorization"))
                when (seen.size) {
                    1 -> redirect(request, "../image")
                    2 -> redirect(request, "https://cdn.example.test/final")
                    else -> response(request, png, type)
                }
            }
            val image = assertNotNull(source.fetch(url, 40))
            assertEquals(listOf(url, "https://artwork.example.test/image", "https://cdn.example.test/final"), seen)
            assertEquals(40 to 61, image.width to image.height)
            // The returned pixels must still be readable after all transient Skia objects closed.
            assertEquals(Color.BLUE.rgb, image.asSkiaBitmap().getColor(10, 10))
            assertEquals(40 * 61 * 4, image.asSkiaBitmap().computeByteSize())
        }
    }

    @Test
    fun ultraHdScreenshotsAndOddSizedJpegsKeepTheirAspectRatioWithoutUpscaling() = runBlocking {
        val uhd = picture(3840, 2160, "jpeg")
        val source = offline { response(it, uhd, "image/jpeg") }
        val full = assertNotNull(source.fetch(url, null))
        assertEquals(3840 to 2160, full.width to full.height)
        val thumbnail = assertNotNull(source.fetch(url, 384))
        assertEquals(384 to 216, thumbnail.width to thumbnail.height)
        val poster = picture(801, 1203, "jpeg")
        val posters = offline { response(it, poster, "image/jpeg") }
        val resized = assertNotNull(posters.fetch(url, 256))
        assertEquals(256 to 384, resized.width to resized.height)
        val original = assertNotNull(posters.fetch(url, 1024))
        assertEquals(801 to 1203, original.width to original.height)
    }

    @Test
    fun webpPostersDecodeAtTheRequestedWidth() = runBlocking {
        // A 101 x 153 solid blue lossless WebP.
        val webp = Base64.getDecoder().decode("UklGRiIAAABXRUJQVlA4TBYAAAAvZAAmAAcQ0f/+hwFICP//KxH9T4cD")
        val poster = assertNotNull(offline { response(it, webp, "image/webp") }.fetch(url, 64))
        assertEquals(64 to 97, poster.width to poster.height)
        assertEquals(Color.BLUE.rgb, poster.asSkiaBitmap().getColor(10, 10))
    }

    @Test
    fun unsafeUrlsNeverReachTheTransportEvenAfterAValidHop() = runBlocking {
        for (bad in listOf(
            "http://cdn.example.test/file", "https://user:pass@cdn.example.test/file",
            "https://localhost/file", "https://a.localhost/file", "https://nas.local/file",
            "https://127.0.0.1/file", "https://[::1]/file", "https://10.0.0.2/file",
            "https://[fd00::1]/file", "file:///C:/poster.jpg",
        )) {
            val seen = mutableListOf<String>()
            val source = offline { request ->
                seen += request.url.toString()
                redirect(request, bad)
            }
            assertNull(source.fetch(bad, null))
            assertTrue(seen.isEmpty(), bad)
            assertNull(source.fetch(url, null))
            assertEquals(listOf(url), seen, bad)
        }
        var hops = 0
        val loop = offline { redirect(it, "/next/${++hops}") }
        assertNull(loop.fetch(url, null))
        assertEquals(5, hops)
    }

    @Test
    fun decoderRejectsBogusContentAndOversizedInputs() = runBlocking {
        val png = picture(8, 8)
        for ((bytes, type) in listOf(
            "not a picture".encodeToByteArray() to null,
            png.copyOf(30) to "image/png",
            "<html>not an image</html>".encodeToByteArray() to "text/html",
            picture(4097, 1) to "image/png",
        )) {
            assertNull(offline { response(it, bytes, type) }.fetch(url, 4))
        }
        val tooMany = 12L * 1024 * 1024 + 1
        for (length in listOf(-1L, tooMany)) {
            val source = offline {
                val body = Buffer().write(png)
                if (length == -1L) body.write(ByteArray(tooMany.toInt() - png.size))
                response(it).newBuilder().body(body.asResponseBody(null, length)).build()
            }
            assertNull(source.fetch(url, 4))
        }
    }

    @Test
    fun temporaryFailuresUseTheSameBoundedBackoffAsOtherImageLoads() = runBlocking {
        val png = picture(8, 8)
        var attempts = 0
        val pauses = mutableListOf<Long>()
        val source = offline(pauses::add) {
            when (++attempts) {
                1 -> throw IOException("connection reset")
                2 -> response(it, code = 429).newBuilder().header("Retry-After", "8").build()
                else -> response(it, png)
            }
        }
        assertNotNull(source.fetch(url, null))
        assertEquals(3, attempts)
        assertEquals(listOf(3_000L, 8_000L), pauses)
        attempts = 0
        val unavailable = offline {
            attempts++
            response(it, code = 502)
        }
        assertNull(unavailable.fetch(url, null))
        assertEquals(3, attempts)
        attempts = 0
        val later = offline {
            attempts++
            response(it, code = 503).newBuilder().header("Retry-After", "60").build()
        }
        assertNull(later.fetch(url, null))
        assertEquals(1, attempts)
    }

    @Test
    fun cancellingFetchCancelsTheBlockingOkHttpCall() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Boolean>()
        val source = DesktopImageSource(builder = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            cancelled.complete(chain.call().isCanceled())
            throw IOException("cancelled")
        })
        val job = launch(Dispatchers.IO) { source.fetch(url, null) }
        withTimeout(5_000) {
            started.await()
            job.cancelAndJoin()
            assertTrue(cancelled.await())
        }
    }

    @Test
    fun onlyReusableImagesSurviveRestartAndTheSecondProcessDoesNotTouchTheJournal() = runBlocking {
        val host = "artwork.example.test"
        val cert = HeldCertificate.Builder().addSubjectAlternativeName(host).build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val address = InetAddress.getLoopbackAddress()
        val directory = folder.newFolder()
        val pauses = mutableListOf<Long>()
        fun source() = DesktopImageSource(directory, OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String) = listOf(address)
            })
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager), pause = pauses::add)
        val png = picture(20, 30)
        fun image(cacheControl: String = "public, max-age=3600") = MockResponse()
            .setHeader("Cache-Control", cacheControl)
            .setHeader("Content-Type", "image/png")
            .setBody(Buffer().write(png))
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start(address, 0)
            val root = "https://$host:${server.port}"
            source().use { first ->
                server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/photo?sig=secret"))
                server.enqueue(image())
                assertNotNull(first.fetch("$root/redirect", null))
                assertEquals(0L, first.diskBytes(), "redirect must not enter the disk cache")
                server.enqueue(image("private, max-age=3600"))
                assertNotNull(first.fetch("$root/private", null))
                assertEquals(0L, first.diskBytes(), "private must not enter the disk cache")
                server.enqueue(image("no-store"))
                assertNotNull(first.fetch("$root/no-store", null))
                assertEquals(0L, first.diskBytes(), "no-store must not enter the disk cache")
                server.enqueue(image().setHeader("Set-Cookie", "session=secret"))
                assertNotNull(first.fetch("$root/cookie", null))
                assertEquals(0L, first.diskBytes(), "cookie must not enter the disk cache")
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/public"))
                server.enqueue(image().setHeader("X-Session-Token", "secret"))
                assertNotNull(first.fetch("$root/redirect-public", null))
                assertTrue(first.diskBytes() >= png.size)
                server.enqueue(image("public, max-age=0"))
                assertNotNull(first.fetch("$root/stale", null))
                source().use { second ->
                    server.enqueue(image())
                    assertNotNull(second.fetch("$root/public", null))
                    assertEquals(0L, second.diskBytes())
                }
            }
            assertFalse(directory.walkTopDown().filter { it.isFile }.any { "secret" in it.readBytes().decodeToString() })
            val requests = server.requestCount
            server.enqueue(MockResponse().setResponseCode(404))
            source().use { reopened ->
                for (path in listOf("redirect", "photo?sig=secret", "private", "no-store", "cookie")) {
                    assertNull(reopened.fetch("$root/$path", null, allowNetwork = false), path)
                }
                val cached = assertNotNull(reopened.fetch("$root/public", 8))
                assertEquals(8 to 12, cached.width to cached.height)
                assertNotNull(reopened.fetch("$root/stale", null, allowNetwork = false))
                assertNull(reopened.fetch("$root/missing", null, allowNetwork = false))
                assertTrue(pauses.isEmpty())
                assertEquals(requests, server.requestCount)
                reopened.clearDisk()
                assertEquals(0L, reopened.diskBytes())
            }
        }
    }

    private fun offline(pause: suspend (Long) -> Unit = {}, reply: (Request) -> Response) =
        DesktopImageSource(builder = OkHttpClient.Builder().addInterceptor { reply(it.request()) }, pause = pause)

    private fun redirect(request: Request, location: String): Response =
        response(request, code = 302).newBuilder().header("Location", location).build()

    private fun response(request: Request, bytes: ByteArray = byteArrayOf(), type: String? = null, code: Int = 200) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(bytes.toResponseBody(type?.toMediaType())).build()

    private fun picture(width: Int, height: Int, format: String = "png"): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val paint = image.createGraphics()
        try {
            paint.color = Color.BLUE
            paint.fillRect(0, 0, width, height)
        } finally {
            paint.dispose()
        }
        return ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()
    }
}
