package me.yummydroid.app.ui

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDownloadRetryTest {
    @get:Rule val folder = TemporaryFolder()
    private val video = VideoVariant(
        id = 1, animeId = 32, episode = "1", index = 1, player = "Player", dubbing = "Voice A",
        url = "https://media.example.test/1.mp4?old", durationSeconds = null, views = 0,
    )

    @Test
    fun manualRetryNeverReusesAnAddressWhenTheSourceHasDisappeared() = runBlocking {
        val transfers = mutableListOf<String>()
        val downloads = fixtureDownloads(this, folder.root) { item, _, _, _, _ ->
            transfers += item.url
            throw IOException("permanent transfer failure")
        }
        var refreshes = 0
        downloads.resolveVideos = { _, _ ->
            refreshes++
            listOf(video.copy(dubbing = "Voice B"), video.copy(episode = "2"))
        }
        assertTrue(downloads.enqueue(video))
        val failed = downloads.tasks.single()
        failed.job.join()
        assertTrue(failed.failed)
        downloads.retry(failed)
        downloads.tasks.single().job.join()
        assertTrue(downloads.tasks.single().failed)
        assertEquals(1, refreshes)
        downloads.resolveVideos = null
        downloads.retry(downloads.tasks.single())
        downloads.tasks.single().job.join()
        assertTrue(downloads.tasks.single().failed)
        assertEquals(listOf(video.url), transfers)
    }

    @Test
    fun resumingAnInMemoryPauseRefreshesTheAddressEvenWhenTheTicketStillHasAUrl() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val transfers = mutableListOf<String>()
        val fresh = video.copy(url = "https://media.example.test/1.mp4?new")
        val downloads = fixtureDownloads(this, folder.root) { item, directory, _, _, _ ->
            transfers += item.url
            if (transfers.size == 1) {
                started.complete(Unit)
                awaitCancellation()
            }
            directory.resolve(desktopMp4FileName(item)).apply { writeText("completed") }
        }
        downloads.resolveVideos = { _, _ -> listOf(fresh) }
        assertTrue(downloads.enqueue(video))
        withTimeout(5_000) { started.await() }
        val paused = downloads.tasks.single()
        downloads.pause(paused)
        paused.job.join()
        downloads.retry(paused)
        downloads.tasks.single().job.join()
        assertEquals(listOf(video.url, fresh.url), transfers)
        assertTrue(downloads.tasks.isEmpty())
    }
}
