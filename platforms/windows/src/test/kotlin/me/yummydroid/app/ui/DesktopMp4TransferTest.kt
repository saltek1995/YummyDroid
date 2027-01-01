package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.prefs.Preferences
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.DownloadExecutionStatus
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.NoOpDownloadBandwidthLimiter
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopMp4TransferTest {
    @get:Rule val folder = TemporaryFolder()

    private val mp4 = ByteArray(160 * 1024) { (it % 251).toByte() }.apply {
        byteArrayOf(0, 0, 0, 24).copyInto(this)
        "ftypisom".encodeToByteArray().copyInto(this, 4)
    }

    private fun video(url: String = "https://media.example.test/1.mp4?token=private") = VideoVariant(
        id = 1, animeId = 7, player = "Player", dubbing = "Voice", episode = "1", url = url,
        index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun forbiddenSourceWaitsWithoutSwitchingToAnotherProvider() = runBlocking {
        val first = video().copy(player = "Primary", dubbing = "AniLibria")
        val second = first.copy(id = 2L, player = "Alternate", playerId = 2L, url = "https://media.example.test/2.mp4")
        val requests = mutableListOf<String>()
        val client = offlineClient { request ->
            requests += request.url.encodedPath
            if (request.url.encodedPath == "/1.mp4") response(request, 403, byteArrayOf())
            else response(request, 200, mp4)
        }
        val store = Preferences.userRoot().node("me/yummydroid/test/" + UUID.randomUUID())
        try {
            val queue = DesktopDownloads(
                this, folder.root, cooldowns = DesktopPreferences(store).downloadCooldowns,
                resolveStream = { item, quality -> resolveDesktopMedia(item, quality, client, embedded = true) },
            ) { selected, directory, quality, limiter, report ->
                transferResolvedDesktopMp4(selected, directory, client, quality, limiter, report)
            }
            val videos = listOf(first, second)
            val plan = fixturePlan(listOf(first))
            assertEquals(first.id, plan.items.single().videoId)
            val batch = queue.enqueuePlan(plan, videos)
            val task = queue.tasks.single()
            try {
                withTimeout(5_000) {
                    while (task.executionStatus !is DownloadExecutionStatus.WaitingForSource) yield()
                }
                assertEquals(403, (task.executionStatus as DownloadExecutionStatus.WaitingForSource).httpStatus)
            } finally {
                queue.pause(task)
                task.job.join()
            }
            assertEquals(1, batch.value.total)
            assertEquals(listOf("/1.mp4"), requests)
            val reopened = DesktopPreferences(store).downloadCooldowns
            assertFalse(reopened.isAvailable(first))
            assertTrue(reopened.isAvailable(second))
            val saved = DesktopDownloadTickets.read(folder.root).single()
            assertFalse(saved.complete)
            assertEquals(first.id, saved.video.id)
            assertFalse(folder.root.resolve(desktopMp4FileName(first)).exists())
            assertFalse(folder.root.resolve(desktopMp4FileName(second)).exists())
        } finally {
            store.removeNode()
        }
    }

    @Test
    fun resolvedM4vUsesTheSameCheckedMp4Writer() = runBlocking {
        val item = video("https://media.example.test/source.M4V?token=private")
        val name = desktopMp4FileName(item)
        val hls = folder.root.resolve("$name.hls.part").apply { writeText("interrupted") }
        val dash = folder.root.resolve("$name.dash-video.hls.part").apply { writeText("interrupted") }
        val source = ResolvedVideoStream(item.url, null, emptyMap())
        val client = offlineClient { request ->
            assertEquals("/source.M4V", request.url.encodedPath)
            response(request, 200, mp4)
        }
        val saved = transferResolvedDesktopMp4(
            ResolvedPlayback(item, source), folder.root, client, PreferredQuality.Auto, NoOpDownloadBandwidthLimiter,
        ) { _, _ -> }
        assertArrayEquals(mp4, saved.readBytes())
        assertFalse(hls.exists())
        assertFalse(dash.exists())
    }

    @Test
    fun strongEtagResumesTheSavedPrefixWithoutLeakingTheSignedUrl() = runBlocking {
        val item = video()
        val requests = mutableListOf<Request>()
        val client = offlineClient { request ->
            requests += request
            val start = request.header("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull()
            if (start == null) response(request, 200, mp4, etag = "\"v1\"", failAfter = 80 * 1024)
            else response(request, 206, mp4.copyOfRange(start, mp4.size), etag = "\"v1\"", range = "bytes $start-${mp4.lastIndex}/${mp4.size}")
        }

        val chunks = mutableListOf<Long>()
        val limiter = object : DownloadBandwidthLimiter {
            override suspend fun throttle(bytes: Long) { chunks += bytes }
        }
        expectFailure { transferDesktopMp4(item, folder.root, client, limiter = limiter) }
        val prefix = desktopMp4PartialSize(item, folder.root)
        assertTrue(prefix > 64 * 1024)
        assertEquals(prefix, chunks.sum())
        assertFalse(folder.root.walkTopDown().filter { it.isFile }.any { it.readBytes().decodeToString().contains(item.url) })

        val saved = transferDesktopMp4(item, folder.root, client, limiter = limiter)
        assertEquals(mp4.size.toLong(), chunks.sum())
        assertTrue(chunks.all { it in 1L..64 * 1024L })
        assertEquals("bytes=$prefix-", requests[1].header("Range"))
        assertEquals("\"v1\"", requests[1].header("If-Range"))
        assertEquals("identity", requests[1].header("Accept-Encoding"))
        assertArrayEquals(mp4, saved.readBytes())
        assertEquals(0L, desktopMp4PartialSize(item, folder.root))
    }

    @Test
    fun changedUrlAndWeakEtagRestartWithoutRange() = runBlocking {
        checkFullRestart("\"v1\"", video("https://media.example.test/changed.mp4?token=new"))
        checkFullRestart("W/\"v1\"", video())
    }

    private suspend fun checkFullRestart(etag: String, resumed: VideoVariant) {
        val directory = folder.newFolder()
        val requests = mutableListOf<Request>()
        val client = offlineClient { request ->
            requests += request
            if (requests.size == 1) response(request, 200, mp4, etag = etag, failAfter = 80 * 1024)
            else response(request, 200, mp4)
        }
        expectFailure { transferDesktopMp4(video(), directory, client) }
        val saved = transferDesktopMp4(resumed, directory, client)
        assertNull(requests[1].header("Range"))
        assertArrayEquals(mp4, saved.readBytes())
    }

    @Test
    fun fullResponseToResumeReplacesThePartial() = runBlocking {
        val replacement = mp4.clone().also { it[40] = 99 }
        val item = video()
        val requests = mutableListOf<Request>()
        val client = offlineClient { request ->
            requests += request
            if (requests.size == 1) response(request, 200, mp4, etag = "\"v1\"", failAfter = 80 * 1024)
            else response(request, 200, replacement, etag = "\"v2\"")
        }
        expectFailure { transferDesktopMp4(item, folder.root, client) }
        val saved = transferDesktopMp4(item, folder.root, client)
        assertTrue(requests[1].header("Range") != null)
        assertArrayEquals(replacement, saved.readBytes())
    }

    @Test
    fun unsafeResumeResponsesCannotPublishCorruptFiles() = runBlocking {
        checkRejectedResume { request, start ->
            response(request, 206, mp4.copyOfRange(start, mp4.size), etag = "\"v1\"", range = "bytes 0-${mp4.lastIndex}/${mp4.size}")
        }
        checkRejectedResume { request, start ->
            response(request, 206, mp4.copyOfRange(start, mp4.lastIndex), etag = "\"v1\"", range = "bytes $start-${mp4.lastIndex}/${mp4.size}")
        }
        checkRejectedResume { request, start ->
            response(request, 206, mp4.copyOfRange(start, mp4.size), etag = "\"v2\"", range = "bytes $start-${mp4.lastIndex}/${mp4.size}")
        }
    }

    private suspend fun checkRejectedResume(resume: (Request, Int) -> Response) {
        val item = video()
        val directory = folder.newFolder()
        var call = 0
        val client = offlineClient { request ->
            call++
            if (call == 1) response(request, 200, mp4, etag = "\"v1\"", failAfter = 80 * 1024)
            else resume(request, request.header("Range")!!.removePrefix("bytes=").removeSuffix("-").toInt())
        }
        expectFailure { transferDesktopMp4(item, directory, client) }
        expectFailure { transferDesktopMp4(item, directory, client) }
        assertFalse(directory.resolve(desktopMp4FileName(item)).exists())
        assertEquals(0L, desktopMp4PartialSize(item, directory))
    }

    @Test
    fun scanOnlyPreviewsTicketsWithPossibleCheckpointsAcrossAllFormats() {
        val name = desktopMp4FileName(video())
        val hd = desktopMp4FileName(video(), PreferredQuality.P720)
        val snapshot = listOf("$name.info", "$name.part", "$name.part.identity.tmp", "$name.hls.offsets", "images.identity")
        fun targets(vararg extra: String) = desktopCheckpointTargets(
            (snapshot + extra).map(folder.root::resolve).toTypedArray(),
        )
        assertTrue(targets().isEmpty())
        assertEquals(setOf(name), targets("$name.part.identity"))
        assertEquals(setOf(hd), targets("$hd.hls.identity"))
        for (format in listOf("dash", "hls")) {
            val video = "$hd.$format-video.hls.identity"
            val audio = "$hd.$format-audio.hls.identity"
            assertEquals(setOf(hd), targets(video))
            assertEquals(setOf(hd), targets(audio))
            assertEquals(setOf(hd), targets(audio, video))
        }
        assertTrue(hd in targets("$hd.hls.identity".uppercase()))
    }

    @Test
    fun pauseReopenAndResumeDownloadsOnlyTheMissingBytes() = runBlocking {
        withTimeout(10_000) {
            val first = CompletableDeferred<Long>()
            val unblock = CountDownLatch(1)
            val requested = mutableListOf<Request>()
            val client = offlineClient { request ->
                requested += request
                if (requested.size == 1) response(request, 200, mp4, etag = "\"v1\"")
                else {
                    val offset = request.header("Range")!!.removePrefix("bytes=").removeSuffix("-").toInt()
                    response(
                        request, 206, mp4.copyOfRange(offset, mp4.size), etag = "\"v1\"",
                        range = "bytes $offset-${mp4.lastIndex}/${mp4.size}",
                    )
                }
            }
            val queue = fixtureDownloads(this, folder.root) { item, directory, quality, limiter, progress ->
                transferDesktopMp4(item, directory, client, quality, limiter) { bytes, total ->
                    progress(bytes, total)
                    if (first.complete(bytes)) check(unblock.await(5, TimeUnit.SECONDS))
                }
            }
            queue.enqueue(video(), "Ветер над заливом")
            val task = queue.tasks.single()
            val received = try {
                first.await().also { queue.pause(task) }
            } finally {
                unblock.countDown()
            }
            task.job.join()
            assertTrue(received in 16L until mp4.size.toLong())
            val restored = fixtureDownloads(this, folder.root) { item, directory, quality, limiter, progress ->
                transferDesktopMp4(item, directory, client, quality, limiter, progress)
            }
            restored.resolveVideos = { _, _ -> listOf(video()) }
            restored.refresh()
            while (restored.tasks.isEmpty()) delay(5)
            val interrupted = restored.tasks.single()
            assertEquals(received, interrupted.savedBytes)
            assertEquals(received to mp4.size.toLong(), interrupted.progress)
            assertEquals(1, requested.size)
            restored.retry(interrupted)
            while (restored.recordings.orEmpty().isEmpty()) delay(5)
            val completed = restored.recordings.orEmpty().single()
            assertEquals(2, requested.size)
            assertEquals("bytes=$received-", requested.last().header("Range"))
            assertTrue(completed.ticket?.complete == true)
            assertEquals("Ветер над заливом", completed.ticket?.title)
            assertArrayEquals(mp4, completed.file.readBytes())
        }
    }

    @Test
    fun simultaneousProgressReadsDoNotHideACommittedPrefix() = runBlocking {
        val item = video()
        val client = offlineClient { request -> response(request, 200, mp4, etag = "\"v1\"", failAfter = 80 * 1024) }
        expectFailure { transferDesktopMp4(item, folder.root, client) }
        val expected = (80 * 1024L) to mp4.size.toLong()
        val start = CompletableDeferred<Unit>()
        val readers = List(8) {
            async(Dispatchers.IO) {
                start.await()
                List(10) { desktopMp4PartialProgress(item, folder.root) }
            }
        }
        start.complete(Unit)
        readers.awaitAll().flatten().forEach { assertEquals(expected, it) }
    }

    @Test
    fun discardRemovesAnInterruptedCheckpoint() = runBlocking {
        val item = video()
        val client = offlineClient { request -> response(request, 200, mp4, etag = "\"v1\"", failAfter = 80 * 1024) }
        expectFailure { transferDesktopMp4(item, folder.root, client) }
        assertTrue(desktopMp4PartialSize(item, folder.root) > 0)
        discardDesktopMp4Partial(item, folder.root)
        assertEquals(0L, desktopMp4PartialSize(item, folder.root))
    }

    @Test
    fun rejectsHtmlAndPreservesAnExistingFinalFile() = runBlocking {
        for ((mime, body) in listOf("text/html" to "<html>sign in</html>".encodeToByteArray(), "video/mp4" to "<html>sign in</html>".encodeToByteArray())) {
            val directory = folder.newFolder()
            expectFailure { transferDesktopMp4(video(), directory, offlineClient { request -> response(request, 200, body, mime = mime) }) }
            assertFalse(directory.resolve(desktopMp4FileName(video())).exists())
        }
        val target = folder.root.resolve(desktopMp4FileName(video())).apply { writeText("keep") }
        var requests = 0
        expectFailure { transferDesktopMp4(video(), folder.root, offlineClient { error("Network used for duplicate").also { requests++ } }) }
        assertEquals(0, requests)
        assertEquals("keep", target.readText())
    }

    private fun desktopMp4PartialSize(item: VideoVariant, directory: File) =
        desktopMp4PartialProgress(item, directory)?.first ?: 0L

    private fun offlineClient(answer: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> answer(chain.request()) })
        .build()

    private fun response(
        request: Request,
        code: Int,
        bytes: ByteArray,
        mime: String = "video/mp4",
        etag: String? = null,
        range: String? = null,
        failAfter: Int? = null,
    ): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("offline")
        .body(body(bytes, mime, failAfter)).apply {
            etag?.let { header("ETag", it) }
            range?.let { header("Content-Range", it) }
        }.build()

    private fun body(bytes: ByteArray, mime: String, failAfter: Int?): ResponseBody = object : ResponseBody() {
        override fun contentType() = mime.toMediaType()
        override fun contentLength() = bytes.size.toLong()
        override fun source() = object : ForwardingSource(Buffer().write(bytes)) {
            private var read = 0L
            override fun read(sink: Buffer, byteCount: Long): Long {
                val remaining = failAfter?.minus(read.toInt())?.toLong()
                if (remaining != null && remaining <= 0L) throw IOException("offline interruption")
                val count = super.read(sink, if (remaining == null) byteCount else minOf(byteCount, remaining))
                if (count > 0) read += count
                return count
            }
        }.buffer()
    }

    private suspend fun expectFailure(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: IOException) { failed = true }
        assertTrue("Expected transfer failure", failed)
    }
}
