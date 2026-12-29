package me.yummydroid.app.data

import java.io.IOException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ImageRequestsTest {
    @Test
    fun mislabeledImagesReachDecodersIntactAndHtmlDoesNotRetry() = runBlocking {
        var bytes = "RIFF1234WEBPpayload".encodeToByteArray()
        val client = imageHttpClient(builder = OkHttpClient.Builder().addInterceptor { chain ->
            response(chain.request(), 200).newBuilder()
                .body(bytes.toResponseBody("text/html".toMediaType())).build()
        })
        val request = Request.Builder().url("https://images.test/screenshot").build()
        client.newCall(request).execute().use {
            assertTrue(it.cacheControl.noStore)
            assertEquals("image/webp", it.header("Content-Type"))
            assertEquals("image/webp", it.body.contentType().toString())
            assertTrue(bytes.contentEquals(it.body.bytes()))
        }
        bytes = byteArrayOf(0, 0, 0, 32) + "ftypavif".encodeToByteArray()
        assertTrue(bytes.isAvifImage())
        client.newCall(request).execute().use {
            assertEquals("image/avif", it.body.contentType().toString())
            assertTrue(it.cacheControl.noStore)
        }
        bytes = "<html>Not found</html>".encodeToByteArray()
        assertFalse(bytes.isAvifImage())
        val rejected = assertFailsWith<IOException> { client.newCall(request).execute().close() }
        assertFalse(ImageRetryPolicy(pause = { error("unexpected retry") }).retry(rejected))
    }

    @Test
    fun onlyTheSiteCdnGetsAnHttpsUpgradeForLegacyApiLinks() {
        assertEquals("https://static.yani.tv/frame", "http://static.yani.tv/frame".imageUrlOrNull())
        assertNull("http://static.yani.tv.other.test/frame".imageUrlOrNull())
        assertNull("http://static.yani.tv:8080/frame".imageUrlOrNull())
        assertNull("http://user:pass@static.yani.tv/frame".imageUrlOrNull())
    }

    @Test
    fun redirectsStripSecretsAndKeepCacheOnlyRequestsOfflineEvenWithSignedUrls() {
        val seen = mutableListOf<Request>()
        val client = imageHttpClient(builder = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request
            val target = when (seen.size) {
                1 -> "https://cdn.test/frame?sig=secret"
                2 -> "/final"
                else -> "https://127.0.0.1/private"
            }
            response(request, 302).newBuilder().header("Location", target).build()
        })
        val request = Request.Builder().url("https://images.test/frame#ignored")
            .header("Authorization", "Bearer secret").header("Cookie", "session=secret")
            .header("If-None-Match", "etag").cacheControl(CacheControl.FORCE_CACHE).build()
        assertFailsWith<IOException> { client.newCall(request).execute().close() }
        assertEquals(listOf("images.test", "cdn.test", "cdn.test"), seen.map { it.url.host })
        for (hop in seen) {
            assertNull(hop.header("Authorization"))
            assertNull(hop.header("Cookie"))
            assertNull(hop.url.fragment)
            assertTrue(hop.cacheControl.onlyIfCached)
            assertTrue(hop.header("Accept").orEmpty().contains("image/webp"))
        }
        for (hop in seen.drop(1)) {
            assertTrue(hop.cacheControl.noStore)
            assertNull(hop.header("If-None-Match"))
        }
    }

    @Test
    fun onlyTransientErrorsMayRetryAndLongServerBackoffIsNeverShortened() = runBlocking {
        val pauses = mutableListOf<Long>()
        val retry = ImageRetryPolicy(pauses::add)
        val request = Request.Builder().url("https://images.test/frame").build()
        assertFalse(retry.retry(SSLPeerUnverifiedException("peer")))
        assertFalse(retry.retry(response = response(request, 404)))
        assertTrue(retry.retry(response = response(request, 408)))
        assertTrue(retry.retry(response = response(request, 500)))
        assertFalse(retry.retry(IOException()))
        assertFalse(ImageRetryPolicy(pauses::add).retry(response = response(request, 429).newBuilder()
            .header("Retry-After", "90").build()))
        assertEquals(listOf(3_000L, 6_000L), pauses)
    }

    private fun response(request: Request, code: Int) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture").body(byteArrayOf().toResponseBody()).build()
}
