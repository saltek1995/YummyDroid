package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDownloadsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun video(id: Long) = VideoVariant(
        id = id, animeId = 42, player = "Player", dubbing = "Voice", episode = id.toString(),
        url = "https://media.example.test/$id.mp4?token=private", index = id.toInt(),
        durationSeconds = null, views = 0,
    )

    private fun save(video: VideoVariant, directory: File): File =
        directory.resolve(desktopMp4FileName(video)).apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun desktopTasksKeepQueueActionsForPreparingSwitchedAndFailedDownloads() {
        val task = DesktopDownloads.Task(video(1))
        assertEquals(DownloadQueueState.Queued, task.queueState)
        task.report(42L, 0L)
        assertEquals(DownloadQueueState.Running, task.queueState)
        task.stop(DownloadTaskState.Paused)
        task.switched = true
        assertEquals(DownloadQueueState.Paused, task.queueState)
        task.report(100L, 100L)
        assertEquals(42L to 0L, task.progress)
        task.switched = false
        task.stop(DownloadTaskState.Failed, InvalidHlsMedia(IOException("invalid media")))
        assertEquals(DownloadQueueState.Failed, task.queueState)
    }

    @Test
    fun exportOnlyCopiesNewRecordingsToTheActiveViewersChosenFolder() = runBlocking {
        val destination = folder.newFolder("export")
        val media = folder.newFolder("recordings")
        val bytes = ByteArray(300_000) { it.toByte() }
        val queue = fixtureDownloads(this, media) { item, directory, _, _, _ ->
            directory.resolve(desktopMp4FileName(item)).apply { writeBytes(bytes) }
        }
        val settings = DesktopPreferences()
        val state = DesktopState(this, DesktopCatalog(), DesktopShelf(folder.newFolder()), DesktopPlayback(), queue, settings)
        suspend fun record(id: Long) {
            assertTrue(queue.enqueue(video(id), "Title"))
            queue.tasks.single().job.join()
            assertTrue(media.resolve(desktopMp4FileName(video(id))).isFile)
        }
        settings.exportFolder(42L).select(destination)
        record(1)
        assertTrue(destination.listFiles().orEmpty().isEmpty())
        settings.exportFolder(null).select(destination)
        record(2)
        val file = destination.listFiles().orEmpty().single()
        assertTrue(file.name.startsWith("Title - ") && file.extension == "mp4")
        assertTrue(file.readBytes().contentEquals(bytes))
        settings.exportFolder(null).select(null)
        record(3)
        assertEquals(listOf(file), destination.listFiles().orEmpty().toList())
        assertNull(state.message)
        val disconnected = folder.newFolder("unmounted")
        settings.exportFolder(null).select(disconnected)
        assertTrue(disconnected.delete())
        record(4)
        assertTrue(state.message.orEmpty().isNotBlank())
        assertTrue(queue.tasks.isEmpty())
    }

    @Test
    fun readingBeforeFirstDownloadDoesNotCreateTheDirectory() {
        val directory = folder.root.resolve("YummyDroid")
        val downloads = runBlocking {
            DesktopDownloads(this, directory).also { it.refresh() }
        }
        assertEquals(emptyList<DesktopDownloads.Recording>(), downloads.recordings)
        assertFalse(directory.exists())
    }

    @Test
    fun listsOnlyCompletedAppFilesAndSkipsExistingTargets() {
        val saved = save(video(1), folder.root)
        folder.newFile("YummyDroid-42-2.mp4") // Empty
        folder.newFile("YummyDroid-3.part").writeText("partial")
        folder.newFile("YummyDroid-other.mp4").writeText("other")
        folder.newFile("movie.mp4").writeText("movie")
        folder.newFolder("YummyDroid-42-4.mp4")
        val downloads = runBlocking {
            val queue = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> throw AssertionError("Unexpected transfer") }
            queue.refresh()
            queue.enqueue(video(1))
            queue.enqueue(video(2).copy(player = "Yummy", url = "https://yummyplayer.me/player/42/2"))
            queue
        }
        val recording = downloads.recordings!!.single()
        assertEquals(saved, recording.file)
        assertEquals(3L, recording.bytes)
        assertTrue(downloads.tasks.isEmpty())
    }

    @Test
    fun batchAdmissionSkipsAmbiguousFilesAndRepeatedEpisodesAcrossPlayersOfOneVoice() {
        val transfers = mutableListOf<Long>()
        runBlocking {
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                transfers += item.id
                save(item, directory)
            }
            val candidates = listOf(
                video(2).copy(episode = "01.0"), video(1), video(1),
                video(3), video(3).copy(episode = "4"),
                video(5).copy(episode = "1", playerId = 15),
                video(6).copy(animeId = 123),
                video(7).copy(episode = "1", dubbing = "Another voice"),
            )
            val batch = queue.enqueuePlan(fixturePlan(candidates), candidates)
            assertEquals(2, batch.value.total)
            assertEquals(0, queue.enqueuePlan(fixturePlan(candidates), candidates).value.total)
            queue.tasks.forEach { it.job.join() }
            assertEquals(DownloadTaskState.Completed, batch.value.state)
            assertEquals(2, batch.value.completed)
        }
        assertEquals(listOf(1L, 7L), transfers.sorted())
    }

    @Test
    fun batchTracksFailureAndReplacesItWhenTheSameTicketIsRetried() = runBlocking {
        var fail = true
        val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
            if (item.id == 2L && fail) throw me.yummydroid.app.data.downloadHttpFailure(403)
            save(item, directory)
        }
        val candidates = listOf(video(1), video(2))
        val batch = queue.enqueuePlan(fixturePlan(candidates), candidates)
        queue.tasks.forEach { it.job.join() }
        assertEquals(DownloadTaskState.Failed, batch.value.state)
        assertEquals(1, batch.value.completed)
        assertEquals(1, batch.value.failed)
        assertEquals(403, queue.tasks.single().httpStatus)
        fail = false
        queue.retry(queue.tasks.single())
        queue.tasks.single().job.join()
        assertEquals(DownloadTaskState.Completed, batch.value.state)
        assertEquals(0, batch.value.failed)
        assertEquals(2, batch.value.completed)
        assertTrue(queue.tasks.isEmpty())
    }

    @Test
    fun cancellingActiveAndWaitingTasksAdvancesInOrderAndSkipsDuplicates() {
        val started = mutableListOf<Long>()
        val firstProgress = CompletableDeferred<Unit>()
        val downloads = runBlocking {
            withTimeout(5_000) {
                val queue = fixtureDownloads(this, folder.root) { video, directory, _, _, progress ->
                    started.add(video.id)
                    if (video.id == 1L) {
                        progress(128, -1)
                        firstProgress.complete(Unit)
                        awaitCancellation()
                    }
                    save(video, directory)
                }
                queue.enqueue(video(1))
                queue.enqueue(video(1).copy(url = "https://media.example.test/1.mp4?token=renewed"))
                queue.enqueue(video(2))
                queue.enqueue(video(3))
                queue.enqueue(video(4))
                firstProgress.await()
                assertEquals(4, queue.activeCount)
                assertEquals(listOf(1L), started)
                assertEquals(128L to -1L, queue.tasks.first().progress)
                assertNull(queue.tasks[1].progress)
                queue.cancel(queue.tasks[1])
                queue.cancel(queue.tasks.first())
                queue
            }
        }
        assertEquals(listOf(1L, 3L, 4L), started)
        assertEquals(0, downloads.activeCount)
        assertEquals(
            setOf("YummyDroid-42-3.mp4", "YummyDroid-42-4.mp4"),
            downloads.recordings!!.map { it.file.name }.toSet(),
        )
    }

    @Test
    fun failureLeavesARetryableItemWithoutBlockingTheNextDownload() {
        var attempts = 0
        val downloads = runBlocking {
            val queue = fixtureDownloads(this, folder.root) { video, directory, _, _, _ ->
                if (attempts++ == 0) throw IOException(video.url)
                save(video, directory)
            }
            queue.enqueue(video(1))
            queue.enqueue(video(2))
            queue.tasks.last().job.join()
            assertEquals(0, queue.activeCount)
            val failed = queue.tasks.single()
            assertTrue(failed.failed)
            assertEquals("YummyDroid-42-1.mp4", failed.name)
            queue.enqueue(failed.video)
            queue
        }
        assertEquals(3, attempts)
        assertTrue(downloads.tasks.isEmpty())
        assertEquals(2, downloads.recordings!!.size)
    }
}
