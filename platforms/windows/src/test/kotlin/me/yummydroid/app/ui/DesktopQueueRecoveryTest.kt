package me.yummydroid.app.ui

import com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption.READ
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopQueueRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val episodes = (1L..2L).map { id ->
        VideoVariant(
            id = id, animeId = 78, episode = id.toString(), index = id.toInt(), player = "Local", dubbing = "Studio",
            url = "https://media.example.test/$id.mp4", durationSeconds = null, views = 0,
        )
    }

    @Test
    fun closingBeforeTheFirstTicketWriteKeepsTheWholeAcceptedPlan() = runBlocking {
        val restored = closeBeforeWriting().tasks
        assertEquals(episodes.map { it.id }.sorted(), restored.map { it.video.id }.sorted())
        assertTrue(restored.all { it.autoResume && it.quality == PreferredQuality.P720 })
    }

    @Test
    fun cancellingAnAcceptedEpisodeBeforeItsFirstWriteSurvivesImmediateExit() = runBlocking {
        val restored = closeBeforeWriting { queue -> queue.cancel(queue.tasks.last()) }
        assertOnlyFirstMayResume(restored)
    }

    @Test
    fun slowDiskCannotLetCloseOvertakeTheAcceptedBatchOrItsCancellation() = runBlocking {
        val session = Job(coroutineContext[Job])
        val queue = fixtureDownloads(CoroutineScope(coroutineContext + session), folder.root) { _, _, _, _, _ ->
            error("Must not start a transfer while waiting to save the plan")
        }
        val flushing = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        val close = desktopExit(session, persist = { check(flushing.complete(Unit)) }) { check(exited.complete(Unit)) }
        try {
            withTimeout(15_000) {
                DesktopDownloadLocks.updatesFor(folder.root).withLock {
                    queue.enqueuePlan(fixturePlan(episodes, PreferredQuality.P720), episodes)
                    queue.cancel(queue.tasks.last())
                    close()
                    flushing.await()
                    close()
                    delay(5_250)
                    assertFalse(exited.isCompleted, "Exited before pending decisions reached disk")
                }
                exited.await()
                assertTrue(session.isCompleted)
                assertOnlyFirstMayResume(reopen())
            }
        } finally {
            session.cancelAndJoin()
        }
    }

    private suspend fun CoroutineScope.closeBeforeWriting(
        beforeClose: (DesktopDownloads) -> Unit = {},
    ): DesktopDownloads {
        val session = Job(coroutineContext[Job])
        val queue = fixtureDownloads(CoroutineScope(coroutineContext + session), folder.root) { _, _, _, _, _ ->
            error("Must not start a transfer while waiting to save the plan")
        }
        try {
            DesktopDownloadLocks.updatesFor(folder.root).withLock {
                val batch = queue.enqueuePlan(fixturePlan(episodes, PreferredQuality.P720), episodes)
                assertEquals(2, batch.value.total)
                beforeClose(queue)
                session.cancel()
            }
        } finally {
            withTimeout(5_000) { session.cancelAndJoin() }
        }

        return reopen()
    }

    @Test
    fun closingWhileCancellationWaitsForDiskCannotRestartTheCancelledEpisode() = runBlocking {
        val restored = restartAfter { queue, _, session ->
            DesktopDownloadLocks.updatesFor(folder.root).withLock {
                queue.cancel(queue.tasks.last())
                session.cancel()
            }
        }
        assertOnlyFirstMayResume(restored)
        assertFalse(folder.root.resolve(desktopMp4FileName(episodes.last()) + ".info").exists())
    }

    @Test
    fun closingWhileFailureWaitsForDiskPreservesManualRetryAndTheNextEpisode() = runBlocking {
        val restored = restartAfter { queue, fail, session ->
            DesktopDownloadLocks.updatesFor(folder.root).withLock {
                val first = queue.tasks.first()
                fail.complete(Unit)
                while (!first.failed) yield()
                session.cancel()
            }
        }
        val byId = restored.tasks.associateBy { it.video.id }
        assertTrue(byId.getValue(1).failed)
        assertFalse(byId.getValue(1).autoResume)
        assertTrue(byId.getValue(2).autoResume)
    }

    @Test
    fun replacingAFailedEpisodeWaitsForCancellationWithoutLosingTheNewTicket() = runBlocking {
        withTimeout(5_000) {
            val video = episodes.first()
            val videos = listOf(video)
            val partial = folder.newFile(desktopMp4FileName(video) + ".part")
            val started = CompletableDeferred<Unit>()
            val fail = CompletableDeferred<Unit>()
            val replacement = CompletableDeferred<Boolean>()
            val queue = fixtureDownloads(this, folder.root) { _, _, _, _, _ ->
                if (started.complete(Unit)) {
                    fail.await()
                    throw IOException("offline")
                }
                replacement.complete(partial.exists())
                awaitCancellation()
            }
            queue.enqueuePlan(fixturePlan(videos), videos)
            started.await()
            DesktopDownloadLocks.updatesFor(folder.root).withLock {
                val task = queue.tasks.single()
                fail.complete(Unit)
                while (!task.failed) yield()
                queue.cancel(task)
                queue.enqueuePlan(fixturePlan(videos, title = "Replacement"), videos)
            }
            assertFalse(replacement.await())
            assertEquals("Replacement", DesktopDownloadTickets.read(folder.root).single().title)
            queue.cancel(queue.tasks.single())
        }
    }

    @Test
    fun aLockedPartialMakesCancellationRetryableWithoutRestartingItAutomatically() = runBlocking {
        assumeTrue(File.separatorChar == '\\')
        val partial = folder.newFile(desktopMp4FileName(episodes.last()) + ".part")
        partial.writeText("unfinished")
        val restored = restartAfter { queue, _, _ ->
            cancelWithOpenFile(queue, partial)
            assertTrue(queue.tasks.single { it.video.id == 2L }.failed)
        }
        val failed = restored.tasks.single { it.video.id == 2L }
        assertTrue(failed.failed)
        assertFalse(failed.autoResume)
        assertEquals("unfinished", partial.readText())
        restored.cancel(failed)
        DesktopDownloadLocks.updatesFor(folder.root).withLock { assertFalse(partial.exists()) }
        assertOnlyFirstMayResume(restored)
    }

    @Test
    fun aLockedLabelCannotResurrectAnEpisodeAlreadyCancelledInThePlan() = runBlocking {
        assumeTrue(File.separatorChar == '\\')
        val restored = restartAfter { queue, _, _ ->
            val label = folder.root.resolve(queue.tasks.last().name + ".info")
            cancelWithOpenFile(queue, label)
            assertTrue(label.isFile)
        }
        assertOnlyFirstMayResume(restored)
    }

    @Test
    fun publishedMediaRecoversThePlanWhenTheLabelAndResultsCouldNotBeUpdated() = runBlocking {
        assumeTrue(File.separatorChar == '\\')
        withTimeout(5_000) {
            val ready = CompletableDeferred<File>()
            val publish = CompletableDeferred<Unit>()
            val queue = fixtureDownloads(this, folder.root) { item, directory, quality, _, _ ->
                val file = directory.resolve(desktopMp4FileName(item, quality))
                ready.complete(file)
                publish.await()
                file.apply { writeText("complete") }
            }
            queue.updateLimits(AppSettings(downloadParallelism = 1))
            val batch = queue.enqueuePlan(fixturePlan(episodes), episodes)
            val (first, waiting) = queue.tasks
            val media = ready.await()
            queue.pause(waiting)
            val member = checkNotNull(first.batch?.member)
            val results = folder.newFile("YummyDroid-${first.video.animeId}-${member.planId}.plan")
            results.writeText("{")
            val label = folder.root.resolve(media.name + ".info")
            Files.newByteChannel(label.toPath(), READ, NOSHARE_DELETE).use {
                publish.complete(Unit)
                first.job.join()
                assertEquals(1, batch.value.completed)
                assertFalse(checkNotNull(DesktopDownloadTickets.ticketFor(folder.root, media.name)).complete)
            }
            assertEquals("{", results.readText())
            assertTrue(results.delete())
            val reopened = reopen()
            assertEquals(media, reopened.recordings.orEmpty().single().file)
            val remaining = reopened.tasks.single()
            assertEquals(waiting.video.id, remaining.video.id)
            assertEquals(1, remaining.batch?.status?.value?.completed)
            assertFalse(remaining.autoResume)
        }
    }

    @Test
    fun deletingAnOpenEpisodeReportsFailureAndKeepsTheOtherEpisodePaused() = runBlocking {
        assumeTrue(File.separatorChar == '\\')
        withTimeout(5_000) {
            val saved = DesktopDownloadTicket(episodes.first(), "Series", 1, complete = true)
            val paused = DesktopDownloadTicket(episodes.last(), "Series", 2, pendingState = DownloadTaskState.Paused)
            DesktopDownloadTickets.save(folder.root, saved)
            DesktopDownloadTickets.save(folder.root, paused)
            val media = folder.newFile(saved.mediaName).apply { writeText("complete") }
            val queue = reopen()
            val failure = CompletableDeferred<Unit>()
            Files.newByteChannel(media.toPath(), READ, NOSHARE_DELETE).use {
                queue.deleteSaved(queue.savedTitles.single(), saved.video.id) { failure.complete(Unit) }
                failure.await()
                assertEquals("complete", media.readText())
                assertEquals(2, DesktopDownloadTickets.read(folder.root).size)
            }
            val title = queue.savedTitlesFor(0).single()
            queue.deleteSaved(title, saved.video.id) { error("Unlocked file should be removable") }
            DesktopDownloadLocks.updatesFor(folder.root).withLock { assertFalse(media.exists()) }
            assertEquals(paused.video.id, queue.tasks.single().video.id)
            assertTrue(queue.tasks.single().paused)
            assertEquals(paused.mediaName, DesktopDownloadTickets.read(folder.root).single().mediaName)
        }
    }

    @Test
    fun aPendingGuestListCannotReturnAnotherViewersRecordings() = runBlocking {
        withTimeout(5_000) {
            val owner = folder.newFolder("viewer-42")
            val ticket = DesktopDownloadTicket(episodes.first(), "Private", 1, complete = true)
            DesktopDownloadTickets.save(owner, ticket)
            owner.resolve(ticket.mediaName).writeText("complete")
            val queue = DesktopDownloads(this, folder.root)
            DesktopDownloadLocks.updatesFor(folder.root).withLock {
                queue.refresh()
                val guest = async(start = CoroutineStart.UNDISPATCHED) { queue.savedTitlesFor(0) }
                queue.switchViewer(42)
                assertEquals(78L, queue.savedTitlesFor(42).single().anime.id)
                assertTrue(guest.await().isEmpty())
            }
        }
    }

    private suspend fun cancelWithOpenFile(queue: DesktopDownloads, file: File) {
        Files.newByteChannel(file.toPath(), READ, NOSHARE_DELETE).use {
            queue.cancel(queue.tasks.last())
            // The cancellation takes its place in the directory mutex before returning.
            DesktopDownloadLocks.updatesFor(folder.root).withLock { }
        }
    }

    private fun assertOnlyFirstMayResume(queue: DesktopDownloads) {
        val remaining = queue.tasks.single()
        assertEquals(1L, remaining.video.id)
        assertTrue(remaining.autoResume)
        assertEquals(1, remaining.batch?.status?.value?.cancelled)
    }

    private suspend fun CoroutineScope.restartAfter(
        action: suspend (DesktopDownloads, CompletableDeferred<Unit>, Job) -> Unit,
    ): DesktopDownloads {
        withTimeout(5_000) {
            val session = Job(coroutineContext[Job])
            val started = CompletableDeferred<Unit>()
            val fail = CompletableDeferred<Unit>()
            val queue = fixtureDownloads(CoroutineScope(coroutineContext + session), folder.root) { item, _, _, _, _ ->
                if (item.id == 2L) awaitCancellation()
                started.complete(Unit)
                fail.await()
                throw IOException("offline")
            }
            try {
                queue.updateLimits(AppSettings(downloadParallelism = 1))
                queue.enqueuePlan(fixturePlan(episodes), episodes)
                started.await()
                DesktopDownloadLocks.updatesFor(folder.root).withLock {
                    assertEquals(2, DesktopDownloadTickets.read(folder.root).size)
                }
                action(queue, fail, session)
            } finally {
                session.cancelAndJoin()
            }
        }
        return reopen()
    }

    // Inspect restart eligibility before a catalogue resolver is attached.
    private suspend fun CoroutineScope.reopen(): DesktopDownloads {
        val reopened = DesktopDownloads(this, folder.root)
        reopened.refresh()
        reopened.savedTitlesFor(0)
        return reopened
    }
}
