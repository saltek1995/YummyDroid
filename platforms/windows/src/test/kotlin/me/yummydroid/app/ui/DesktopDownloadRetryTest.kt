package me.yummydroid.app.ui

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.DownloadPlanMember
import me.yummydroid.app.DownloadPlanSlot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            listOf(
                video.copy(id = 2), video.copy(animeId = 33), video.copy(playerId = 99),
                video.copy(player = "Mirror"), video.copy(dubbing = "Voice B"), video.copy(episode = "2"),
                video.copy(url = "https://mirror.example.test/1.mp4"),
            )
        }
        assertTrue(downloads.enqueue(video))
        val failed = downloads.tasks.single()
        failed.job.join()
        assertTrue(failed.failed)
        assertFalse(downloads.enqueue(video.copy(playerId = 99)))
        assertFalse(downloads.enqueue(video.copy(episode = "2")))
        assertFalse(downloads.enqueue(video.copy(url = "https://mirror.example.test/1.mp4")))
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
    fun unpinnedLegacyQualityRequiresManualRefreshAndRejectsAnAdaptiveSource() = runBlocking {
        val original = video.copy(player = "Provider")
        val pending = DesktopDownloadTicket(
            original.copy(url = ""), "Title", 1, pendingState = DownloadTaskState.Running,
        )
        DesktopDownloadTickets.save(folder.root, pending)
        val part = folder.root.resolve(pending.mediaName + ".part").apply { writeText("unchanged") }
        var refreshes = 0
        val downloads = DesktopDownloads(this, folder.root, resolveStream = { _, _ ->
            throw AssertionError("Unexpected media request")
        })
        downloads.resolveVideos = { _, _ ->
            refreshes++
            listOf(original.copy(url = "https://media.example.test/1.m3u8"))
        }
        downloads.refresh()
        downloads.savedTitlesFor(0L)
        val restored = downloads.tasks.single()
        assertFalse(restored.autoResume)
        assertEquals(0, refreshes)
        downloads.retry(restored)
        downloads.tasks.single().job.join()
        assertTrue(downloads.tasks.single().failed)
        assertEquals(1, refreshes)
        assertEquals("unchanged", part.readText())
    }

    @Test
    fun restoredTaskRejectsAnotherProviderOrQualityEvenWhenItsVideoIdStillExists() = runBlocking {
        val original = video.copy(playerId = 5)
        val ticket = DesktopDownloadTicket(
            original, "Title", 1, quality = PreferredQuality.P720, pendingState = DownloadTaskState.Paused,
        )
        DesktopDownloadTickets.save(folder.root, ticket)
        val part = folder.root.resolve(ticket.mediaName + ".part").apply { writeText("720p") }
        val resolved = mutableListOf<Long>()
        val downloads = DesktopDownloads(this, folder.root, resolveStream = { item, _ ->
            resolved += item.id
            error("Unexpected media request")
        })
        downloads.resolveVideos = { _, _ ->
            listOf(
                original.copy(playerId = 6),
                original.copy(url = "https://mirror.example.test/1.mp4"),
                original.copy(id = 9),
                original.copy(sourceQualities = listOf(SourceQuality(480))),
            )
        }
        downloads.refresh()
        downloads.savedTitlesFor(0L)
        val restored = downloads.tasks.single()
        assertEquals(PreferredQuality.P720.name, restored.identity.preferredQualityName)
        assertEquals(5L, restored.identity.playerId)
        downloads.retry(restored)
        downloads.tasks.single().job.join()
        assertTrue(downloads.tasks.single().failed)
        assertTrue(resolved.isEmpty())
        assertEquals("720p", part.readText())
        val saved = DesktopDownloadTickets.read(folder.root).single()
        assertEquals(ticket.quality, saved.quality)
        assertEquals(ticket.video.id, saved.video.id)
        assertEquals(ticket.sourceKey, saved.sourceKey)
    }

    @Test
    fun inconsistentPlanSlotCannotResumeOrReplaceItsTicket() = runBlocking {
        val saved = DesktopDownloadTicket(
            video, "Title", 1, quality = PreferredQuality.P720, pendingState = DownloadTaskState.Running,
            member = DownloadPlanMember("batch", DownloadPlanSlot("2", "another"), total = 1, unavailable = 0),
        )
        DesktopDownloadTickets.save(folder.root, saved)
        val metadata = folder.root.resolve(saved.mediaName + ".info")
        val original = metadata.readText()
        val partial = folder.root.resolve(saved.mediaName + ".part").apply { writeText("unchanged") }
        val downloads = DesktopDownloads(this, folder.root)
        downloads.resolveVideos = { _, _ -> throw AssertionError("Unexpected catalogue request") }
        downloads.refresh()
        downloads.savedTitlesFor(0L)
        val restored = downloads.tasks.single()
        assertTrue(restored.failed)
        downloads.retry(restored)
        downloads.tasks.single().job.join()
        assertTrue(downloads.tasks.single().failed)
        assertEquals(original, metadata.readText())
        assertEquals("unchanged", partial.readText())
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
