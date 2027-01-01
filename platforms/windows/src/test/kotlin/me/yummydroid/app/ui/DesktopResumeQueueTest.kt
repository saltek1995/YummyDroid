package me.yummydroid.app.ui

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadBatchStatus
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopResumeQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private fun video(id: Long, url: String = "https://media.example.test/$id.mp4?token=private") = VideoVariant(
        id = id, animeId = 42, player = "Player", dubbing = "Voice", episode = id.toString(),
        url = url, index = id.toInt(), durationSeconds = null, views = 0,
    )

    private fun save(directory: File, item: VideoVariant, quality: PreferredQuality = PreferredQuality.Auto) =
        directory.resolve(desktopMp4FileName(item, quality)).apply { writeText("complete") }

    private suspend fun waitFor(check: () -> Boolean) = withTimeout(5_000) {
        while (!check()) delay(5)
    }

    private suspend fun CoroutineScope.persistMixedBatch(
        plan: DownloadPlan,
        candidates: List<VideoVariant>,
    ): StateFlow<DownloadBatchStatus> {
        val source = fixtureDownloads(this, folder.root) { item, directory, quality, _, _ ->
            when (item.id) {
                1L -> save(directory, item, quality)
                3L -> throw java.io.IOException("local failure")
                else -> awaitCancellation()
            }
        }
        source.switchViewer(101)
        source.savedTitlesFor(101)
        val batch = source.enqueuePlan(plan, candidates)
        source.pause(source.tasks.single { it.video.id == 2L })
        source.cancel(source.tasks.single { it.video.id == 4L })
        waitFor { batch.value == DownloadBatchStatus(4, 1, 1, 1, 1, DownloadTaskState.Paused) }
        source.tasks.forEach { it.job.join() }
        assertFalse(folder.root.walkTopDown().filter { it.isFile }.any { "private" in it.readText() })
        return batch
    }

    private suspend fun DesktopDownloads.checkUnavailableRetry(
        paused: DesktopDownloads.Task,
        viewer: File,
        writes: List<Long>,
    ): DesktopDownloads.Task {
        val row = paused.rowKey
        val status = checkNotNull(paused.batch).status
        val partial = viewer.resolve(paused.name + ".part").apply { writeText("original bytes") }
        retry(paused)
        val unavailable = tasks.single { it.video.id == 2L }
        unavailable.job.join()
        assertTrue(unavailable.failed)
        assertTrue(writes.isEmpty())
        assertEquals("original bytes", partial.readText())
        assertEquals(row, unavailable.rowKey)
        assertEquals(2, status.value.failed)
        assertEquals(setOf(1L, 2L, 3L), DesktopDownloadTickets.read(viewer).map { it.video.id }.toSet())
        return unavailable
    }

    @Test
    fun restartedBatchKeepsItsOriginalVideosAcrossPauseFailureAndCatalogChanges() = runBlocking {
        withTimeout(10_000) {
            // A plain "Voice" is an unnamed track, scoped to its original player.
            val candidates = (1L..4L).map { video(it).copy(dubbing = "AniLibria") }
            val plan = fixturePlan(candidates, PreferredQuality.P720)
            val batch = persistMixedBatch(plan, candidates)

            val writes = mutableListOf<Long>()
            val restored = fixtureDownloads(this, folder.root) { item, directory, quality, _, _ ->
                assertEquals(PreferredQuality.P720, quality)
                writes += item.id
                save(directory, item, quality)
            }
            var available = false
            restored.resolveVideos = { owner, ticket ->
                assertEquals(101L, owner)
                assertEquals("", ticket.url)
                val original = candidates.single { it.id == ticket.id }
                listOfNotNull(
                    original.copy(id = ticket.id + 100, player = "Mirror"),
                    original.copy(id = ticket.id + 200),
                    original.takeIf { available },
                )
            }
            restored.switchViewer(202)
            restored.savedTitlesFor(202)
            assertTrue(restored.tasks.isEmpty())
            restored.switchViewer(101)
            restored.savedTitlesFor(101)
            val paused = restored.tasks.single { it.paused }
            val failed = restored.tasks.single { it.failed }
            val status = checkNotNull(paused.batch).status
            assertTrue(paused.rowKey != failed.rowKey)
            assertTrue(status === checkNotNull(failed.batch).status)
            assertEquals(batch.value, status.value)
            assertEquals(plan.id, paused.identity.planId)
            assertEquals("2", paused.identity.episodeKey)
            assertEquals("media.example.test", paused.identity.sourceKey)
            assertTrue(writes.isEmpty())
            val refreshed = listOf(candidates[1].copy(id = 102, player = "Mirror"))
            assertTrue(102L in restored.queued(plan.animeId, refreshed))
            assertEquals(0, restored.enqueuePlan(fixturePlan(refreshed, PreferredQuality.P720), refreshed).value.total)
            val viewer = folder.root.resolve("viewer-101")
            val unavailable = restored.checkUnavailableRetry(paused, viewer, writes)
            available = true
            restored.retry(unavailable)
            restored.retry(failed)
            waitFor { status.value.state == DownloadTaskState.Completed }
            assertEquals(DownloadBatchStatus(4, 3, 1, 0, 0, DownloadTaskState.Completed), status.value)
            assertEquals(listOf(2L, 3L), writes.sorted())
            restored.savedTitlesFor(101)
            assertTrue(restored.tasks.isEmpty())
            assertFalse(folder.root.walkTopDown().any { it.extension == "plan" })
            val tickets = DesktopDownloadTickets.read(viewer)
            assertEquals(setOf(1L, 2L, 3L), tickets.map { it.video.id }.toSet())
            assertTrue(tickets.all { it.complete && it.member?.planId == plan.id })
        }
    }

    @Test
    fun rapidRetryKeepsReplacementTaskAndWaitsForPausedTransferCleanup() = runBlocking {
        withTimeout(5_000) {
            val firstStarted = CompletableDeferred<(Long, Long) -> Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()
            val writes = AtomicInteger()
            var maximumWrites = 0
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, progress ->
                maximumWrites = maxOf(maximumWrites, writes.incrementAndGet())
                try {
                    if (!firstStarted.isCompleted) {
                        progress(12, 100)
                        firstStarted.complete(progress)
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) { releaseCleanup.await() }
                        }
                    }
                    save(directory, item)
                } finally {
                    writes.decrementAndGet()
                }
            }
            queue.enqueue(video(1), title = "test title")
            val lateProgress = firstStarted.await()
            val paused = queue.tasks.single()
            queue.pause(paused)
            assertTrue(paused.paused)
            queue.retry(paused)
            assertEquals(1, queue.tasks.size)
            assertTrue(queue.tasks.single().active)
            assertEquals(1, writes.get())
            lateProgress(99, 100)
            assertTrue(queue.tasks.single().progress == null)
            releaseCleanup.complete(Unit)
            waitFor { queue.tasks.isEmpty() }
            assertEquals(1, maximumWrites)
        }
    }

    @Test
    fun persistedPausedTicketsRestoreOfflineAndResolveOnlyExactOwnerVideoOnRetry() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val source = fixtureDownloads(this, folder.root) { _, _, _, _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
            source.switchViewer(101)
            source.enqueue(video(1), title = "test title")
            started.await()
            source.pause(source.tasks.single())

            var resolutions = 0
            val restored = fixtureDownloads(this, folder.root) { item, directory, _, _, _ -> save(directory, item) }
            restored.resolveVideos = { ownerId, item ->
                resolutions++
                if (ownerId == 101L && item.id == 1L && item.animeId == 42L) {
                    listOf(item.copy(url = "https://media.example.test/fresh.mp4?token=new"))
                } else emptyList()
            }
            restored.switchViewer(101)
            restored.refresh()
            waitFor { restored.tasks.size == 1 }
            val ticket = restored.tasks.single()
            assertTrue(ticket.paused)
            assertEquals("test title", ticket.title)
            assertEquals("", ticket.video.url)
            assertEquals(0, resolutions)
            assertFalse(folder.root.walkTopDown().filter { it.isFile }.any { it.readText().contains("token=private") })

            restored.switchViewer(202)
            restored.retry(ticket)
            assertEquals(0, resolutions)
            restored.switchViewer(101)
            restored.retry(ticket)
            waitFor { restored.recordings.orEmpty().size == 1 }
            assertEquals(1, resolutions)
        }
    }

    @Test
    fun cancellationAfterPublicationKeepsTheFileEvenOnImmediateReenqueue() = runBlocking {
        withTimeout(5_000) {
            val published = CompletableDeferred<Unit>()
            var calls = 0
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                calls++
                save(directory, item)
                published.complete(Unit)
                awaitCancellation()
            }
            queue.enqueue(video(1), title = "saved")
            published.await()
            queue.cancel(queue.tasks.single())
            queue.enqueue(video(1), title = "replacement")
            waitFor { queue.recordings.orEmpty().size == 1 && queue.tasks.isEmpty() }
            assertEquals("complete", queue.recordings.orEmpty().single().file.readText())
            assertEquals(1, calls)
        }
    }

    @Test
    fun cancelThenImmediateReenqueueDoesNotLetStaleCleanupRemoveNewTicket() = runBlocking {
        withTimeout(5_000) {
            val firstStarted = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var calls = 0
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                if (calls++ == 0) {
                    firstStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { release.await() }
                    }
                }
                save(directory, item)
            }
            queue.enqueue(video(1), title = "first")
            firstStarted.await()
            queue.cancel(queue.tasks.single())
            queue.enqueue(video(1), title = "replacement")
            assertEquals("replacement", queue.tasks.single().title)
            release.complete(Unit)
            waitFor { queue.recordings.orEmpty().size == 1 && queue.tasks.isEmpty() }
            assertEquals(2, calls)
            assertEquals("replacement", queue.recordings.orEmpty().single().ticket?.title)
        }
    }

    @Test
    fun refreshRetriesATemporarilyLockedTicketWithoutDuplicatingTheOthers() = runBlocking {
        // Windows file locks deny reads. POSIX advisory locks cannot reproduce this failure.
        org.junit.Assume.assumeTrue(File.separatorChar == '\\')
        val first = video(1)
        val second = video(2)
        DesktopDownloadTickets.save(folder.root, DesktopDownloadTicket(first, "one", 1))
        DesktopDownloadTickets.save(folder.root, DesktopDownloadTicket(second, "two", 2))
        val queue = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> error("Paused queue must stay paused") }
        val ticket = folder.root.resolve(desktopMp4FileName(second) + ".info")
        java.io.RandomAccessFile(ticket, "rw").use { file ->
            file.channel.lock().use {
                queue.refresh()
                waitFor { queue.tasks.isNotEmpty() }
                assertEquals(listOf(1L), queue.tasks.map { it.video.id })
            }
        }
        queue.refresh()
        waitFor { queue.tasks.size >= 2 }
        assertEquals(listOf(1L, 2L), queue.tasks.map { it.video.id })
        assertTrue(queue.tasks.all { it.paused })
    }

    @Test
    fun batchSkipsSavedAndPausedEpisodesAndRestoresHlsQualityButKeepsDirectAuto() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val queue = fixtureDownloads(this, folder.root) { _, _, _, _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
            val saved = video(1)
            val paused = video(2)
            save(folder.root, saved)
            queue.refresh()
            waitFor { queue.recordings.orEmpty().singleOrNull()?.file == folder.root.resolve(desktopMp4FileName(saved)) }
            queue.enqueue(paused, title = "paused")
            started.await()
            queue.pause(queue.tasks.single())

            val hls = video(3, "https://media.example.test/3.m3u8?token=private")
            val direct = video(4, "https://media.example.test/4.mp4?token=private")
            val candidates = listOf(saved, paused, hls, direct, hls)
            val batch = queue.enqueuePlan(fixturePlan(candidates, PreferredQuality.P720, "batch"), candidates)
            assertEquals(2, batch.value.total)
            waitFor { queue.tasks.size == 3 }
            queue.tasks.filter { it.video.id in setOf(3L, 4L) }.forEach(queue::pause)
            assertEquals(2, batch.value.paused)
            assertEquals(DownloadTaskState.Paused, batch.value.state)
            waitFor {
                DesktopDownloadTickets.read(folder.root).map { it.video.id }.containsAll(listOf(2L, 3L, 4L))
            }

            val restored = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> awaitCancellation() }
            restored.refresh()
            waitFor { restored.tasks.size == 3 }
            assertEquals(
                mapOf(2L to PreferredQuality.Auto, 3L to PreferredQuality.P720, 4L to PreferredQuality.P720),
                restored.tasks.associate { it.video.id to it.quality },
            )
        }
    }
}
