package me.yummydroid.app.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer

class ClientDirectTransferTest {
    private val url = "https://example.test/video.mp4?token=private"
    private val sourceHeaders = mapOf(
        "Authorization" to "Bearer token", "Accept-Encoding" to "gzip",
        "Range" to "bytes=99-", "If-Range" to "\"stale\"",
    )
    private val fresh = ClientDirectTransfer(url, sourceHeaders)
    private val checkpoint = assertNotNull(fresh.plan(response(200, 1_000)).checkpoint).copy(bytes = 400)
    private val resumed = ClientDirectTransfer(url, sourceHeaders, checkpoint)
    private val mp4 = byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(4) +
        byteArrayOf(0, 0, 0, 16) + "mdat".encodeToByteArray() + ByteArray(8)

    @Test
    fun rejectedReplacementAddressLeavesTheOriginalCheckpointAndFileIntact() = runBlocking {
        val replacement = ClientDirectTransfer("$url&renewed", sourceHeaders, checkpoint)
        assertNull(replacement.saved)
        for (code in listOf(403, 429, 503, null)) {
            var discarded = false
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                if (code == null) throw java.net.SocketTimeoutException()
                response(code, 0).newBuilder().request(chain.request()).build()
            }.build()
            assertFailsWith<IOException> {
                replacement.download(client, { discarded = true }, { 400L }, { mp4 }) { _, _ ->
                    error("Refused response reached the file writer")
                }
            }
            assertFalse(discarded)
        }
    }

    @Test
    fun replacementMustProvideAVideoHeaderBeforeItCanReplaceTheOriginalPrefix() = runBlocking {
        val replacement = ClientDirectTransfer("$url&renewed", sourceHeaders, checkpoint)
        var stored = mp4.copyOf(400)
        val original = stored
        var discards = 0
        suspend fun download(mime: String, bytes: ByteArray): DirectTransferResult {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                response(200).newBuilder().request(chain.request()).header("Content-Type", mime)
                    .body(Buffer().write(bytes).asResponseBody(contentLength = bytes.size.toLong())).build()
            }.build()
            return replacement.download(client, {
                discards++
                stored = byteArrayOf()
            }, { stored.size.toLong() }, { stored.inputStream().directVideoHeader() }) { response, plan ->
                assertEquals(0L, plan.startingBytes)
                assertTrue(stored.isEmpty())
                stored = response.body.bytes()
                stored.size.toLong()
            }
        }
        for ((mime, bytes) in listOf(
            "text/html" to mp4,
            "video/mp4" to "<html>denied</html>".encodeToByteArray(),
            "video/mp4" to mp4.copyOf(7),
        )) {
            assertFailsWith<InvalidDirectTransfer> { download(mime, bytes) }
            assertContentEquals(original, stored)
            assertEquals(0, discards)
        }
        assertEquals(DirectTransferResult(mp4.size.toLong(), false), download("video/mp4", mp4))
        assertContentEquals(mp4, stored)
        assertEquals(1, discards)
    }

    @Test
    fun sourceHeadersArePreservedButOnlyACheckpointCanSetTheRange() {
        assertEquals("Bearer token", fresh.request.header("Authorization"))
        assertEquals("identity", fresh.request.header("Accept-Encoding"))
        assertNull(fresh.request.header("Range"))
        assertNull(fresh.request.header("If-Range"))
        assertEquals("bytes=400-", resumed.request.header("Range"))
        assertEquals("\"v1\"", resumed.request.header("If-Range"))
        assertFalse(checkpoint.toString().contains("token"))
        assertNull(ClientDirectTransfer(url, sourceHeaders + ("Authorization" to "changed"), checkpoint).saved)
        assertNull(ClientDirectTransfer("$url&new", sourceHeaders, checkpoint).saved)
        for (invalid in listOf(
            checkpoint.copy(etag = "W/\"v1\""), checkpoint.copy(etag = "\"é\""),
            checkpoint.copy(bytes = 0), checkpoint.copy(bytes = 1_001), checkpoint.copy(version = 2),
        )) assertNull(ClientDirectTransfer(url, sourceHeaders, invalid).request.header("Range"))
    }

    @Test
    fun legacyUrlOnlyCheckpointIsValidOnlyForAnUnchangedHeaderlessSource() {
        val old = checkpoint.copy(request = url.sha256Hex())
        assertEquals(old, ClientDirectTransfer(url, checkpoint = old).saved)
        assertNull(ClientDirectTransfer(url, sourceHeaders, old).saved)
    }

    @Test
    fun rangeRejectionOnlyCompletesAnExactlyMatchingFile() {
        val complete = ClientDirectTransfer(url, sourceHeaders, checkpoint.copy(total = 400))
        val matched = response(416, range = "bytes */400")
        val plan = complete.plan(matched)
        assertTrue(plan.alreadyComplete)
        assertEquals(400L, plan.totalBytes)
        assertFailsWith<InvalidDirectTransfer> { resumed.plan(matched) }
        assertFailsWith<InvalidDirectTransfer> { fresh.plan(response(416, range = "bytes */0")) }
        for (header in listOf(null, "bytes */300", "bytes */500", "bytes */*", "garbage/400")) {
            assertFailsWith<InvalidDirectTransfer> { complete.plan(response(416, range = header)) }
        }
    }

    @Test
    fun partialContentRequiresTheExactRemainingBytesAndAStableResource() {
        val good = response(206, 600, "bytes 400-999/1000")
        val plan = resumed.plan(good)
        assertEquals(400L, plan.startingBytes)
        assertEquals(1_000L, plan.totalBytes)
        assertFailsWith<InvalidDirectTransfer> { fresh.plan(good) }
        for (header in listOf(
            null, "bytes 0-999/1000", "bytes 500-999/1000", "bytes 400-300/1000", "bytes 400-999/999",
            "bytes 400-999/99999999999999999999999999", "bytes 400-998/1000", "bytes 400-999/*",
        )) assertFailsWith<InvalidDirectTransfer> { resumed.plan(response(206, 600, header)) }
        for (bad in listOf(
            response(206, 599, "bytes 400-999/1000"),
            response(206, 601, "bytes 400-1000/1001"),
            good.newBuilder().header("ETag", "\"v2\"").build(),
            good.newBuilder().addHeader("ETag", "\"v1\"").build(),
            good.newBuilder().addHeader("Content-Range", "bytes 400-999/1000").build(),
            good.newBuilder().request(fresh.request.newBuilder().url("$url&redirect").build()).build(),
        )) assertFailsWith<InvalidDirectTransfer> { resumed.plan(bad) }
    }

    @Test
    fun fullResponsesRestartAndUnknownLengthStaysUnknown() {
        val full = response(200, 800)
        val replacement = resumed.plan(full)
        assertEquals(0L, replacement.startingBytes)
        assertEquals(800L, replacement.totalBytes)
        assertEquals(-1L, resumed.plan(response(200)).totalBytes)
        for (bad in listOf(
            full.newBuilder().header("Content-Range", "bytes 0-799/800").build(),
            full.newBuilder().header("Content-Encoding", "gzip").build(),
            full.newBuilder().header("Content-Length", "799").build(),
            full.newBuilder().addHeader("Content-Length", "800").addHeader("Content-Length", "800").build(),
        )) assertFailsWith<InvalidDirectTransfer> { resumed.plan(bad) }
    }

    @Test
    fun copiedBytesIncludeThePrefixAndCannotExceedTheValidatedTotal() = runBlocking {
        val plan = resumed.plan(response(206, 600, "bytes 400-999/1000"))
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        suspend fun copy(length: Int) = plan.copyBody(
            input = ByteArray(length).inputStream(),
            buffer = ByteArray(300),
            write = { bytes, count -> output.write(bytes, 0, count) },
            onProgress = { _, written -> progress.add(written) },
        )
        assertEquals(1_000L, copy(600))
        assertEquals(listOf(700L, 1_000L), progress)
        output.reset()
        assertFailsWith<InvalidDirectTransfer> { copy(601) }
        assertEquals(600, output.size())
        output.reset()
        assertFailsWith<IOException> { copy(599) }
        assertEquals(599, output.size())
    }

    @Test
    fun cancellationStopsBeforeTheNextWrite() = runBlocking {
        val plan = fresh.plan(response(200, 8))
        var written = 0L
        assertFailsWith<IllegalStateException> {
            plan.copyBody(
                input = ByteArray(8).inputStream(),
                buffer = ByteArray(4),
                isCancelled = { written > 0 },
                write = { _, _ -> },
                onProgress = { _, bytes -> written = bytes },
            )
        }
        assertEquals(4L, written)
    }

    @Test
    fun acceptsShortVideoStreamsAndRejectsMimeAndContainerMismatchesBeforeWriting() = runBlocking {
        val ebml = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) + ByteArray(48)
        val transport = byteArrayOf(0x47, 0x40, 0, 0x10) + ByteArray(184)
        val output = ByteArrayOutputStream()
        var writes = 0
        suspend fun transfer(extension: String, mime: String?, bytes: ByteArray, length: Long = bytes.size.toLong()) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                response(200).newBuilder().request(chain.request())
                    .body(Buffer().write(bytes).asResponseBody(contentLength = length))
                    .apply { mime?.let { header("Content-Type", it) } }.build()
            }.build()
            ClientDirectTransfer(url, extension = extension).download(
                client, output::reset, { output.size().toLong() }, { output.toByteArray().inputStream().directVideoHeader() },
            ) { response, plan ->
                plan.copyBody(
                    response.body.byteStream(), buffer = ByteArray(5),
                    write = { data, count -> writes++; output.write(data, 0, count) },
                    onProgress = { _, _ -> },
                )
            }
        }
        for ((extension, type, body) in listOf(
            Triple("mp4", "video/mp4; charset=binary", mp4),
            Triple("mp4", null, mp4),
            Triple("mp4", "application/octet-stream", mp4),
            Triple("mp4", "video/x-m4v", mp4),
            Triple("m4s", "video/mp4", mp4),
            Triple("webm", "video/webm", ebml),
            Triple("mkv", "video/x-matroska", ebml),
            Triple("mkv", "application/x-matroska", ebml),
            Triple("ts", "video/mp2t", transport),
        )) {
            transfer(extension, type, body, length = -1)
            assertContentEquals(body, output.toByteArray())
        }
        assertTrue(writes > 0)
        writes = 0
        for ((extension, type, body) in listOf(
            Triple("mp4", "text/html", mp4),
            Triple("mp4", "bad type", mp4),
            Triple("mp4", "video/mp4", "<html>denied</html>".encodeToByteArray()),
            Triple("mp4", null, ByteArray(300 * 1024)),
            Triple("mp4", "video/mp4", byteArrayOf()),
            Triple("mp4", "video/mp4", mp4.copyOf(16)),
            Triple("webm", "video/webm", mp4),
            Triple("mkv", "video/mp4", ebml),
            Triple("ts", "video/mp2t", transport.copyOf(64)),
        )) {
            assertFailsWith<InvalidDirectTransfer> { transfer(extension, type, body) }
            assertEquals(0, writes)
            assertEquals(0, output.size())
        }
    }

    @Test
    fun resumedMediaCannotAppendAnErrorPageOrAmbiguousContentType() = runBlocking {
        val range = response(206, 600, "bytes 400-999/1000")
        for (invalid in listOf(
            range.newBuilder().header("Content-Type", "text/html").build(),
            range.newBuilder().addHeader("Content-Type", "video/mp4").addHeader("Content-Type", "video/mp4").build(),
            range.newBuilder().header("Content-Type", "video/mp4")
                .body(Buffer().writeUtf8("<html>sign in</html>".padEnd(600)).asResponseBody(contentLength = 600)).build(),
        )) {
            val client = OkHttpClient.Builder().addInterceptor { invalid }.build()
            var discarded = false
            assertFailsWith<InvalidDirectTransfer> {
                resumed.download(client, { discarded = true }, { 400L }, { mp4 }) { _, _ -> error("Unexpected append") }
            }
            assertTrue(discarded)
        }
    }

    @Test
    fun theFileMustStillMatchTheCheckpointBeforePublication() = runBlocking {
        val complete = ClientDirectTransfer(url, sourceHeaders, checkpoint.copy(total = 400))
        val client = OkHttpClient.Builder().addInterceptor { response(416, range = "bytes */400") }.build()
        var size = 399L
        var header = mp4
        suspend fun finish() = complete.download(client, { size = 0 }, { size }, { header }) { _, _ ->
            error("A matching 416 must never be copied")
        }
        assertFailsWith<InvalidDirectTransfer> { finish() }
        assertEquals(0L, size)
        size = 400
        assertEquals(DirectTransferResult(400, alreadyComplete = true), finish())
        header = "<html>not a video</html>".encodeToByteArray()
        assertFailsWith<InvalidDirectTransfer> { finish() }
        assertEquals(0L, size)
    }

    private fun response(code: Int, length: Long = -1L, range: String? = null): Response =
        Response.Builder().request(fresh.request).protocol(Protocol.HTTP_1_1).code(code).message("offline")
            .body(Buffer().asResponseBody(contentLength = length))
            .header("ETag", "\"v1\"")
            .apply { range?.let { header("Content-Range", it) } }.build()
}
