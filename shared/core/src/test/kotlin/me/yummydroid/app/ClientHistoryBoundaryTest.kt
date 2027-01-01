package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.historyWrite

class ClientHistoryBoundaryTest {
    private val watch = PlaybackProgress(
        animeId = 42, videoId = 11, groupKey = "player|Voice", episode = "3",
        positionMs = 30_000, durationMs = 60_000, updatedAtMs = 8_000,
    )

    @Test
    fun guestProgressMustBeatTheFurthestMirrorAndThenItsLatestTimestamp() {
        val later = watch.copy(videoId = 12, updatedAtMs = 10_000)
        val shorter = watch.copy(videoId = 13, positionMs = 20_000, updatedAtMs = 12_000)
        val guest = watch.copy(videoId = 14, updatedAtMs = 15_000)
        for (remote in listOf(listOf(watch, later, shorter), listOf(shorter, later, watch))) {
            fun eligible(row: PlaybackProgress) = supplementalLocalHistoryEntries(listOf(row), remote)
            assertTrue(eligible(guest.copy(positionMs = 25_000)).isEmpty())
            assertTrue(eligible(guest.copy(updatedAtMs = 9_000)).isEmpty())
            assertEquals(listOf(guest), eligible(guest))
        }
    }

    @Test
    fun advancingOneSpecialDoesNotTreatAnUnrelatedSpecialAsTheNextEpisode() {
        val special = watch.copy(episode = "OVA")
        val advance = special.copy(positionMs = 35_000, updatedAtMs = 12_000)
        val other = advance.copy(videoId = 12, episode = "SP")
        assertEquals(listOf(advance), supplementalLocalHistoryEntries(listOf(other, advance), listOf(special)))
    }

    @Test
    fun cancelledSyncStopsBeforeSendingToTheNextMirror() = runBlocking {
        val pending = historyWrite(7, watch, listOf(11, 12))
        val sent = mutableListOf<Long>()
        val cancelled = CancellationException("Viewer signed out")
        val sync = AccountHistorySync(mode = { SiteHistoryMode.Synchronize }, save = { _, row ->
            sent += row.videoId
            throw cancelled
        })

        val failure = assertFailsWith<CancellationException> {
            sync.prepare(7, emptyList(), { emptyList() }, listOf(pending)) { true }
        }
        assertSame(cancelled, failure)
        assertEquals(listOf(11L), sent)
    }

    @Test
    fun cancelledDeviceEraseReleasesTheWriterWithoutReportingFailureOrRetiringGuestHistory() = runBlocking {
        val viewer = ContentContext(profileId = 7, sessionRevision = 1)
        val guest = GuestHistorySession()
        guest.commit(null, viewer.profileId, ViewerActivation.Interactive)
        val transfer = guest.refresh()
        val writes = Mutex()
        val clear = ClientHistoryClear(
            this, ClientProgressDelivery(), WatchHistoryRefreshState({ 0L }),
            LatestStateOperationCoordinator(), guest, writes,
        )
        val job = clear.clear(
            viewer, current = { viewer }, cancelEdits = {},
            eraseLocal = { throw CancellationException("Storage operation cancelled") },
            onFailure = { error("Cancellation is not a storage error") },
            publish = { error("History was not erased") },
        )
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(writes.isLocked)
        assertTrue(transfer.isCurrent)
    }

    @Test
    fun restoringOpenDetailsReloadsOnlyTheVisibleTitleWhenTheViewerChanges() {
        val title = AppRoute.Details(42)
        val opened = mutableListOf<Long>()
        fun restore(route: AppRoute, changed: Boolean) = route.restoreVisibleContent(
            BrowseSection.History, contextChanged = changed,
            loadSection = { error("The history tab is behind the title") },
            loadTitle = { opened += it },
        )
        restore(title, changed = false)
        assertTrue(opened.isEmpty())
        restore(title.afterViewerChange(), changed = true)
        assertEquals(listOf(42L), opened)
    }
}
