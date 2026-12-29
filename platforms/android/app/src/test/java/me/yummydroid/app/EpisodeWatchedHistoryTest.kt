package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.WatchedPolicy
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
class EpisodeWatchedHistoryTest {
    private val saved = watchHistoryProgress(1, 10, "2", 83_001, 100_000, 10_251)
    private val title = watchHistoryAnime(1).copy(status = "released", episodeCount = 2)

    @Test
    fun onlyAConfirmedFinaleDropsOffContinueWatchingWhenTheThresholdChanges() {
        val state = YummyDroidUiState(
            historyAnime = LoadState.Ready(listOf(title)),
            historyProgress = mapOf(title.id to saved),
        )
        val adjusted = state.copy(settings = state.settings.copy(watchedThresholdPercent = 83))
        val unfinished = BrowseFilters(unfinishedOnly = true)
        assertEquals(listOf(title), state.copy(historyFilters = unfinished).visibleHistoryAnime.readyListOrEmpty())
        assertEquals(emptyList(), adjusted.copy(historyFilters = unfinished).visibleHistoryAnime.readyListOrEmpty())
        assertEquals(listOf(title), adjusted.visibleHistoryAnime.readyListOrEmpty())
        assertTrue(saved.copy(episode = "1").canResume(WatchedPolicy.Percent(83)) { title })
        assertTrue(saved.canResume(WatchedPolicy.Percent(83)) { title.copy(status = "ongoing") })
        assertFalse(saved.canResume(WatchedPolicy.Percent(83)) { title })
    }

    @Test
    fun syncingWholeSecondsKeepsCustomThresholdsAndRealRewatches() = runBlocking {
        val storage = PlaybackProgressStorage(RuntimeEnvironment.getApplication()).apply { switchProfile(1L) }
        storage.save(saved, 1)
        val sync = PendingHistorySync(storage, { _, _ -> error("already saved") }, { _, _ -> false })
        val rounded = saved.copy(positionMs = 83_000, updatedAtMs = 10_000)
        val merged = sync.reconcile(1, listOf(rounded), storage.readHistoryRevision()) { true }.single()
        assertTrue(merged.isEpisodeWatched(WatchedPolicy.Percent(83)))
        assertEquals(saved.positionMs, merged.positionMs)
        val rewatch = rounded.copy(positionMs = 10_000, updatedAtMs = 20_000)
        assertEquals(rewatch, sync.reconcile(1, listOf(rewatch), storage.readHistoryRevision()) { true }.single())
    }

    @Test
    fun remainingTimeReevaluatesShelfAndHistoryWithoutRewritingProgress() {
        val state = YummyDroidUiState(
            historyAnime = LoadState.Ready(listOf(title)),
            historyProgress = mapOf(title.id to saved),
            settings = AppSettings(watchedByRemainingTime = true),
        )
        val policy = state.settings.watchedPolicy
        val unfinished = state.copy(historyFilters = BrowseFilters(unfinishedOnly = true))
        assertEquals(emptyList(), unfinished.visibleHistoryAnime.readyListOrEmpty())
        assertEquals(listOf(title), state.visibleHistoryAnime.readyListOrEmpty())
        assertEquals(null, listOf(saved).latestUnfinishedAnime(emptyMap(), policy = policy) { title })
        assertTrue(saved.copy(episode = "1").canResume(policy) { title })
        assertTrue(saved.canResume(policy) { title.copy(status = "ongoing") })
        assertEquals(saved, state.historyProgress[title.id])
    }

    @Test
    fun repeatedWholeSecondSyncRetainsTimeLimitPrecisionEvenWhenNoPercentageChanged() = runBlocking {
        val storage = PlaybackProgressStorage(RuntimeEnvironment.getApplication()).apply { switchProfile(1L) }
        val precise = saved.copy(positionMs = 1_350_000, durationMs = 1_440_001)
        val remote = precise.copy(durationMs = 1_440_000, updatedAtMs = 10_000)
        val policy = WatchedPolicy.RemainingTime()
        assertTrue(remote.isEpisodeWatched(policy))
        assertFalse(precise.isEpisodeWatched(policy))
        for (percent in 50..100) {
            val percentPolicy = WatchedPolicy.Percent(percent)
            assertEquals(remote.isEpisodeWatched(percentPolicy), precise.isEpisodeWatched(percentPolicy))
        }
        storage.save(precise, 1)
        var writes = 0
        val sync = PendingHistorySync(storage, { _, _ -> writes++; false }, { _, _ -> false })
        repeat(2) {
            val merged = sync.reconcile(1, listOf(remote), storage.readHistoryRevision()) { true }
            storage.replaceAll(merged)
            assertEquals(precise.copy(updatedAtMs = 10_000), merged.single())
            assertFalse(merged.single().isEpisodeWatched(policy))
            assertTrue(storage.pendingChanges(1).isEmpty())
        }
        assertEquals(0, writes)
    }
}
