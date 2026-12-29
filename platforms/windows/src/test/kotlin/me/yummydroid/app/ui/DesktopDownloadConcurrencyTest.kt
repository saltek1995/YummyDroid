package me.yummydroid.app.ui

import me.yummydroid.app.data.AppSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDownloadConcurrencyTest {
    @get:Rule val folder = TemporaryFolder()

    private fun video(id: Long) = VideoVariant(
        id = id, animeId = 42, player = "Player", dubbing = "Voice", episode = id.toString(),
        url = "https://media.example.test/$id.mp4", index = id.toInt(), durationSeconds = null, views = 0,
    )

    private fun save(directory: File, item: VideoVariant) =
        directory.resolve(desktopMp4FileName(item)).apply { writeText("complete") }

    @Test
    fun increasingTheLimitAdmitsWaitingTasksInOrderAndLoweringItLetsWritersFinish() = runBlocking {
        withTimeout(5_000) {
            val starts = Channel<Long>(Channel.UNLIMITED)
            val finish = (1L..6L).associateWith { CompletableDeferred<Unit>() }
            val running = mutableSetOf<Long>()
            var limit = 1
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                assertTrue(running.size < limit)
                running.add(item.id)
                starts.send(item.id)
                try {
                    finish.getValue(item.id).await()
                    save(directory, item)
                } finally {
                    running.remove(item.id)
                }
            }
            queue.updateLimits(AppSettings(downloadParallelism = 0))
            for (id in finish.keys) queue.enqueue(video(id))
            val tasks = queue.tasks
            assertEquals(1L, starts.receive())
            assertEquals(6, queue.activeCount)
            assertNull(tasks[1].progress)

            limit = 4
            queue.updateLimits(AppSettings(downloadParallelism = 99))
            assertEquals(listOf(2L, 3L, 4L), List(3) { starts.receive() })
            assertNull(tasks[4].progress)
            limit = 2
            queue.updateLimits(AppSettings(downloadParallelism = limit))
            for (id in 1L..3L) {
                finish.getValue(id).complete(Unit)
                tasks[id.toInt() - 1].job.join()
            }
            assertEquals(5L, starts.receive())
            assertEquals(setOf(4L, 5L), running)
            finish.getValue(4L).complete(Unit)
            assertEquals(6L, starts.receive())
            finish.getValue(5L).complete(Unit)
            finish.getValue(6L).complete(Unit)
            tasks.forEach { it.job.join() }
            assertTrue(queue.tasks.isEmpty())
            assertEquals(6, folder.root.listFiles()!!.count { it.extension == "mp4" })
        }
    }

    @Test
    fun cancellingWaitingAndRunningTasksAndFailingATransferReleaseCapacity() = runBlocking {
        withTimeout(5_000) {
            val starts = Channel<Long>(Channel.UNLIMITED)
            val fail = CompletableDeferred<Unit>()
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                starts.send(item.id)
                when (item.id) {
                    1L, 4L -> awaitCancellation()
                    2L -> {
                        fail.await()
                        throw IOException("offline")
                    }
                    3L -> throw AssertionError("Cancelled while waiting")
                    else -> save(directory, item)
                }
            }
            queue.updateLimits(AppSettings(downloadParallelism = 2))
            for (id in 1L..5L) queue.enqueue(video(id))
            val tasks = queue.tasks
            assertEquals(listOf(1L, 2L), List(2) { starts.receive() })
            queue.cancel(tasks[2])
            queue.cancel(tasks[0])
            assertEquals(4L, starts.receive())
            fail.complete(Unit)
            assertEquals(5L, starts.receive())
            queue.cancel(tasks[3])
            tasks.forEach { it.job.join() }
            assertEquals(tasks[1], queue.tasks.single())
            assertTrue(tasks[1].failed)
            assertEquals(0, queue.activeCount)
        }
    }

    @Test
    fun switchingViewersPreservesTheLimitAndSameFileRetriesWaitForCleanup() = runBlocking {
        withTimeout(5_000) {
            val starts = Channel<Pair<File, Long>>(Channel.UNLIMITED)
            val release = CompletableDeferred<Unit>()
            var guestAttempts = 0
            val queue = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
                starts.send(directory to item.id)
                if (directory != folder.root) awaitCancellation()
                if (++guestAttempts == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { release.await() }
                    }
                }
                assertTrue(release.isCompleted)
                save(directory, item)
            }
            queue.updateLimits(AppSettings(downloadParallelism = 2))
            queue.enqueue(video(1))
            assertEquals(folder.root to 1L, starts.receive())
            try {
                queue.switchViewer(42)
                queue.enqueue(video(1))
                queue.enqueue(video(2))
                val viewer = folder.root.resolve("viewer-42")
                assertEquals(viewer to 1L, starts.receive())
                assertEquals(viewer to 2L, starts.receive())
                queue.switchViewer(0)
                val paused = queue.tasks.single()
                assertTrue(paused.paused)
                queue.retry(paused)
                // Refresh runs after the retry's ticket write, while the old writer still owns the file.
                save(folder.root, video(9))
                queue.refresh()
                while (9L !in queue.downloaded(42)) delay(5)
                assertNull(queue.tasks.single().progress)
            } finally {
                release.complete(Unit)
            }
            assertEquals(folder.root to 1L, starts.receive())
            assertEquals(2, guestAttempts)
        }
    }
}
