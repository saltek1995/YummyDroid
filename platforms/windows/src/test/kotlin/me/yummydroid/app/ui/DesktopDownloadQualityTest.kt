package me.yummydroid.app.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.hasDownloadedQuality
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDownloadQualityTest {
    @get:Rule val folder = TemporaryFolder()
    private val video = VideoVariant(
        id = 882, animeId = 731, player = "Player", playerId = 17, dubbing = "Studio", episode = "1", index = 1,
        url = "https://quality.example.test/1.mp4", durationSeconds = null, views = 0,
    )
    private val videos = listOf(video)
    private fun plan(quality: PreferredQuality, missing: Boolean = false) =
        fixturePlan(videos, quality).copy(onlyMissing = missing)

    private fun CoroutineScope.localQueue(requests: MutableList<PreferredQuality>) =
        DesktopDownloads(this, folder.root, resolveStream = { item, quality ->
            ResolvedVideoStream(item.url, "video/mp4", emptyMap(), selectedVideoHeight = quality.height)
        }) { playback, directory, quality, limiter, report ->
            val payload = ByteArray(128) { (quality.height ?: 0).toByte() }
            byteArrayOf(0, 0, 0, 24).copyInto(payload)
            "ftypisom".encodeToByteArray().copyInto(payload, 4)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                requests += quality
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("offline")
                    .body(payload.toResponseBody("video/mp4".toMediaType())).build()
            }.build()
            transferResolvedDesktopMp4(playback, directory, client, quality, limiter, report)
        }

    private suspend fun DesktopDownloads.scan() {
        refresh()
        savedTitlesFor(0L)
    }

    private suspend fun DesktopDownloads.download(quality: PreferredQuality) {
        val batch = enqueuePlan(plan(quality), videos)
        assertEquals(1, batch.value.total)
        tasks.forEach { it.job.join() }
        assertEquals(DownloadTaskState.Completed, batch.value.state)
        savedTitlesFor(0L)
    }

    @Test
    fun explicitQualitiesAreSeparateFilesAndOnlyTheConfirmedCopyIsDeleted() = runBlocking {
        val requests = mutableListOf<PreferredQuality>()
        val queue = localQueue(requests)
        queue.download(PreferredQuality.P480)
        val low = queue.recordings!!.single()
        val original = low.file.readBytes()
        val mirror = video.copy(id = 883, player = "Mirror", playerId = 18, episode = "01")
        val other = mirror.copy(id = 884, dubbing = "Another")
        val catalog = queue.downloadCatalog(video.animeId, listOf(mirror, other))
        assertTrue(catalog.first().hasDownloadedQuality(PreferredQuality.P480))
        assertFalse(catalog.last().isOfflineAvailable)
        assertEquals(0, queue.enqueuePlan(plan(PreferredQuality.P480, missing = true), videos).value.total)
        queue.download(PreferredQuality.P720)
        queue.download(PreferredQuality.P720)
        assertEquals(listOf(PreferredQuality.P480, PreferredQuality.P720), requests)
        assertTrue(original.contentEquals(low.file.readBytes()))

        val reopened = localQueue(requests)
        reopened.scan()
        val title = reopened.savedTitles.single()
        assertEquals(1, title.downloadedVideos.size)
        assertEquals(setOf("480p", "720p"), title.files.map { it.qualityTitle }.toSet())
        assertEquals(256L, title.totalBytes)
        val high = checkNotNull(reopened.downloadedEpisode(video, PreferredQuality.P720))
        assertEquals(high.file.absolutePath, high.checkedRecordingPath())
        assertEquals(low.file, reopened.downloadedEpisode(video, PreferredQuality.P480)?.file)
        assertNull(high.copy(file = low.file).checkedRecordingPath())
        assertFalse(low.file == high.file)
        assertTrue(DesktopDownloadTickets.read(folder.root).all { it.complete })
        reopened.deleteSaved(title, video.id, high.offlineVideo()!!.localPlaybackUrl) { error("Delete failed") }
        withTimeout(5_000) { while (reopened.recordings?.size != 1) delay(5) }
        assertFalse(high.file.exists())
        assertTrue(original.contentEquals(low.file.readBytes()))
        assertEquals(PreferredQuality.P480, DesktopDownloadTickets.read(folder.root).single().quality)
    }

    @Test
    fun unlabelledFileIsPreservedWhenMissingFilterIsDisabled() = runBlocking {
        val old = folder.root.resolve(desktopMp4FileName(video)).apply { writeText("legacy") }
        val requests = mutableListOf<PreferredQuality>()
        val queue = localQueue(requests)
        queue.scan()
        assertEquals(0, queue.enqueuePlan(plan(PreferredQuality.P720, missing = true), videos).value.total)
        queue.download(PreferredQuality.P720)
        assertEquals(listOf(PreferredQuality.P720), requests)
        assertEquals("legacy", old.readText())
        assertFalse(folder.root.resolve(old.name + ".info").exists())
        assertEquals(2, queue.recordings!!.size)
        assertEquals(PreferredQuality.P720, queue.recordings!!.single { it.file != old }.ticket?.quality)
    }

    @Test
    fun oldExplicitTicketRemainsPlayableAndIsRecognisedOnlyAtItsRecordedQuality() = runBlocking {
        val old = DesktopDownloadTicket(video, "Title", 1, complete = true, quality = PreferredQuality.P480, legacyName = true)
        DesktopDownloadTickets.save(folder.root, old)
        val media = folder.root.resolve(old.mediaName).apply { writeText("legacy 480p") }
        val label = folder.root.resolve(old.mediaName + ".info")
        val original = label.readText()
        val requests = mutableListOf<PreferredQuality>()
        val queue = localQueue(requests)
        queue.scan()
        assertEquals(media.absolutePath, queue.recordings!!.single().checkedRecordingPath())
        queue.download(PreferredQuality.P480)
        queue.download(PreferredQuality.P720)
        assertEquals(listOf(PreferredQuality.P720), requests)
        assertEquals(original, label.readText())
        assertEquals("legacy 480p", media.readText())
        assertEquals(2, DesktopDownloadTickets.read(folder.root).size)
        assertEquals(media, queue.downloadedEpisode(video, PreferredQuality.P480)?.file)
    }

    @Test
    fun restoredLegacyTransferUsesTheOriginalPathAndRetainsItsRequestedHeight() = runBlocking {
        val pending = DesktopDownloadTicket(
            video, "Title", 1, quality = PreferredQuality.P480, pendingState = DownloadTaskState.Paused, legacyName = true,
        )
        DesktopDownloadTickets.save(folder.root, pending)
        val requests = mutableListOf<PreferredQuality>()
        val queue = localQueue(requests)
        queue.resolveVideos = { _, _ -> videos }
        queue.scan()
        val restored = queue.tasks.single()
        assertTrue(restored.paused)
        assertFalse(queue.enqueue(video))
        assertEquals(0, queue.enqueuePlan(plan(PreferredQuality.P720), videos).value.total)
        queue.retry(restored)
        queue.tasks.single().job.join()
        queue.savedTitlesFor(0L)
        assertEquals(listOf(PreferredQuality.P480), requests)
        assertEquals(pending.mediaName, queue.recordings!!.single().file.name)
        assertTrue(DesktopDownloadTickets.read(folder.root).single().complete)
    }

    @Test
    fun renamedTicketCannotValidateAnotherQualityOrOverwriteItsMedia() = runBlocking {
        val lower = DesktopDownloadTicket(video, "Title", 1, complete = true, quality = PreferredQuality.P480)
        DesktopDownloadTickets.save(folder.root, lower)
        val name = desktopMp4FileName(video, PreferredQuality.P720)
        val media = folder.root.resolve(name).apply { writeText("keep") }
        val label = folder.root.resolve(lower.mediaName + ".info").copyTo(folder.root.resolve("$name.info"))
        val original = label.readText()
        val queue = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> error("Unexpected transfer") }
        queue.scan()
        assertNull(queue.recordings!!.single().ticket)
        val batch = queue.enqueuePlan(plan(PreferredQuality.P720), videos)
        queue.tasks.single().job.join()
        assertEquals(DownloadTaskState.Failed, batch.value.state)
        assertEquals(original, label.readText())
        assertEquals("keep", media.readText())
        assertEquals(PreferredQuality.P480, DesktopDownloadTickets.read(folder.root).single().quality)
    }

    @Test
    fun cancellingAnUpgradeClearsOnlyItsOwnPartsAndReservation() = runBlocking {
        val requests = mutableListOf<PreferredQuality>()
        localQueue(requests).download(PreferredQuality.P480)
        val started = CompletableDeferred<Unit>()
        val queue = fixtureDownloads(this, folder.root) { item, directory, quality, _, _ ->
            directory.resolve(desktopMp4FileName(item, quality) + ".part").writeText("incomplete")
            started.complete(Unit)
            awaitCancellation()
        }
        queue.scan()
        val original = queue.recordings!!.single()
        queue.enqueuePlan(plan(PreferredQuality.P720), videos)
        withTimeout(5_000) { started.await() }
        val task = queue.tasks.single()
        assertEquals(0, queue.enqueuePlan(plan(PreferredQuality.P480), videos).value.total)
        queue.cancel(task)
        withTimeout(5_000) { while (folder.root.resolve(task.name + ".info").exists()) delay(5) }
        assertFalse(folder.root.resolve(task.name + ".part").exists())
        assertTrue(queue.queued(video.animeId).isEmpty())
        assertTrue(original.file.isFile)
        assertEquals(PreferredQuality.P480, DesktopDownloadTickets.read(folder.root).single().quality)
    }

    @Test
    fun aWriterReturningAnOlderFileCannotPublishItAsTheRequestedHeight() = runBlocking {
        val old = folder.root.resolve(desktopMp4FileName(video)).apply { writeText("legacy") }
        val queue = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> old }
        queue.scan()
        val batch = queue.enqueuePlan(plan(PreferredQuality.P720), videos)
        queue.tasks.single().job.join()
        assertEquals(DownloadTaskState.Failed, batch.value.state)
        assertEquals(0, batch.value.completed)
        assertFalse(DesktopDownloadTickets.read(folder.root).single().complete)
        assertEquals("legacy", old.readText())
    }
}
