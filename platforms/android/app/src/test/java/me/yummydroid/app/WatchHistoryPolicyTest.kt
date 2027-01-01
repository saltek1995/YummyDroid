package me.yummydroid.app

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WatchHistoryPolicyTest {
    @Test
    fun latestHistoryPreservesFirstWinnerAndAnimeOrderOnEqualTimestamps() {
        val first = watchHistoryProgress(animeId = 2, videoId = 20, updatedAtMs = 100)
        val second = watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100)
        assertEquals(
            listOf(first, second),
            listOf(first, second, first.copy(videoId = 21)).latestHistoryByAnime(),
        )
    }

    @Test
    fun profileHistoryIndexReusesSnapshotsAndInvalidatesOnReplacementAndAccountSwitch() {
        val cache = ProfilePlaybackHistoryCache()
        val first = watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100)
        val other = watchHistoryProgress(animeId = 2, videoId = 20, updatedAtMs = 100)
        cache.replace(1, listOf(first, first.copy(updatedAtMs = 50), other))
        val snapshot = cache.historyForAnime(1, 1)
        assertEquals(listOf(first), snapshot)
        assertSame(snapshot, cache.historyForAnime(1, 1))
        cache.replaceAnime(1, 2, listOf(other.copy(updatedAtMs = 200)))
        assertSame(snapshot, cache.historyForAnime(1, 1))
        cache.replaceAnime(2, 2, listOf(other, first))
        assertEquals(emptyList(), cache.historyForAnime(1, 1))
        assertEquals(emptyList(), cache.historyForAnime(2, 1))
        assertEquals(listOf(other), cache.historyForAnime(2, 2))
        cache.replaceAnime(2, 2, emptyList())
        assertEquals(emptyList(), cache.historyForAnime(2, 2))
    }

    @Test
    fun latestHistorySelectsNewestEntryPerAnimeAndSortsByUpdateTime() {
        val history = listOf(
            watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100),
            watchHistoryProgress(animeId = 2, videoId = 20, updatedAtMs = 300),
            watchHistoryProgress(animeId = 1, videoId = 11, updatedAtMs = 200),
        )

        assertEquals(listOf(2L, 1L), history.latestHistoryByAnime().map { it.animeId })
        assertEquals(listOf(20L, 11L), history.latestHistoryByAnime().map { it.videoId })
    }

    @Test
    fun supplementalLocalEntriesOnlyIncludeProgressThatCannotRegressSiteHistory() {
        val remote = listOf(
            watchHistoryProgress(animeId = 1, videoId = 10, episode = "1", positionMs = 20_000, updatedAtMs = 200),
            watchHistoryProgress(animeId = 1, videoId = 11, episode = "3", positionMs = 1_000, updatedAtMs = 100),
            watchHistoryProgress(animeId = 2, videoId = 20, episode = "1", positionMs = 5_000, updatedAtMs = 100),
        )
        val local = listOf(
            watchHistoryProgress(animeId = 1, videoId = 12, episode = "1", positionMs = 10_000, updatedAtMs = 300),
            watchHistoryProgress(animeId = 1, videoId = 13, episode = "2", positionMs = 30_000, updatedAtMs = 400),
            watchHistoryProgress(animeId = 1, videoId = 14, episode = "4", positionMs = 1_000, updatedAtMs = 50),
            watchHistoryProgress(animeId = 2, videoId = 21, episode = "1", positionMs = 8_000, updatedAtMs = 50),
            watchHistoryProgress(animeId = 3, videoId = 0, episode = "1", positionMs = 9_000, updatedAtMs = 400),
            watchHistoryProgress(animeId = 4, videoId = 40, episode = "1", positionMs = 1_000, updatedAtMs = 10),
        )

        assertEquals(listOf(14L, 21L, 40L), supplementalLocalHistoryEntries(local, remote).map { it.videoId })
    }

    @Test
    fun successfulRemoteHistoryIsAuthoritativeWhenRemoteIsAvailable() {
        val local = listOf(watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 300))
        val remote = listOf(watchHistoryProgress(animeId = 2, videoId = 20, updatedAtMs = 100))

        assertEquals(remote, selectHistoryProgress(local, remote, false, true))
        assertEquals(emptyList(), selectHistoryProgress(local, emptyList(), false, true))
        assertEquals(local, selectHistoryProgress(local, emptyList(), false, false))
    }

    @Test
    fun failedRemoteHistoryUsesLocalFallbackButReportsFailureWhenBothAreEmpty() {
        val local = listOf(watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100))

        assertEquals(local, selectHistoryProgress(local, emptyList(), true, true))
        assertNull(selectHistoryProgress(emptyList(), emptyList(), true, true))
        assertEquals(emptyList(), selectHistoryProgress(emptyList(), emptyList(), true, false))
    }

    @Test
    fun profilePlaybackHistoryCacheKeepsHistoryScopedToActiveProfile() {
        val cache = ProfilePlaybackHistoryCache()
        cache.replace(
            profileId = 1,
            history = listOf(
                watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100),
                watchHistoryProgress(animeId = 2, videoId = 20, updatedAtMs = 200),
            ),
        )

        cache.replaceAnime(
            profileId = 1,
            animeId = 1,
            history = listOf(watchHistoryProgress(animeId = 1, videoId = 11, updatedAtMs = 300)),
        )

        assertEquals(listOf(11L), cache.historyForAnime(profileId = 1, animeId = 1).map { it.videoId })
        assertEquals(listOf(20L), cache.historyForAnime(profileId = 1, animeId = 2).map { it.videoId })
        assertEquals(emptyList(), cache.historyForAnime(profileId = 2, animeId = 1))

        cache.removeAnime(1)
        assertEquals(emptyList(), cache.historyForAnime(profileId = 1, animeId = 1))
        assertEquals(listOf(20L), cache.historyForAnime(profileId = 1, animeId = 2).map { it.videoId })

        cache.clear()
        assertEquals(emptyList(), cache.historyForAnime(profileId = 1, animeId = 2))
    }

    @Test
    fun twoRepeatedPagesAreAnIncompleteSnapshot() = runBlocking {
        val firstPage = listOf(watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100))
        val requestedOffsets = mutableListOf<Int>()

        assertFailsWith<IncompleteWatchHistoryException> {
            collectWatchHistoryPages(pageSize = 100, maxOffset = 1_000) { _, offset ->
                requestedOffsets += offset
                firstPage
            }
        }

        assertEquals(listOf(0, 100, 200), requestedOffsets)
    }

    @Test
    fun repeatedPageCannotReplaceTheStoredOrVisibleHistory() = runBlocking {
        val saved = watchHistoryProgress(animeId = 1, videoId = 10, updatedAtMs = 100)
        val stored = mutableListOf(saved)
        val coordinator = watchHistoryCoordinator(stored, fetchHistoryPage = { _, _ ->
            listOf(watchHistoryProgress(animeId = 2, videoId = 20, updatedAtMs = 200))
        })
        val result = coordinator.load(WatchHistoryRefreshPlan(false), { true }, {}, { false })
        assertEquals(mapOf(1L to saved), assertIs<WatchHistoryResolution.Ready>(result).progress)
        assertEquals(listOf(saved), stored)
    }

    @Test
    fun pageCollectorIncludesNewEntriesAcrossPagesUntilTheRemoteEnds() = runBlocking {
        val result = collectWatchHistoryPages(pageSize = 2, maxOffset = 10) { _, offset ->
            when (offset) {
                0 -> listOf(
                    watchHistoryProgress(animeId = 1, videoId = 10, episode = "1", updatedAtMs = 100),
                    watchHistoryProgress(animeId = 1, videoId = 11, episode = "2", updatedAtMs = 200),
                )
                2 -> listOf(
                    watchHistoryProgress(animeId = 1, videoId = 11, episode = "2", updatedAtMs = 200),
                    watchHistoryProgress(animeId = 2, videoId = 20, episode = "1", updatedAtMs = 300),
                )
                else -> emptyList()
            }
        }

        assertEquals(listOf(10L, 11L, 20L), result.map { it.videoId })
    }

    @Test
    fun refreshPlanSeparatesForcedCachedAndTimedRemoteCases() {
        val ready = WatchHistoryRefreshRequest(
            force = false, hasReadyHistory = true, canUseRemote = true, loadActive = false,
        )
        assertEquals(
            WatchHistoryRefreshPlan(showCachedSnapshot = true),
            watchHistoryRefreshPlan(
                ready.copy(force = true, loadActive = true),
                cacheInitialized = true,
                remoteRefreshDue = false,
            ),
        )
        assertEquals(
            WatchHistoryRefreshPlan(showCachedSnapshot = true),
            watchHistoryRefreshPlan(
                ready.copy(hasReadyHistory = false, canUseRemote = false),
                cacheInitialized = true,
                remoteRefreshDue = false,
            ),
        )
        assertEquals(
            WatchHistoryRefreshPlan(showCachedSnapshot = false),
            watchHistoryRefreshPlan(ready, cacheInitialized = true, remoteRefreshDue = true),
        )
        assertNull(watchHistoryRefreshPlan(ready, cacheInitialized = true, remoteRefreshDue = false))
    }
}
