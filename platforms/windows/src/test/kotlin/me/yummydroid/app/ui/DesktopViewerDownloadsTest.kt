package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopViewerDownloadsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun video(id: Long) = VideoVariant(
        id = id, animeId = 42, player = "Player", dubbing = "Voice", episode = id.toString(),
        url = "https://media.example.test/$id.mp4?token=private", index = id.toInt(),
        durationSeconds = null, views = 0,
    )

    private fun save(directory: File, video: VideoVariant, contents: String) =
        directory.resolve(desktopMp4FileName(video)).apply { writeText(contents) }

    private suspend fun DesktopDownloads.savedFile(): File = withTimeout(5_000) {
        while (recordings.isNullOrEmpty()) delay(5)
        recordings!!.single().file
    }

    @Test
    fun storageDeletesOneRecordingThenTheTitleWithoutTouchingOtherFiles() = runBlocking {
        val downloads = DesktopDownloads(this, folder.root)
        fun record(video: VideoVariant): File {
            DesktopDownloadTickets.save(folder.root, DesktopDownloadTicket(video, "Title", 1, complete = true))
            return save(folder.root, video, "episode")
        }
        val first = record(video(1))
        val second = record(video(2))
        val other = record(video(3).copy(animeId = 43))
        val legacy = save(folder.root, video(4), "legacy")
        downloads.refresh()
        withTimeout(5_000) { while (downloads.savedTitles.size != 2) delay(5) }
        fun title() = downloads.savedTitles.single { it.anime.id == 42L }
        val opened = title()
        downloads.deleteSaved(opened, 1) { error("delete failed") }
        withTimeout(5_000) { while (downloads.recordings?.size != 3) delay(5) }
        assertFalse(first.exists())
        assertTrue(second.exists())
        downloads.deleteSaved(opened, null) { error("stale confirmation must be ignored") }
        downloads.deleteSaved(title(), null) { error("title deletion failed") }
        withTimeout(5_000) { while (downloads.recordings?.size != 2) delay(5) }
        assertFalse(second.exists())
        assertTrue(other.exists())
        assertTrue(legacy.exists())
        assertEquals(listOf(3L), DesktopDownloadTickets.read(folder.root).map { it.video.id })
    }

    @Test
    fun storageRejectsReplacedFilesAndAnOldViewersConfirmation() = runBlocking {
        val downloads = DesktopDownloads(this, folder.root)
        val file = save(folder.root, video(1), "first")
        DesktopDownloadTickets.save(folder.root, DesktopDownloadTicket(video(1), "Title", 1, complete = true))
        downloads.refresh()
        downloads.savedFile()
        val snapshot = downloads.savedTitles.single()
        file.writeText("a replacement")
        val failed = CompletableDeferred<Unit>()
        downloads.deleteSaved(snapshot, 1) { failed.complete(Unit) }
        withTimeout(5_000) { failed.await() }
        assertEquals("a replacement", file.readText())
        downloads.switchViewer(42)
        downloads.deleteSaved(snapshot, null) { error("stale owner") }
        assertTrue(file.exists())
    }

    @Test
    fun transientFailureLetsAnotherEpisodeFinishThenRefreshesOnlyTheOriginalUrl() = runBlocking {
        val transfers = mutableListOf<Long>()
        val downloads = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
            transfers += item.id
            if (transfers.size == 1) throw java.net.SocketTimeoutException()
            if (item.id == 1L) assertTrue(item.url.endsWith("?fresh"))
            save(directory, item, "completed")
        }
        downloads.resolveVideos = { owner, item ->
            assertEquals(0L, owner)
            assertEquals(1L, item.id)
            listOf(
                item.copy(id = 100),
                item.copy(player = "Mirror"),
                item.copy(url = item.url.substringBefore('?') + "?fresh"),
            )
        }
        downloads.enqueue(video(1))
        downloads.enqueue(video(2))
        withTimeout(7_000) {
            while (downloads.recordings?.size != 2 || downloads.activeCount > 0) delay(5)
        }
        assertEquals(listOf(1L, 2L, 1L), transfers)
        assertTrue(downloads.tasks.isEmpty())
    }

    @Test
    fun automaticRetryPreservesTheOriginalPartialWhenOnlyAnotherVideoIsAvailable() = runBlocking {
        val selected = video(1)
        val partial = folder.root.resolve(desktopMp4FileName(selected) + ".part")
        val transfers = mutableListOf<Long>()
        val downloads = fixtureDownloads(this, folder.root) { item, _, _, _, _ ->
            transfers += item.id
            partial.writeText("resume here")
            throw java.net.SocketTimeoutException()
        }
        downloads.resolveVideos = { _, item -> listOf(item.copy(id = 101), item.copy(playerId = 4)) }
        assertTrue(downloads.enqueue(selected))
        val task = downloads.tasks.single()
        withTimeout(5_000) { task.job.join() }
        assertTrue(task.failed)
        assertEquals(listOf(1L), transfers)
        assertEquals("resume here", partial.readText())
        val saved = DesktopDownloadTickets.read(folder.root).single()
        assertEquals(selected.id, saved.video.id)
        assertEquals(DownloadTaskState.Failed, saved.pendingState)
    }

    @Test
    fun restartResolvesOnlyInterruptedWorkAndNeverReplaysLegacyOrCompletedTickets() = runBlocking {
        val viewer = folder.newFolder("viewer-41")
        fun ticket(id: Long, state: DownloadTaskState?) {
            DesktopDownloadTickets.save(viewer, DesktopDownloadTicket(video(id), "Title", id, pendingState = state))
        }
        ticket(1, null)
        val legacy = viewer.resolve(desktopMp4FileName(video(1)) + ".info")
        legacy.writeText(legacy.readText().replace("\"version\":2", "\"version\":1"))
        val before = legacy.readText()
        assertTrue(before.contains("\"version\":1"))
        ticket(2, DownloadTaskState.Paused)
        ticket(3, DownloadTaskState.Failed)
        ticket(4, DownloadTaskState.Running)
        ticket(5, DownloadTaskState.Queued)
        val ready = save(viewer, video(5), "already finished")
        val partial = viewer.resolve(desktopMp4FileName(video(2)) + ".part").apply { writeText("partial") }
        val resolved = mutableListOf<Long>()
        val downloads = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
            save(directory, item, "completed")
        }
        downloads.resolveVideos = { owner, item ->
            assertEquals(41L, owner)
            assertEquals("", item.url)
            resolved += item.id
            listOf(video(item.id))
        }
        downloads.switchViewer(41)
        withTimeout(5_000) {
            while (downloads.recordings?.size != 2 || downloads.activeCount > 0) delay(5)
        }
        downloads.refresh()
        assertEquals(listOf(4L), resolved)
        assertEquals(listOf(1L, 2L), downloads.tasks.filter { it.paused }.map { it.video.id })
        assertEquals(3L, downloads.tasks.single { it.failed }.video.id)
        assertEquals("already finished", ready.readText())
        assertEquals("partial", partial.readText())
        assertEquals(before, legacy.readText())
    }

    @Test
    fun switchingBeforeTheFirstScanRequiresManualResumeOnReturn() = runBlocking {
        withTimeout(5_000) {
            val directory = folder.newFolder("viewer-41")
            DesktopDownloadTickets.save(
                directory, DesktopDownloadTicket(video(1), "Title", 1, pendingState = DownloadTaskState.Running),
            )
            val partial = directory.resolve(desktopMp4FileName(video(1)) + ".part").apply { writeText("partial") }
            val resolved = mutableListOf<Long>()
            val transferred = mutableListOf<Long>()
            val downloads = fixtureDownloads(this, folder.root) { item, target, _, _, _ ->
                transferred += item.id
                save(target, item, "completed")
            }
            downloads.resolveVideos = { owner, item ->
                resolved += owner
                listOf(video(item.id))
            }
            DesktopDownloadLocks.updatesFor(directory).withLock {
                downloads.switchViewer(41)
                yield()
                assertTrue(downloads.tasks.isEmpty())
                downloads.switchViewer(52)
                downloads.savedTitlesFor(52)
                assertTrue(downloads.tasks.isEmpty())
                downloads.switchViewer(41)
            }
            downloads.savedTitlesFor(41)
            val task = downloads.tasks.single()
            assertTrue(task.paused)
            assertFalse(task.autoResume)
            assertTrue(resolved.isEmpty())
            assertTrue(transferred.isEmpty())
            assertEquals(DownloadTaskState.Paused, DesktopDownloadTickets.read(directory).single().pendingState)
            assertEquals("partial", partial.readText())

            downloads.retry(task)
            assertEquals("completed", downloads.savedFile().readText())
            assertEquals(listOf(41L), resolved)
            assertEquals(listOf(1L), transferred)
        }
    }

    private fun seedGuestTickets() {
        fun ticket(id: Long, state: DownloadTaskState?) {
            DesktopDownloadTickets.save(folder.root, DesktopDownloadTicket(video(id), "Title", id, pendingState = state))
        }
        // The first three are eligible for automatic resume until the guest switches away.
        ticket(1, DownloadTaskState.Queued)
        ticket(2, DownloadTaskState.Running)
        ticket(3, DownloadTaskState.Interrupted)
        ticket(4, DownloadTaskState.Failed)
        ticket(5, DownloadTaskState.Paused)
        ticket(6, null) // Legacy ticket
        ticket(7, DownloadTaskState.Running) // A completed file already exists for this ticket.
    }

    @Test
    fun replacementQueueWaitsForGuestPauseEvenWhenTheInitialScanWasBlocked() = runBlocking {
        withTimeout(5_000) {
            seedGuestTickets()
            val published = save(folder.root, video(7), "published")
            val downloads = DesktopDownloads(this, folder.root)
            val reopened = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> throw AssertionError("Unexpected transfer") }
            reopened.resolveVideos = { _, _ -> throw AssertionError("Unexpected resolution") }
            DesktopDownloadLocks.updatesFor(folder.root).withLock {
                downloads.refresh()
                yield()
                downloads.switchViewer(41)
                reopened.refresh()
                yield()
            }
            reopened.savedTitlesFor(0)
            assertEquals(published, reopened.recordings!!.single().file)
            assertEquals(listOf(1L, 2L, 3L, 5L, 6L), reopened.tasks.filter { it.paused }.map { it.video.id })
            assertEquals(4L, reopened.tasks.single { it.failed }.video.id)
            assertTrue(reopened.tasks.none { it.autoResume })
            assertEquals(
                listOf(
                    DownloadTaskState.Paused, DownloadTaskState.Paused, DownloadTaskState.Paused,
                    DownloadTaskState.Failed, DownloadTaskState.Paused, null, DownloadTaskState.Running,
                ),
                DesktopDownloadTickets.read(folder.root).map { it.pendingState },
            )
        }
    }

    @Test
    fun incompleteScanRecoversOnlyTheTicketThatWasPreviouslyUnreadable() = runBlocking {
        val missing = folder.root.resolve(desktopMp4FileName(video(2)) + ".info")
        val directory = object : File(folder.root.path) {
            override fun listFiles(): Array<File> {
                val listed = checkNotNull(super.listFiles())
                // A directory listing can outlive a file during a replacement.
                return if (missing.exists()) listed else listed + missing
            }
        }
        fun pause(id: Long) = DesktopDownloadTickets.save(
            directory, DesktopDownloadTicket(video(id), "Title", id, pendingState = DownloadTaskState.Paused),
        )
        val downloads = fixtureDownloads(this, directory) { _, _, _, _, _ -> error("Unexpected transfer") }
        suspend fun refresh() {
            val done = CompletableDeferred<Unit>()
            downloads.refresh { done.complete(Unit) }
            withTimeout(5_000) { done.await() }
        }
        pause(1)
        refresh()
        val first = downloads.tasks.single()
        pause(2)
        refresh()
        assertEquals(listOf(1L, 2L), downloads.tasks.map { it.video.id })
        assertTrue(downloads.tasks.first() === first)
        assertTrue(downloads.tasks.all { it.paused })
    }

    @Test
    fun ticketsUnavailableDuringViewerChangeStayPausedWhenTheDirectoryReturns() = runBlocking {
        withTimeout(5_000) {
            val directory = folder.newFile("viewer-41")
            val downloads = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> throw AssertionError("Unexpected transfer") }
            downloads.resolveVideos = { _, _ -> throw AssertionError("Unexpected resolution") }
            downloads.switchViewer(41)
            downloads.savedTitlesFor(41)
            assertNull(downloads.recordings)
            downloads.switchViewer(52)
            val updates = DesktopDownloadLocks.updatesFor(directory)
            updates.withLock {
                assertTrue(directory.delete())
                assertTrue(directory.mkdir())
                DesktopDownloadTickets.save(
                    directory, DesktopDownloadTicket(video(1), "Title", 1, pendingState = DownloadTaskState.Running),
                )
            }
            downloads.switchViewer(41)
            downloads.savedTitlesFor(41)
            assertTrue(downloads.tasks.single().paused)
            assertFalse(downloads.tasks.single().autoResume)
            updates.withLock {
                assertEquals(DownloadTaskState.Paused, DesktopDownloadTickets.read(directory).single().pendingState)
            }
        }
    }

    @Test
    fun switchingBeforeAResolverIsAvailableRevokesInterruptedTicketsAcrossRestart() = runBlocking {
        val directory = folder.newFolder("viewer-41")
        DesktopDownloadTickets.save(
            directory, DesktopDownloadTicket(video(1), "Title", 1, pendingState = DownloadTaskState.Running),
        )
        val downloads = DesktopDownloads(this, folder.root)
        downloads.switchViewer(41)
        downloads.savedTitlesFor(41)
        val interrupted = downloads.tasks.single()
        assertTrue(interrupted.autoResume)
        downloads.pause(interrupted)
        assertTrue(interrupted.autoResume)
        downloads.switchViewer(0)
        assertFalse(interrupted.autoResume)
        assertTrue(downloads.tasks.isEmpty())

        val resolved = mutableListOf<Long>()
        val reopened = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> error("Unexpected transfer") }
        reopened.resolveVideos = { _, item ->
            resolved += item.id
            listOf(video(item.id))
        }
        reopened.switchViewer(41)
        reopened.savedTitlesFor(41)
        assertTrue(reopened.tasks.single().paused)
        assertFalse(reopened.tasks.single().autoResume)
        assertTrue(resolved.isEmpty())
        assertEquals(DownloadTaskState.Paused, DesktopDownloadTickets.read(directory).single().pendingState)
    }

    @Test
    fun aRecordingPublishedDuringPauseWinsOverThePendingTicket() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val downloads = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                save(directory, item, "completed")
            }
        }
        downloads.enqueue(video(1))
        withTimeout(5_000) { started.await() }
        val task = downloads.tasks.single()
        downloads.pause(task)
        assertEquals("completed", downloads.savedFile().readText())
        assertTrue(downloads.tasks.isEmpty())
        downloads.pause(task)
        assertTrue(task.released)
        assertFalse(task.paused)
        val reopened = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> error("Duplicate transfer") }
        reopened.resolveVideos = { _, _ -> error("Already downloaded") }
        reopened.refresh()
        reopened.savedTitlesFor(0)
        assertTrue(reopened.tasks.isEmpty())
        assertEquals("completed", reopened.savedFile().readText())
    }

    @Test
    fun manualPauseAndFailureSurviveProcessExitWithoutPersistingTheMediaUrl() {
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val downloads = fixtureDownloads(this, folder.root) { item, _, _, _, _ ->
                if (item.id == 1L) {
                    started.complete(Unit)
                    awaitCancellation()
                }
                throw IOException(item.url)
            }
            downloads.enqueue(video(1))
            downloads.enqueue(video(2))
            withTimeout(5_000) { started.await() }
            downloads.pause(downloads.tasks.first())
        }
        val tickets = DesktopDownloadTickets.read(folder.root).associateBy { it.video.id }
        assertEquals(DownloadTaskState.Paused, tickets.getValue(1).pendingState)
        assertEquals(DownloadTaskState.Failed, tickets.getValue(2).pendingState)
        assertTrue(tickets.values.all { it.video.url.isEmpty() })
        assertTrue(folder.root.listFiles()!!.filter { it.extension == "info" }.none { "private" in it.readText() })
    }

    @Test
    fun identicalEpisodesHaveIndependentFilesAndOnlyGuestsSeeLegacyDownloads() {
        val episode = video(1)
        val legacy = save(folder.root, episode, "legacy")
        val saved = mutableListOf<File>()
        runBlocking {
            val downloads = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                save(directory, item, "copy ${saved.size}").also { saved.add(it) }
            }
            downloads.refresh()
            assertEquals(legacy, downloads.savedFile())
            val guestRecording = downloads.recordings!!.single()
            for (id in listOf(101L, 202L)) {
                downloads.switchViewer(id)
                assertTrue(downloads.recordings!!.isEmpty())
                downloads.enqueue(episode)
                assertEquals(downloads.savedFile(), saved.last())
                assertFalse(downloads.owns(guestRecording))
                val current = downloads.recordings!!.single()
                assertTrue(downloads.owns(current))
                assertEquals(saved.last(), current.file)
            }
            downloads.switchViewer(0)
            assertEquals(legacy, downloads.savedFile())
            assertEquals("legacy", legacy.readText())
        }
        assertEquals(2, saved.map { it.parentFile }.distinct().size)
        for ((index, id) in listOf(101L, 202L).withIndex()) {
            val reopened = runBlocking {
                fixtureDownloads(this, folder.root) { _, _, _, _, _ -> throw AssertionError("Unexpected transfer") }.also {
                    it.switchViewer(id)
                    it.enqueue(episode)
                }
            }
            assertEquals(saved[index], reopened.recordings!!.single().file)
            assertEquals("copy $index", saved[index].readText())
        }
    }

    private inner class DelayedCleanup {
        val started = mutableListOf<File>()
        val first = CompletableDeferred<(Long, Long) -> Unit>()
        val finishCleanup = CompletableDeferred<Unit>()

        fun queue(scope: CoroutineScope) = fixtureDownloads(scope, folder.root) { item, directory, _, _, progress ->
            started.add(directory)
            if (started.size == 1) {
                val partial = directory.resolve("YummyDroid-test.part").apply { writeText("partial") }
                progress(12, 100)
                first.complete(progress)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        withTimeout(5_000) { finishCleanup.await() }
                        partial.delete()
                    }
                }
            }
            assertFalse(directory.resolve("YummyDroid-test.part").exists())
            save(directory, item, "complete")
        }
    }

    @Test
    fun switchingPausesActiveAndWaitingTasksAndDoesNotBlockAnotherViewerDuringCleanup() = runBlocking {
        withTimeout(5_000) {
            val cleanup = DelayedCleanup()
            val downloads = cleanup.queue(this)
            downloads.switchViewer(1)
            downloads.enqueue(video(1))
            downloads.enqueue(video(2))
            val oldProgress = cleanup.first.await()
            val previous = downloads.tasks
            downloads.switchViewer(1)
            assertEquals(2, downloads.activeCount)
            downloads.switchViewer(2)
            try {
                assertEquals(0, downloads.activeCount)
                assertTrue(downloads.tasks.isEmpty())
                assertTrue(previous.all { it.job.isCancelled && it.paused })
                downloads.retry(previous.first())
                downloads.cancel(previous.last())
                assertTrue(downloads.tasks.isEmpty())
                downloads.enqueue(video(1))
                val second = downloads.savedFile()
                assertEquals(cleanup.started.last(), second.parentFile)
                assertTrue(cleanup.started.first() != second.parentFile)
                downloads.switchViewer(1)
                assertEquals(previous, downloads.tasks)
                assertEquals(0, downloads.activeCount)
                assertTrue(downloads.recordings!!.isEmpty())
                oldProgress(99, 100)
                assertEquals(12L to 100L, previous.first().progress)
                downloads.cancel(previous.last())
                downloads.retry(previous.first())
                assertEquals(1, downloads.activeCount)
                assertNull(downloads.tasks.single().progress)
            } finally {
                cleanup.finishCleanup.complete(Unit)
            }
            val restarted = downloads.savedFile()
            assertEquals(cleanup.started.first(), restarted.parentFile)
            assertEquals(3, cleanup.started.size)
            assertTrue(downloads.tasks.isEmpty())
        }
    }

    @Test
    fun inaccessibleViewerDirectoryCannotFallBackToGuestFiles() {
        val legacy = save(folder.root, video(1), "legacy")
        val blocked = folder.newFile("viewer-101").apply { writeText("not a directory") }
        val downloads = runBlocking {
            fixtureDownloads(this, folder.root) { _, _, _, _, _ -> throw AssertionError("Unexpected transfer") }.also {
                it.switchViewer(101)
                it.enqueue(video(1))
            }
        }
        assertNull(downloads.recordings)
        assertTrue(downloads.tasks.single().failed)
        assertEquals("legacy", legacy.readText())
        assertEquals("not a directory", blocked.readText())
    }

    @Test
    fun failedItemsStayWithTheirOwnerAndCannotBeRetriedFromAnotherViewer() = runBlocking {
        var attempts = 0
        val downloads = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
            if (attempts++ == 0) throw IOException(item.url)
            save(directory, item, "complete")
        }
        downloads.switchViewer(101)
        downloads.enqueue(video(1))
        val failed = downloads.tasks.single()
        failed.job.join()
        downloads.switchViewer(0)
        downloads.retry(failed)
        downloads.cancel(failed)
        assertTrue(downloads.tasks.isEmpty())
        downloads.switchViewer(101)
        assertEquals(failed, downloads.tasks.single())
        assertTrue(failed.failed)
        assertFalse(failed.paused)
        downloads.retry(failed)
        assertEquals("complete", downloads.savedFile().readText())
        assertEquals(2, attempts)
    }

    @Test
    fun slowGuestScanCannotPublishAfterLogin() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val root = object : File(folder.root.path) {
            override fun listFiles(): Array<File>? {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                return super.listFiles()
            }
        }
        save(root, video(1), "legacy")
        val downloads = runBlocking {
            val queue = fixtureDownloads(this, root) { item, directory, _, _, _ -> save(directory, item, "private") }
            try {
                queue.refresh()
                withTimeout(5_000) { started.await() }
                queue.switchViewer(101)
                queue.enqueue(video(2))
                assertEquals("private", queue.savedFile().readText())
            } finally {
                release.countDown()
            }
            queue
        }
        assertEquals("private", downloads.recordings!!.single().file.readText())
    }
}
