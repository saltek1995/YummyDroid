package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.yummydroid.app.DownloadBatchStatus
import me.yummydroid.app.DownloadPlanMember
import me.yummydroid.app.DownloadPlanResults
import me.yummydroid.app.DownloadPlanSlot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.DirectTransferCheckpoint
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopInterruptedPlansTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun staleInterruptedTicketsKeepTheirCompletedAndCancelledSlotsAcrossRestart() = runBlocking {
        val directory = folder.newFolder("viewer-41")
        val (completed, cancelled, pending) = (1L..3L).map { id ->
            val video = VideoVariant(
                id = id, animeId = 42, player = "Player", dubbing = "Studio", episode = id.toString(),
                url = "https://media.example.test/$id.mp4", index = id.toInt(), durationSeconds = null, views = 0,
            )
            val slot = DownloadPlanSlot(video.downloadEpisodeKey, video.downloadPlanVoiceKey)
            DesktopDownloadTicket(
                video, "Title", id, pendingState = DownloadTaskState.Interrupted,
                member = DownloadPlanMember("batch", slot, total = 3, unavailable = 0),
            ).also { DesktopDownloadTickets.save(directory, it) }
        }
        // The plan results reached disk, but the two old tickets were never retired.
        DesktopDownloadTickets.record(directory, completed, DownloadTaskState.Completed)
        DesktopDownloadTickets.record(directory, cancelled, DownloadTaskState.Cancelled)
        val prefix = byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(4)
        val checkpoint = DirectTransferCheckpoint(1, "a".repeat(64), "b".repeat(64), "\"v1\"", 1024, 16)
        directory.resolve(pending.mediaName + ".part").writeBytes(prefix)
        directory.resolve(pending.mediaName + ".part.identity").writeText(Json.encodeToString(checkpoint))

        val downloads = fixtureDownloads(this, folder.root) { _, _, _, _, _ -> error("Unexpected transfer") }
        downloads.resolveVideos = null // Restore before the catalogue resolver becomes available.
        downloads.switchViewer(41)
        assertTrue(downloads.savedTitlesFor(41).isEmpty())
        val restored = downloads.tasks.single()
        assertEquals(pending.video.id, restored.video.id)
        assertTrue(restored.paused)
        assertEquals(16L to 1024L, restored.progress)
        val batch = checkNotNull(restored.batch)
        assertEquals(pending.member, batch.member)
        assertEquals(DownloadBatchStatus(3, 1, 1, 0, 1, DownloadTaskState.Paused), batch.status.value)
    }

    @Test
    fun lastCancellationSurvivesRestartsUntilBothCopiesOfTheTicketAreGone() = runBlocking {
        val original = singleSlotTicket(1)
        val replacement = singleSlotTicket(2)
        DesktopDownloadTickets.save(folder.root, original)
        DesktopDownloadTickets.save(folder.root, replacement)
        DesktopDownloadTickets.record(folder.root, replacement, DownloadTaskState.Cancelled)
        val member = checkNotNull(replacement.member)
        val ledger = planFile()

        assertTrue(restart().tasks.isEmpty())
        DesktopDownloadTickets.remove(folder.root, replacement.video)
        assertTrue(restart().tasks.isEmpty())
        assertEquals(
            DownloadPlanResults(cancelled = setOf(member.slot)),
            DesktopDownloadTickets.results(folder.root, original.video.animeId, member),
        )

        DesktopDownloadTickets.remove(folder.root, original.video)
        assertTrue(restart().tasks.isEmpty())
        assertFalse(ledger.exists())
    }

    @Test
    fun completedRecordingKeepsItsLabelAfterTheLastStaleCopyIsRemoved() = runBlocking {
        val stale = singleSlotTicket(1)
        val finished = singleSlotTicket(2).copy(complete = true, pendingState = null)
        DesktopDownloadTickets.save(folder.root, stale)
        folder.root.resolve(finished.mediaName).writeText("complete")
        DesktopDownloadTickets.save(folder.root, finished)
        DesktopDownloadTickets.record(folder.root, finished, DownloadTaskState.Completed)
        val member = checkNotNull(finished.member)
        val ledger = planFile()
        val label = checkNotNull(DesktopDownloadTickets.ticketFor(folder.root, finished.mediaName))

        assertTrue(restart().tasks.isEmpty())
        assertEquals(
            DownloadPlanResults(completed = setOf(member.slot)),
            DesktopDownloadTickets.results(folder.root, finished.video.animeId, member),
        )
        DesktopDownloadTickets.remove(folder.root, stale.video)
        val restored = restart()
        assertTrue(restored.tasks.isEmpty())
        assertFalse(ledger.exists())
        val recording = restored.recordings.orEmpty().single()
        assertEquals(label, recording.ticket)
        assertEquals("complete", recording.file.readText())
        assertEquals(label, DesktopDownloadTickets.ticketFor(folder.root, finished.mediaName))
    }

    @Test
    fun damagedResultsBlockOnlyTheirPlanAndCannotBeOverwrittenByANewOutcome() = runBlocking {
        val stale = singleSlotTicket(1)
        val independent = singleSlotTicket(2).copy(member = null)
        DesktopDownloadTickets.save(folder.root, stale)
        DesktopDownloadTickets.save(folder.root, independent)
        DesktopDownloadTickets.record(folder.root, stale, DownloadTaskState.Cancelled)
        val ledger = planFile()
        val durable = ledger.readText()
        ledger.writeText("{")
        val queue = restart()
        assertEquals(listOf(2L), queue.tasks.map { it.video.id })
        assertFailsWith<IOException> {
            DesktopDownloadTickets.record(folder.root, stale, DownloadTaskState.Completed)
        }
        assertEquals("{", ledger.readText())
        ledger.writeText(durable)
        queue.refresh()
        queue.savedTitlesFor(0L)
        assertEquals(listOf(2L), queue.tasks.map { it.video.id })
        val member = checkNotNull(stale.member)
        assertEquals(setOf(member.slot), DesktopDownloadTickets.results(folder.root, 42, member).cancelled)
    }

    @Test
    fun incompleteClosedPlanIsRetriedAfterRepairWithoutRestartingTheQueue() = runBlocking {
        val first = singleSlotTicket(1)
        val member = checkNotNull(first.member).copy(total = 2)
        val video = first.video.copy(id = 2, episode = "2", index = 2)
        val pending = first.copy(
            video = video,
            member = member.copy(slot = DownloadPlanSlot(video.downloadEpisodeKey, video.downloadPlanVoiceKey)),
        )
        DesktopDownloadTickets.save(folder.root, pending)
        DesktopDownloadTickets.record(folder.root, first, DownloadTaskState.Completed)
        val queue = restart()
        assertTrue(queue.tasks.isEmpty())
        assertFailsWith<IOException> { DesktopDownloadTickets.results(folder.root, 42, member) }

        val repaired = folder.newFolder("repaired")
        DesktopDownloadTickets.record(repaired, first.copy(member = member), DownloadTaskState.Completed)
        val ledger = planFile()
        repaired.resolve(ledger.name).copyTo(ledger, overwrite = true)
        queue.refresh()
        queue.savedTitlesFor(0L)
        val restored = queue.tasks.single()
        assertEquals(2L, restored.video.id)
        assertEquals(DownloadBatchStatus(2, 1, 0, 0, 1, DownloadTaskState.Paused), restored.batch?.status?.value)
    }

    @Test
    fun aSupersededScanStopsBeforeDecodingMoreLabelsAndLeavesThemForTheNextScan() = runBlocking {
        val first = singleSlotTicket(1).copy(member = null)
        val second = singleSlotTicket(2).copy(member = null)
        DesktopDownloadTickets.save(folder.root, first)
        DesktopDownloadTickets.save(folder.root, second)
        val scan = kotlinx.coroutines.Job()
        var read = 0
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            DesktopDownloadTickets.read(folder.root, beforeRead = {
                if (++read == 2) scan.cancel()
                scan.ensureActive()
            })
        }
        assertEquals(2, read)
        assertEquals(listOf(1L, 2L), restart().tasks.map { it.video.id }.sorted())
    }

    @Test
    fun damagedOrDisappearingLabelCannotRetireACancellation() = runBlocking {
        val ticket = singleSlotTicket(1)
        DesktopDownloadTickets.save(folder.root, ticket)
        DesktopDownloadTickets.record(folder.root, ticket, DownloadTaskState.Cancelled)
        val ledger = planFile()
        val label = folder.root.resolve(ticket.mediaName + ".info")
        label.writeText("{")
        restart()
        assertTrue(ledger.exists())

        // The label was present in the listing but disappeared before the metadata read.
        assertTrue(label.delete())
        val incomplete = object : File(folder.root.path) {
            override fun listFiles(): Array<File> = checkNotNull(super.listFiles()) + label
        }
        restart(incomplete)
        assertTrue(ledger.exists())

        val unreadable = object : File(folder.root.path) {
            override fun listFiles(): Array<File>? = null
        }
        assertNull(restart(unreadable).recordings)
        assertTrue(ledger.exists())

        DesktopDownloadTickets.save(folder.root, ticket)
        assertTrue(restart().tasks.isEmpty())
    }

    @Test
    fun refreshRecoversARepairedTicketOnceWithoutRestartingOtherTasks() = runBlocking {
        val damaged = singleSlotTicket(1).copy(member = null)
        val healthy = singleSlotTicket(2).copy(member = null)
        DesktopDownloadTickets.save(folder.root, damaged)
        DesktopDownloadTickets.save(folder.root, healthy)
        val label = folder.root.resolve(damaged.mediaName + ".info")
        val original = label.readBytes()
        label.writeText("{")

        val queue = restart()
        val existing = queue.tasks.single()
        assertEquals(2L, existing.video.id)
        assertEquals("{", label.readText())
        label.writeBytes(original)
        repeat(2) {
            queue.refresh()
            queue.savedTitlesFor(0L)
            assertEquals(listOf(1L, 2L), queue.tasks.map { it.video.id }.sorted())
            assertTrue(queue.tasks.single { it.video.id == 2L } === existing)
        }
    }

    private fun planFile() = checkNotNull(folder.root.listFiles()).single { it.extension == "plan" }

    private fun singleSlotTicket(id: Long): DesktopDownloadTicket {
        val video = VideoVariant(
            id = id, animeId = 42, player = "Player", dubbing = "Studio", episode = "1",
            url = "https://media.example.test/$id.mp4", index = 1, durationSeconds = null, views = 0,
        )
        val slot = DownloadPlanSlot(video.downloadEpisodeKey, video.downloadPlanVoiceKey)
        return DesktopDownloadTicket(
            video, "Title", id, pendingState = DownloadTaskState.Interrupted,
            member = DownloadPlanMember("batch", slot, total = 1, unavailable = 0),
        )
    }

    private suspend fun CoroutineScope.restart(directory: File = folder.root): DesktopDownloads {
        val downloads = fixtureDownloads(this, directory) { _, _, _, _, _ -> error("Unexpected transfer") }
        downloads.resolveVideos = null
        downloads.refresh()
        downloads.savedTitlesFor(0L)
        return downloads
    }
}
