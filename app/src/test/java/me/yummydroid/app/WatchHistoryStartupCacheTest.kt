package me.yummydroid.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class WatchHistoryStartupCacheTest {
    @Test
    fun homeTabsKeepTheResumeHeaderAndObserveProgressUntilLeavingHome() = runBlocking<Unit> {
        val first = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val next = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val stored = storage().apply { replaceAll(listOf(first)) }
        val home = MutableStateFlow(YummyDroidUiState())
        val summaries = HistoryAnimeCacheStorage(RuntimeEnvironment.getApplication())
        val observer = launch { observeShelfResume(home, stored, summaries) }
        try {
            withTimeout(5_000) {
                home.first { it.shelfResume == first }
                home.value = home.value.copy(homeSection = BrowseSection.Schedule)
                stored.save(next)
                home.first { it.shelfResume == next }
                home.value = home.value.copy(homeSection = BrowseSection.Catalog)
                assertEquals(next, home.value.shelfResume)
                home.value = home.value.copy(route = AppRoute.Details(2))
                home.first { it.shelfResume == null }
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun shelfReactsToMarksWithoutAnotherPlaybackSaveAndSkipsOlderEpisodesOfFinishedTitles() = runBlocking<Unit> {
        val older = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val newest = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val earlyEpisode = watchHistoryProgress(3, 30, updatedAtMs = 30)
        val finale = watchHistoryProgress(3, 31, "2", 580_000, 600_000, 40).copy(posterUrl = "poster")
        val stored = storage().apply { replaceAll(listOf(earlyEpisode, newest, finale, older)) }
        val state = state().apply { value = value.copy(cardAnimeMarksReady = true) }
        val watched = UserAnimeMark(list = UserAnimeListMark.Watched)
        val summaries = HistoryAnimeCacheStorage(RuntimeEnvironment.getApplication())
        summaries.save(watchHistoryAnime(3).copy(status = "released", episodeCount = 2, episodeAired = 2))
        val observer = launch { observeShelfResume(state, stored, summaries) }
        try {
            withTimeout(5_000) {
                state.first { it.shelfResume == newest }
                state.value = state.value.copy(cardAnimeMarks = mapOf(2L to watched))
                state.first { it.shelfResume == older }
                state.value = state.value.copy(cardAnimeMarks = mapOf(1L to watched, 2L to watched))
                state.first { it.shelfResume == null }
                state.value = state.value.copy(cardAnimeMarks = emptyMap())
                state.first { it.shelfResume == newest }
                stored.save(newest.copy(positionMs = newest.durationMs, updatedAtMs = 50))
                state.first { it.shelfResume == older }
                state.value = state.value.copy(route = AppRoute.Details(1))
                state.first { it.shelfResume == null }
                stored.clear()
                state.value = state.value.copy(route = AppRoute.Home)
                stored.save(earlyEpisode)
                state.first { it.shelfResume == earlyEpisode }
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun shelfReevaluatesTheFinaleWhenSyncedMetadataArrivesAfterProgress() = runBlocking<Unit> {
        val older = watchHistoryProgress(10, 100, updatedAtMs = 10)
        val newest = watchHistoryProgress(11, 110, "12", 1_390_000, 1_440_000, 20).copy(posterUrl = "poster")
        val stored = storage().apply { replaceAll(listOf(newest, older)) }
        val state = MutableStateFlow(YummyDroidUiState())
        val observer = launch { observeShelfResume(state, stored, HistoryAnimeCacheStorage(RuntimeEnvironment.getApplication())) }
        try {
            withTimeout(5_000) {
                state.first { it.shelfResume == newest }
                val title = watchHistoryAnime(11).copy(status = "released", episodeCount = 12, episodeAired = 12)
                state.value = state.value.copy(historyAnime = LoadState.Ready(listOf(title)))
                state.first { it.shelfResume == older }
                assertEquals(newest, stored.read(11))
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun repeatedWholeSecondSyncCannotMoveProgressAcrossTheFinaleThreshold() = runBlocking {
        val stored = storage()
        val above = watchHistoryProgress(1, 10, "2", 114_001, 120_000, 10_251)
        val below = watchHistoryProgress(2, 20, "2", 115_000, 121_500, 20_900)
        stored.save(above, 1)
        stored.save(below, 1)
        val pending = PendingHistorySync(stored, { _, _ -> error("already saved") }, { _, _ -> false })
        val remote = listOf(
            above.copy(positionMs = 114_000, updatedAtMs = 10_000),
            below.copy(durationMs = 121_000, updatedAtMs = 20_000),
        )
        repeat(2) {
            stored.replaceAll(pending.reconcile(1, remote, stored.readHistoryRevision()) { true })
            assertEquals(above.copy(updatedAtMs = 10_000), stored.read(1))
            assertEquals(below.copy(updatedAtMs = 20_000), stored.read(2))
            assertTrue(stored.pendingChanges(1).isEmpty())
        }
    }

    @Test
    fun repeatedRemoteAcknowledgementRetainsCompletionAndSubsecondOrderingButAllowsRewatch() = runBlocking {
        val finished = watchHistoryProgress(1, 10, "1", 600_765, 600_765, 10_251)
        val partial = watchHistoryProgress(2, 20, "3", 42_500, 600_000, 10_900)
        val stored = storage()
        stored.save(finished, 1)
        stored.save(partial, 1)
        val pending = PendingHistorySync(stored, { _, _ -> error("already saved") }, { _, _ -> false })
        val remote = listOf(
            finished.copy(groupKey = "", positionMs = 600_000, durationMs = 0, updatedAtMs = 10_000),
            partial.copy(groupKey = "", positionMs = 42_000, updatedAtMs = 10_000),
        )
        repeat(2) {
            stored.replaceAll(pending.reconcile(1, remote, stored.readHistoryRevision()) { true })
            assertTrue(stored.pendingChanges(1).isEmpty())
            assertEquals(finished.copy(groupKey = ""), stored.read(1))
            assertEquals(remote.last().copy(updatedAtMs = partial.updatedAtMs), stored.readAll().latestUnfinishedAnime(emptyMap()))
        }
        val rewatch = remote.first().copy(positionMs = 10_000, updatedAtMs = 12_000)
        val refreshed = pending.reconcile(1, listOf(rewatch), stored.readHistoryRevision()) { true }
        assertEquals(rewatch, refreshed.latestUnfinishedAnime(emptyMap()))
    }

    @Test
    fun guestShelfRestoresUnfinishedPlaybackAfterRestartAndFollowsReset() = runBlocking {
        val unfinished = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val completed = watchHistoryProgress(2, 20, positionMs = 2_000, updatedAtMs = 20)
        storage().replaceAll(listOf(unfinished, completed))
        val app = RuntimeEnvironment.getApplication()
        val restarted = PlaybackProgressStorage(app)
        val guest = MutableStateFlow(YummyDroidUiState())
        val observer = launch { observeShelfResume(guest, restarted, HistoryAnimeCacheStorage(app)) }
        try {
            withTimeout(5_000) {
                guest.first { it.shelfResume == unfinished }
                val next = watchHistoryProgress(3, 30, updatedAtMs = 30)
                restarted.save(next)
                guest.first { it.shelfResume == next }
                restarted.clearAnime(3)
                guest.first { it.shelfResume == unfinished }
                restarted.clear()
                guest.first { it.shelfResume == null }
                assertTrue(guest.value.playbackHistory.isEmpty())
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun startupPublishesPersistedHistoryBeforeSiteResponseAndReplacesItAfterwards() = runBlocking {
        val stored = storage()
        val old = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val fresh = watchHistoryProgress(2, 20, updatedAtMs = 20)
        stored.replaceAll(listOf(old))
        // A new storage instance models the next application startup.
        val restarted = PlaybackProgressStorage(RuntimeEnvironment.getApplication())
        val state = state()
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<List<PlaybackProgress>>()
        val runtime = runtime(this, state, restarted, fetch = { _, _ ->
            started.complete(Unit)
            response.await()
        })
        runtime.syncPlaybackHistoryFromSite()
        withTimeout(5_000) { started.await() }
        assertEquals(listOf(1L), state.value.historyAnime.readyListOrEmpty().map { it.id })
        assertTrue(state.value.playbackHistoryLoading)
        response.complete(listOf(fresh))
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(2L), state.value.historyAnime.readyListOrEmpty().map { it.id })
        assertFalse(state.value.playbackHistoryLoading)
        assertEquals(listOf(fresh), PlaybackProgressStorage(RuntimeEnvironment.getApplication()).readAll())
    }

    @Test
    fun successfulEmptySiteHistoryRemovesCachedEntriesInsteadOfResurrectingThem() = runBlocking {
        val stored = storage().apply { replaceAll(listOf(watchHistoryProgress(1, 10, updatedAtMs = 10))) }
        val state = state()
        runtime(this, state, stored, fetch = { _, _ -> emptyList() }).syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertTrue(state.value.historyAnime.readyListOrEmpty().isEmpty())
        assertTrue(PlaybackProgressStorage(RuntimeEnvironment.getApplication()).readAll().isEmpty())
        assertFalse(state.value.playbackHistoryLoading)
    }

    @Test
    fun failedRefreshKeepsPersistedHistoryVisible() = runBlocking {
        val progress = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val stored = storage().apply { replaceAll(listOf(progress)) }
        val state = state()
        runtime(this, state, stored, fetch = { _, _ -> error("site unavailable") },
            readCachedAnime = { ids -> ids.associateWith(::watchHistoryAnime) }).syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(1L), state.value.historyAnime.readyListOrEmpty().map { it.id })
        assertEquals(listOf(progress), stored.readAll())
        assertFalse(state.value.playbackHistoryLoading)
    }

    @Test
    fun offlineStartupUsesCachedMetadataAndProgressWithoutAnyNetworkRequests() = runBlocking {
        val stored = storage().apply { replaceAll(listOf(watchHistoryProgress(1, 10, updatedAtMs = 10))) }
        val state = state(offline = true)
        val cachedAnime = watchHistoryAnime(1).copy(title = "Saved full title", year = 2024, rating = 9.0)
        runtime(this, state, stored,
            fetch = { _, _ -> error("Offline startup must not request history") },
            readCachedAnime = { mapOf(1L to cachedAnime) },
        ).syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(cachedAnime), state.value.historyAnime.readyListOrEmpty())
        assertFalse(state.value.playbackHistoryLoading)
    }

    @Test
    fun accountSwitchWhileReadingCacheRejectsObsoleteSnapshot() = runBlocking {
        val stored = storage().apply { replaceAll(listOf(watchHistoryProgress(1, 10, updatedAtMs = 10))) }
        val state = state()
        runtime(this, state, stored,
            fetch = { _, _ -> error("An obsolete startup must not refresh history") },
            readCachedAnime = {
                state.value = state.value.copy(auth = AuthUiState(profile = UserProfile(2, "Other", "")))
                emptyMap()
            },
        ).syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertTrue(state.value.historyAnime.readyListOrEmpty().isEmpty())
    }

    @Test
    fun offlineEpisodesSurviveRestartFailedUploadAndStaleSnapshotsUntilConfirmed() = runBlocking {
        val old = watchHistoryProgress(1, 10, positionMs = 1_000, updatedAtMs = 10_000).copy(groupKey = "")
        val local = old.copy(groupKey = "CVH|AniDub", positionMs = 1_890, updatedAtMs = 20_600)
        val completed = local.copy(videoId = 20, episode = "2", positionMs = 2_000, updatedAtMs = 21_200)
        val later = old.copy(videoId = 30, episode = "3")
        storage().apply {
            save(local, 1, listOf(10, 11))
            save(completed, 1)
        }
        val restarted = PlaybackProgressStorage(RuntimeEnvironment.getApplication())
        val state = state(offline = true)
        val calls = mutableListOf<Long>()
        var remote = listOf(old, later)
        val runtime = runtime(this, state, restarted, fetch = { _, _ -> remote }, upload = { profile, progress ->
            check(profile == 1L)
            calls += progress.videoId
            if (calls.size == 2) throw java.io.IOException("No connection")
            true
        })
        suspend fun refresh() {
            runtime.syncPlaybackHistoryFromSite()
            coroutineContext.job.children.toList().joinAll()
        }
        refresh()
        assertTrue(calls.isEmpty())
        state.value = state.value.copy(forcedOfflineMode = false)
        refresh()
        assertEquals(listOf(10L, 11L, 20L), calls)
        assertEquals(completed, state.value.historyProgress[1L])
        assertEquals(listOf(local, completed, later), restarted.readAll())
        remote = listOf(old.copy(updatedAtMs = 20_000), later)
        refresh()
        refresh()
        assertEquals(listOf(10L, 11L, 20L, 11L), calls)
        assertEquals(listOf(remote.first(), completed, later), restarted.readAll())
        remote = listOf(old.copy(updatedAtMs = 20_000), completed.copy(groupKey = "", updatedAtMs = 21_000), later)
        refresh()
        assertTrue(restarted.pendingChanges().isEmpty())
        assertEquals(remote, restarted.readAll())
    }

    @Test
    fun pendingResetHidesRemoteUntilDeletedAndDoesNotEraseRewatch() = runBlocking {
        val stored = storage()
        val remote = watchHistoryProgress(1, 10, updatedAtMs = 1_000)
        stored.save(remote, 1)
        stored.clearAnime(1, 1, listOf(10))
        val rewatch = remote.copy(positionMs = 500, updatedAtMs = System.currentTimeMillis() + 1_000)
        stored.save(rewatch, 1)
        val calls = mutableListOf<String>()
        val pending = PendingHistorySync(
            stored,
            save = { _, _ -> calls += "save"; true },
            delete = { _, ids -> calls += "delete " + ids.single(); calls.size > 1 },
        )
        repeat(2) {
            assertEquals(listOf(rewatch), pending.reconcile(1, listOf(remote), stored.readHistoryRevision()) { true })
        }
        assertEquals(listOf("delete 10", "delete 10", "save"), calls)
        pending.reconcile(1, listOf(rewatch), stored.readHistoryRevision()) { true }
        assertTrue(stored.pendingChanges().isEmpty())
    }

    @Test
    fun historyTabProtectsPendingProgressAndRejectsLateAcknowledgement() = runBlocking {
        val stored = storage()
        val local = watchHistoryProgress(1, 10, updatedAtMs = 10_000)
        val next = local.copy(positionMs = 1_800, updatedAtMs = 12_000)
        stored.save(local, 1)
        var uploads = 0
        val pending = PendingHistorySync(stored, { _, _ ->
            uploads++
            if (uploads == 1) stored.save(next, 1)
            true
        }, { _, _ -> false })
        val coordinator = WatchHistoryCoordinator(
            readProgress = stored::readAll, saveProgressIfNewer = {}, readHistoryRevision = stored::readHistoryRevision,
            replaceHistoryIfRevision = stored::replaceAllIfRevision, readCachedAnime = { emptyMap() },
            saveCachedAnime = {}, fetchHistoryPage = { _, _ -> emptyList() }, uploadProgress = { false },
            fetchAnimeSummary = { watchHistoryAnime(it) }, pendingSync = pending,
        )
        assertTrue(pending.reconcile(2, emptyList(), stored.readHistoryRevision()) { true }.isEmpty())
        assertEquals(0, uploads)
        repeat(2) {
            coordinator.load(WatchHistoryRefreshPlan(false), { true }, {}, { false }, profileId = 1)
            assertEquals(next, stored.read(1))
            assertEquals(next, stored.pendingChanges(1).single().progress)
        }
        assertEquals(2, uploads)
        val newer = next.copy(groupKey = "", updatedAtMs = 15_000, positionMs = 400)
        assertEquals(listOf(newer), pending.reconcile(1, listOf(newer), stored.readHistoryRevision()) { true })
        assertTrue(stored.pendingChanges().isEmpty())
    }

    private fun state(offline: Boolean = false) = MutableStateFlow(YummyDroidUiState(
        auth = AuthUiState(profile = UserProfile(1, "User", "")),
        forcedOfflineMode = offline,
    ))

    private fun storage(): PlaybackProgressStorage {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("yummydroid_playback_progress", Context.MODE_PRIVATE)
            .edit().clear().commit()
        return PlaybackProgressStorage(context)
    }

    private fun runtime(
        scope: CoroutineScope,
        state: MutableStateFlow<YummyDroidUiState>,
        storage: PlaybackProgressStorage,
        fetch: suspend (Int, Int) -> List<PlaybackProgress>,
        readCachedAnime: (Collection<Long>) -> Map<Long, Anime> = { emptyMap() },
        upload: suspend (Long, PlaybackProgress) -> Boolean = { _, _ -> error("Unexpected upload") },
    ): PlaybackHistoryStateRuntime {
        val coordinator = WatchHistoryCoordinator(
            pendingSync = PendingHistorySync(storage, upload) { _, _ -> false },
            readProgress = storage::readAll,
            saveProgressIfNewer = { storage.saveIfNewer(it) },
            replaceProgressHistory = storage::replaceAll,
            readHistoryRevision = storage::readHistoryRevision,
            replaceHistoryIfRevision = storage::replaceAllIfRevision,
            readCachedAnime = readCachedAnime,
            saveCachedAnime = {},
            fetchHistoryPage = fetch,
            uploadProgress = { error("A cached snapshot must not upload progress") },
            fetchAnimeSummary = { error("Missing summaries must use persisted progress") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        return PlaybackHistoryStateRuntime(
            scope = scope,
            uiState = state,
            playbackProgressStorage = storage,
            watchHistoryCoordinator = coordinator,
            playbackProgressOperations = KeyedLatestStateOperationCoordinator(),
            playbackHistoryOperations = LatestStateOperationCoordinator(),
            profilePlaybackHistoryCache = ProfilePlaybackHistoryCache(),
            saveProgressToSite = { _, _ -> error("A cached snapshot must not upload progress") },
            requestCaptchaRetry = { _, _ -> false },
            isActiveProfile = { !state.value.forcedOfflineMode && state.value.auth.profile?.id == it },
        )
    }
}
