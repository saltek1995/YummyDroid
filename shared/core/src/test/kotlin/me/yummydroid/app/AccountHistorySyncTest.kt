package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.historyReset
import me.yummydroid.app.data.markHistorySent

class AccountHistorySyncTest {
    private val watch = PlaybackProgress(
        animeId = 42, videoId = 11, groupKey = "", episode = "1",
        positionMs = 20_000, durationMs = 60_000, updatedAtMs = 8_000,
    )
    private val reset = historyReset(7, 42, listOf(11), emptyList(), nowMs = 10_000)

    @Test
    fun staleSnapshotCannotDeleteAnAlreadyObservedRewatchOfAnUnsentTarget() = runBlocking {
        val deletes = mutableListOf<List<Long>>()
        val sync = AccountHistorySync(mode = { SiteHistoryMode.Receive }, delete = { _, ids -> deletes.add(ids) })
        val rewatch = watch.copy(updatedAtMs = 12_000)
        val old = watch.copy(videoId = 12, episode = "2")
        val first = sync.prepare(7, listOf(rewatch, old), { emptyList() }, listOf(reset)) { true }
        val remaining = assertNotNull(first.acknowledgements[reset])
        assertEquals(listOf(rewatch), first.rows)
        assertEquals(listOf(12L), remaining.acknowledgedVideoIds)
        assertEquals(listOf(11L), remaining.supersededVideoIds)

        val stale = sync.prepare(7, listOf(watch, old), { first.rows }, listOf(remaining)) { true }
        assertEquals(listOf(listOf(12L)), deletes)
        assertEquals(listOf(rewatch), stale.rows)
        assertTrue(stale.acknowledgements.isEmpty())
        val cleared = sync.prepare(7, emptyList(), { stale.rows }, listOf(remaining)) { true }
        assertTrue(cleared.rows.isEmpty())
        assertEquals(mapOf(remaining to null), cleared.acknowledgements)
    }

    @Test
    fun lateVideosAreDeletedOnceEvenWhenHiddenByARewatchOfTheSameEpisode() = runBlocking {
        val deletes = mutableListOf<List<Long>>()
        val sync = AccountHistorySync(mode = { SiteHistoryMode.Synchronize }, delete = { owner, ids ->
            assertEquals(7L, owner)
            deletes.add(ids)
        })
        val first = sync.prepare(7, listOf(watch), { emptyList() }, listOf(reset)) { true }
        val sent = assertNotNull(first.acknowledgements[reset])
        assertEquals(reset.markHistorySent(), sent)
        val rewatch = watch.copy(updatedAtMs = 12_000)
        val pages = listOf(listOf(rewatch), listOf(watch.copy(videoId = 12)), listOf(watch.copy(videoId = 13)))
        val remote = collectWatchHistoryPages(pageSize = 1, preserveVideoIds = true) { _, offset ->
            pages.getOrNull(offset).orEmpty()
        }
        val second = sync.prepare(7, remote, { first.rows }, listOf(sent)) { true }
        assertEquals(listOf(rewatch), second.rows)
        val updated = assertNotNull(second.acknowledgements[sent])
        assertEquals(listOf(11L, 12L, 13L), updated.acknowledgedVideoIds)
        val repeated = sync.prepare(7, remote + watch, { second.rows }, listOf(updated)) { true }
        assertEquals(listOf(rewatch), repeated.rows)
        assertEquals(listOf(listOf(11L), listOf(12L, 13L)), deletes)
        val clean = sync.prepare(7, listOf(rewatch), { repeated.rows }, listOf(updated)) { true }
        assertEquals(mapOf(updated to null), clean.acknowledgements)
    }

    @Test
    fun legacySentResetRetriesOnlyMissingIdsAndKeepsThemAcrossChangedPages() = runBlocking {
        val legacy = reset.copy(sent = true)
        val deletes = mutableListOf<List<Long>>()
        val sync = AccountHistorySync(mode = { SiteHistoryMode.Receive }, delete = { _, ids ->
            deletes += ids
            deletes.size > 1
        })
        val failed = sync.prepare(7, listOf(watch, watch.copy(videoId = 12)), { emptyList() }, listOf(legacy)) { true }
        val pending = assertNotNull(failed.acknowledgements[legacy])
        assertFalse(pending.sent)
        assertEquals(listOf(11L), pending.acknowledgedVideoIds)
        assertTrue(failed.rows.isEmpty())
        val retry = sync.prepare(7, listOf(watch), { emptyList() }, listOf(pending)) { true }
        val sent = assertNotNull(retry.acknowledgements[pending])
        assertTrue(sent.sent)
        assertEquals(listOf(11L, 12L), sent.acknowledgedVideoIds)
        assertEquals(listOf(listOf(12L), listOf(12L)), deletes)
    }

    @Test
    fun episodeResetLeavesOtherVideoForSameEpisodeVisible() = runBlocking {
        val other = watch.copy(videoId = 12, updatedAtMs = 7_000)
        val sync = AccountHistorySync(mode = { SiteHistoryMode.Receive }, delete = { _, ids ->
            assertEquals(listOf(11L), ids)
            true
        })
        val targeted = reset.copy(targetedVideoIds = reset.videoIds)
        val rows = sync.prepare(7, listOf(watch, other), { emptyList() }, listOf(targeted)) { true }.rows
        assertEquals(listOf(other), rows)
    }

    @Test
    fun pagesOfAlternateVideosStillReachTheNextEpisode() = runBlocking {
        val pages = listOf(
            listOf(watch, watch.copy(videoId = 12, episode = "2")),
            listOf(watch.copy(videoId = 21), watch.copy(videoId = 22, episode = "2")),
            listOf(watch.copy(videoId = 31), watch.copy(videoId = 32, episode = "2")),
            listOf(watch.copy(videoId = 41, episode = "3")),
        )
        val offsets = mutableListOf<Int>()
        val rows = collectWatchHistoryPages(pageSize = 2, maxOffset = 10) { size, offset ->
            offsets += offset
            pages.getOrNull(offset / size).orEmpty()
        }
        assertEquals(listOf(0, 2, 4, 6, 8), offsets)
        assertEquals(listOf(11L, 12L, 41L), rows.map { it.videoId })
    }

    @Test
    fun neitherRepeatedPagesNorTheOffsetCeilingProveCompletion() = runBlocking {
        assertFailsWith<IncompleteWatchHistoryException> {
            collectWatchHistoryPages(pageSize = 1, maxOffset = 10, preserveVideoIds = true) { _, _ -> listOf(watch) }
        }
        assertFailsWith<IncompleteWatchHistoryException> {
            collectWatchHistoryPages(pageSize = 1, maxOffset = 2) { _, offset ->
                listOf(watch.copy(videoId = 10L + offset))
            }
        }
        assertEquals(listOf(watch), collectWatchHistoryPages(pageSize = 1, maxOffset = 1) { _, offset ->
            if (offset == 0) listOf(watch) else emptyList()
        })
    }
}
