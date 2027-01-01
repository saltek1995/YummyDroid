package me.yummydroid.app

import me.yummydroid.app.data.SiteHistoryMode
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
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.WatchedPolicy
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
class WatchHistoryStartupCacheTest {
    @Test
    fun homeTabsKeepTheResumeHeaderAndObserveProgressUntilLeavingHome() = runBlocking<Unit> {
        val first = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val next = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val stored = storage(null).apply { replaceAll(listOf(first)) }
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
        val stored = storage(null).apply { replaceAll(listOf(newest, older)) }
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
        storage(null).replaceAll(listOf(unfinished, completed))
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
        val runtime = runtime(this, state, restarted, fetch = { _, offset ->
            if (offset > 0) emptyList() else {
                started.complete(Unit)
                response.await()
            }
        })
        runtime.syncPlaybackHistoryFromSite()
        withTimeout(5_000) { started.await() }
        assertEquals(listOf(1L), state.value.historyAnime.readyListOrEmpty().map { it.id })
        assertTrue(state.value.playbackHistoryLoading)
        response.complete(listOf(fresh))
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(2L), state.value.historyAnime.readyListOrEmpty().map { it.id })
        assertFalse(state.value.playbackHistoryLoading)
        assertEquals(listOf(fresh), PlaybackProgressStorage(RuntimeEnvironment.getApplication()).readForProfile(1))
    }

    @Test
    fun manualRefreshBypassesFreshCacheCoalescesTapsAndNeverImportsGuestHistory() = runBlocking {
        val guest = watchHistoryProgress(9, 90, updatedAtMs = 30)
        val old = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val fresh = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val stored = storage(null).apply {
            replaceAll(listOf(guest))
            switchProfile(1)
        }
        val state = state()
        val response = CompletableDeferred<List<PlaybackProgress>>()
        var fetches = 0
        val results = mutableListOf<Boolean>()
        val runtime = runtime(this, state, stored, fetch = { _, offset ->
            if (offset > 0) emptyList() else when (++fetches) {
                1 -> listOf(old)
                2 -> response.await()
                else -> error("Site unavailable")
            }
        })
        runtime.syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(old), stored.readAll())
        repeat(2) { runtime.syncPlaybackHistoryFromSite(onManualRefresh = { results += it }) }
        assertTrue(state.value.historyRefreshing)
        assertTrue(results.isEmpty())
        response.complete(listOf(fresh))
        coroutineContext.job.children.toList().joinAll()
        assertFalse(state.value.historyRefreshing)
        assertEquals(2, fetches)
        assertEquals(listOf(true), results)
        assertEquals(mapOf(2L to fresh), state.value.historyProgress)
        assertEquals(listOf(guest), stored.readForProfile(null))
        assertEquals(null, state.value.localWatchHistoryMergePrompt)

        runtime.syncPlaybackHistoryFromSite(onManualRefresh = { results += it })
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(true, false), results)
        assertEquals(listOf(fresh), stored.readAll())
        assertFalse(state.value.historyRefreshing)
        state.value = state.value.copy(forcedOfflineMode = true)
        runtime.syncPlaybackHistoryFromSite(onManualRefresh = { results += it })
        coroutineContext.job.children.toList().joinAll()
        assertEquals(3, fetches)
        assertEquals(listOf(true, false), results)
    }

    @Test
    fun manualHistoryRefreshReportsOneResultAfterVerificationAndPreservesTheCacheWhileWaiting() = runBlocking {
        val cached = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val fresh = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val stored = storage().apply { replaceAll(listOf(cached)) }
        val state = state()
        var retry: (suspend () -> Unit)? = null
        val results = mutableListOf<Boolean>()
        val runtime = runtime(this, state, stored, fetch = { _, offset ->
            if (retry == null) throw CaptchaRequiredException("Verification")
            if (offset == 0) listOf(fresh) else emptyList()
        }, captcha = { failure, action ->
            assertTrue(failure is CaptchaRequiredException)
            retry = action
            true
        })
        runtime.syncPlaybackHistoryFromSite(onManualRefresh = { results += it })
        coroutineContext.job.children.toList().joinAll()
        assertTrue(results.isEmpty())
        assertEquals(listOf(cached), stored.readAll())
        assertEquals(cached, state.value.historyProgress[cached.animeId])

        checkNotNull(retry).invoke()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(true), results)
        assertEquals(listOf(fresh), stored.readAll())
        assertEquals(mapOf(fresh.animeId to fresh), state.value.historyProgress)
    }

    @Test
    fun successfulEmptySiteHistoryRemovesCachedEntriesInsteadOfResurrectingThem() = runBlocking {
        val stored = storage().apply { replaceAll(listOf(watchHistoryProgress(1, 10, updatedAtMs = 10))) }
        val state = state()
        runtime(this, state, stored, fetch = { _, _ -> emptyList() }).syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertTrue(state.value.historyAnime.readyListOrEmpty().isEmpty())
        assertTrue(PlaybackProgressStorage(RuntimeEnvironment.getApplication()).readForProfile(1).isEmpty())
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
    fun readOnlyHistoryKeepsLocalPositionsWithoutUploadingThemOnLaterRefreshes() = runBlocking {
        val stored = storage()
        val local = watchHistoryProgress(1, 10, updatedAtMs = 10_000)
        val pending = PendingHistorySync(
            stored, save = { _, _ -> error("Read-only position uploaded") }, delete = { _, _ -> error("Unexpected delete") },
        )
        stored.save(local, 1, listOf(10, 11))
        check(stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize))
        val calls = mutableListOf<Long>()
        val after = PendingHistorySync(stored, { _, p -> calls += p.videoId; true }, { _, _ -> false })
        assertEquals(listOf(local), after.reconcile(1, emptyList(), stored.readHistoryRevision()) { true })
        assertTrue(calls.isEmpty())
        stored.save(local.copy(updatedAtMs = 20_000), 1, listOf(10, 11))
        check(stored.setHistoryMode(stored.viewer, SiteHistoryMode.Receive))
        pending.reconcile(1, emptyList(), stored.readHistoryRevision()) { true }
        assertEquals(listOf(10L, 11L), stored.pendingChanges(1).single().videoIds)
        after.reconcile(1, emptyList(), stored.readHistoryRevision()) { true }
        assertTrue(calls.isEmpty())
        check(stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize))
        after.reconcile(1, emptyList(), stored.readHistoryRevision()) { true }
        assertEquals(listOf(10L, 11L), calls)
    }

    @Test
    fun changingAccountHistorySettingsRejectsAnOldScreenAndStopsReadsWhileDisabled() = runBlocking {
        val stored = storage()
        val state = state()
        val local = watchHistoryProgress(1, 10, updatedAtMs = 10_000)
        stored.save(local, 1)
        var requests = 0
        val runtime = runtime(this, state, stored, fetch = { _, _ -> requests++; emptyList() })
        val owner = state.value.contentContext()
        runtime.setHistoryMode(owner, SiteHistoryMode.Disabled)
        coroutineContext.job.children.toList().joinAll()
        runtime.syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(0, requests)
        assertFalse(state.value.playbackHistoryLoading)
        assertEquals(local, state.value.historyProgress[1L])
        state.value = state.value.copy(contentSessionRevision = owner.sessionRevision + 1)
        runtime.setHistoryMode(owner, SiteHistoryMode.Synchronize)
        runtime.clearHistory(owner)
        assertEquals(SiteHistoryMode.Disabled, stored.historyMode(1))
        assertEquals(listOf(local), stored.readAll())
        runtime.setHistoryMode(state.value.contentContext(), SiteHistoryMode.Receive)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1, requests)
        runtime.clearHistory(state.value.contentContext())
        assertTrue(stored.readAll().isEmpty())
        assertTrue(state.value.historyProgress.isEmpty())
        assertEquals(SiteHistoryMode.Receive, stored.historyMode(1))
    }

    @Test
    fun offlineEpisodesSurviveRestartFailedUploadAndStaleSnapshotsUntilConfirmed() = runBlocking {
        val old = watchHistoryProgress(1, 10, positionMs = 1_000, updatedAtMs = 10_000).copy(groupKey = "")
        val local = old.copy(groupKey = "CVH|AniDub", positionMs = 1_890, updatedAtMs = 20_600)
        val completed = local.copy(videoId = 20, episode = "2", positionMs = 2_000, updatedAtMs = 21_200)
        val later = old.copy(videoId = 30, episode = "3")
        storage().apply {
            check(setHistoryMode(viewer, SiteHistoryMode.Synchronize))
            save(local, 1, listOf(10, 11))
            save(completed, 1)
        }
        val restarted = PlaybackProgressStorage(RuntimeEnvironment.getApplication())
        val state = state(offline = true)
        val calls = mutableListOf<Long>()
        var remote = listOf(old, later)
        val runtime = runtime(this, state, restarted, fetch = { _, offset ->
            if (offset == 0) remote else emptyList()
        }, upload = { profile, progress ->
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
        // The server acknowledges 1.890 s as 1 s. Retain the position that still
        // qualifies at 90%, but accept the server's timestamp and voice metadata.
        val acknowledged = remote.first().copy(positionMs = local.positionMs)
        assertEquals(listOf(acknowledged, completed, later), restarted.readAll())
        assertTrue(restarted.readAll().first().isEpisodeWatched(WatchedPolicy.Percent(90)))
        assertFalse(restarted.readAll().first().isEpisodeWatched())
        remote = listOf(old.copy(updatedAtMs = 20_000), completed.copy(groupKey = "", updatedAtMs = 21_000), later)
        refresh()
        assertTrue(restarted.pendingChanges().isEmpty())
        assertEquals(listOf(acknowledged, remote[1], later), restarted.readAll())
        // A later rewatch in the very same position second wins unchanged.
        remote = listOf(old.copy(updatedAtMs = 22_000), remote[1], later)
        refresh()
        assertEquals(remote, restarted.readAll())
        assertEquals(listOf(10L, 11L, 20L, 11L), calls)
    }

    @Test
    fun pendingResetHidesRemoteUntilDeletedAndDoesNotEraseRewatch() = runBlocking {
        val stored = storage()
        check(stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize))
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
        check(stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize))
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
            saveCachedAnime = {}, fetchHistoryPage = { _, _ -> emptyList() },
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

    @Test
    fun staleSnapshotCannotAcknowledgeAPlayerSaveMadeWhileWaitingForDelivery() = runBlocking {
        val stored = storage()
        stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize)
        val old = watchHistoryProgress(1, 10, updatedAtMs = 10_000)
        val newer = old.copy(positionMs = 1_500, updatedAtMs = 20_000)
        stored.save(old)
        val revision = stored.readHistoryRevision()
        val delivery = ClientProgressDelivery()
        val pending = PendingHistorySync(
            stored, { _, _ -> error("Stale refresh must not upload") },
            { _, _ -> error("Stale refresh must not delete") }, delivery,
        )
        delivery.record(old, this) { stored.save(newer) }
        val snapshot = pending.prepare(1, listOf(old), revision) { true }
        assertEquals(listOf(old), snapshot.rows)
        assertTrue(snapshot.acknowledgements.isEmpty())
        assertEquals(null, pending.commit(1, snapshot, revision) { true })
        assertEquals(newer, stored.read(1))
        assertEquals(newer, stored.pendingChanges(1).single().progress)
    }

    @Test
    fun historyTabWaitsForAQueuedRetryBeforeReadingTheJournal() = runBlocking {
        val stored = storage()
        stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize)
        val sample = watchHistoryProgress(1, 10, updatedAtMs = 10_000)
        val change = checkNotNull(stored.save(sample)?.change)
        val delivery = ClientProgressDelivery()
        var duplicateWrites = 0
        val pending = PendingHistorySync(stored, { _, _ -> duplicateWrites++; true }, { _, _ -> false }, delivery)
        val coordinator = WatchHistoryCoordinator(
            readProgress = stored::readAll, saveProgressIfNewer = {}, readHistoryRevision = stored::readHistoryRevision,
            replaceHistoryIfRevision = stored::replaceAllIfRevision, readCachedAnime = { emptyMap() },
            saveCachedAnime = {}, fetchHistoryPage = { _, _ -> emptyList() },
            fetchAnimeSummary = { watchHistoryAnime(it) }, pendingSync = pending, ioDispatcher = Dispatchers.Unconfined,
        )
        delivery.retry(sample, this) {
            assertTrue(stored.updatePending(change, change.copy(sent = true)))
        }
        coordinator.load(WatchHistoryRefreshPlan(false), { true }, {}, { false }, profileId = 1)
        assertEquals(0, duplicateWrites)
        assertEquals(change.copy(sent = true), stored.pendingPosition(1, sample))
    }

    @Test
    fun offlineEpisodeRemovalRetriesOnlySelectedIdsAndPreservesSiblingVoices() = runBlocking {
        val one = watchHistoryProgress(1, 10, updatedAtMs = 10_000)
        val otherVoice = one.copy(videoId = 12L, groupKey = "CVH|Other")
        val second = one.copy(videoId = 20L, episode = "2")
        val remote = listOf(one, otherVoice, second)
        val storage = storage()
        storage.replaceAll(remote)
        storage.setEpisodesWatchedIfCurrent(storage.viewer, mapOf(one to listOf(10L, 11L)), false)
        val restarted = PlaybackProgressStorage(RuntimeEnvironment.getApplication())
        restarted.switchProfile(1, restoreCachedSession = true)
        assertEquals(listOf(otherVoice, second), restarted.readForProfile(1))
        val deletes = mutableListOf<List<Long>>()
        val sync = PendingHistorySync(restarted, { _, _ -> error("No saves") }, { profile, ids ->
            assertEquals(1L, profile)
            deletes += ids
            deletes.size > 1
        })
        repeat(3) {
            val entries = sync.reconcile(1, remote, restarted.readHistoryRevision()) { true }
            assertEquals(listOf(otherVoice, second), entries)
        }
        assertEquals(listOf(listOf(10L, 11L), listOf(10L, 11L)), deletes)
        sync.reconcile(1, listOf(otherVoice, second), restarted.readHistoryRevision()) { true }
        assertTrue(restarted.pendingChanges().isEmpty())
    }

    @Test
    fun markedEpisodesRetryOnlyTheirFailedMirrorsAndKeepAnotherVoicesRemoteProgress() = runBlocking {
        val storage = storage()
        val one = watchHistoryProgress(1, 10, positionMs = 2_000L, updatedAtMs = 10_000)
        val otherVoice = one.copy(videoId = 12L, groupKey = "CVH|Other", updatedAtMs = 20_000)
        storage.setEpisodesWatchedIfCurrent(storage.viewer, mapOf(one to listOf(10L, 11L)), true)
        val writes = mutableListOf<Long>()
        val sync = PendingHistorySync(storage, { _, progress ->
            writes += progress.videoId
            writes.size != 2
        }, { _, _ -> error("No deletions") })
        repeat(2) {
            val entries = sync.reconcile(1, listOf(otherVoice), storage.readHistoryRevision()) { true }
            assertEquals(listOf(one, otherVoice), entries)
        }
        assertEquals(listOf(10L, 11L, 11L), writes)
        sync.reconcile(1, listOf(one, otherVoice), storage.readHistoryRevision()) { true }
        assertTrue(storage.pendingChanges().isEmpty())
    }

    @Test
    fun captchaRetryIsTrackedAndAcknowledgesOnlyAfterEveryMirrorSucceeds() = runBlocking {
        val stored = storage()
        val sample = watchHistoryProgress(1, 10, updatedAtMs = 8_000)
        val state = state().apply { value = value.copy(historyMode = SiteHistoryMode.Synchronize) }
        stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize)
        stored.save(sample, videoIds = listOf(10, 11))
        val change = checkNotNull(stored.pendingPosition(1, sample))
        val delivery = ClientProgressDelivery()
        val calls = mutableListOf<Long>()
        var retry: (suspend () -> Unit)? = null
        val runtime = runtime(
            this, state, stored, fetch = { _, _ -> error("Unexpected refresh") }, delivery = delivery,
            captcha = { _, action -> retry = action; true },
            upload = { owner, progress ->
                assertEquals(1L, owner)
                calls += progress.videoId
                if (calls.size == 2) throw java.io.IOException("Verification required")
                true
            },
        )
        val viewer = stored.viewer
        delivery.record(sample, this) { runtime.uploadPlaybackProgressToSite(change, viewer, 0, it) }
        delivery.awaitRecorded()
        assertEquals(change, stored.pendingPosition(1, sample))
        checkNotNull(retry).invoke()
        delivery.awaitRecorded()
        assertEquals(listOf(10L, 11L, 10L, 11L), calls)
        assertEquals(change.copy(sent = true), stored.pendingPosition(1, sample))
    }

    @Test
    fun staleCaptchaCannotReplaceQueuedSamplesOrAuthorizeADifferentSession() = runBlocking {
        val stored = storage()
        val sample = watchHistoryProgress(1, 10, updatedAtMs = 8_000)
        val state = state().apply { value = value.copy(historyMode = SiteHistoryMode.Synchronize) }
        stored.setHistoryMode(stored.viewer, SiteHistoryMode.Synchronize)
        stored.save(sample, videoIds = listOf(10, 11))
        val change = checkNotNull(stored.pendingPosition(1, sample))
        val delivery = ClientProgressDelivery()
        val calls = mutableListOf<PlaybackProgress>()
        var retry: (suspend () -> Unit)? = null
        val runtime = runtime(
            this, state, stored, fetch = { _, _ -> error("Unexpected refresh") }, delivery = delivery,
            captcha = { _, action -> retry = action; true },
            upload = { _, progress ->
                calls += progress
                if (calls.size == 1) throw java.io.IOException("Verification required")
                true
            },
        )
        val viewer = stored.viewer
        delivery.record(sample, this) { runtime.uploadPlaybackProgressToSite(change, viewer, 0, it) }
        delivery.awaitRecorded()
        val resume = checkNotNull(retry)
        state.value = state.value.copy(forcedOfflineMode = true)
        resume()
        delivery.awaitRecorded()
        state.value = state.value.copy(forcedOfflineMode = false)
        stored.save(sample, videoIds = listOf(10, 12))
        resume()
        delivery.awaitRecorded()
        assertEquals(listOf(sample), calls)
        assertFalse(checkNotNull(stored.pendingPosition(1, sample)).sent)

        stored.save(sample, videoIds = change.videoIds)
        state.value = state.value.copy(contentSessionRevision = 1)
        resume()
        delivery.awaitRecorded()
        assertEquals(listOf(sample), calls)
        assertEquals(change, stored.pendingPosition(1, sample))

        val latest = sample.copy(positionMs = 500, updatedAtMs = 9_000)
        stored.save(latest, videoIds = listOf(10))
        val replacement = checkNotNull(stored.pendingPosition(1, latest))
        delivery.record(latest, this) { runtime.uploadPlaybackProgressToSite(replacement, stored.viewer, 1, it) }
        resume()
        delivery.awaitRecorded()
        assertEquals(listOf(sample, latest), calls)
        assertEquals(replacement.copy(sent = true), stored.pendingPosition(1, latest))
    }

    @Test
    fun onlyGuestEntriesAreOfferedAndUploadedAfterExplicitConfirmation() = runBlocking {
        val guest = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val otherAccount = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val stored = storage(null)
        stored.save(guest)
        stored.switchProfile(2)
        stored.replaceAll(listOf(otherAccount))
        val state = state()
        val uploads = mutableListOf<Pair<Long, PlaybackProgress>>()
        val runtime = runtime(this, state, stored, fetch = { _, _ -> emptyList() }, upload = { profile, progress ->
            uploads += profile to progress
            true
        })
        runtime.historySession.commit(null, 1L, ViewerActivation.Interactive)
        runtime.syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(guest), state.value.localWatchHistoryMergePrompt?.entries)
        assertTrue(uploads.isEmpty())
        assertTrue(stored.readAll().isEmpty())
        runtime.answerGuestHistory(checkNotNull(state.value.localWatchHistoryMergePrompt), accept = true)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(1L to guest), uploads)
        assertEquals(listOf(guest), stored.readAll())
        assertEquals(listOf(otherAccount), stored.readForProfile(2))
        assertEquals(listOf(guest), stored.readForProfile(null))
    }

    @Test
    fun failedConfirmationCannotUploadGuestEntriesOnAnUnrelatedRefresh() = runBlocking {
        val guest = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val stored = storage(null).apply { save(guest) }
        val state = state()
        val uploads = mutableListOf<PlaybackProgress>()
        var attempts = 0
        val runtime = runtime(this, state, stored, fetch = { _, _ ->
            if (++attempts == 2) throw java.io.IOException("offline")
            emptyList()
        }, upload = { _, progress -> uploads += progress; true })
        runtime.historySession.commit(null, 1L, ViewerActivation.Interactive)
        runtime.syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(guest), state.value.localWatchHistoryMergePrompt?.entries)
        runtime.answerGuestHistory(checkNotNull(state.value.localWatchHistoryMergePrompt), accept = true)
        coroutineContext.job.children.toList().joinAll()
        runtime.syncPlaybackHistoryFromSite(onManualRefresh = {})
        coroutineContext.job.children.toList().joinAll()
        assertEquals(3, attempts)
        assertTrue(uploads.isEmpty())
        assertEquals(listOf(guest), stored.readForProfile(null))
        assertTrue(stored.readAll().isEmpty())
    }

    @Test
    fun switchingAccountsOfflinePublishesOnlyTheSelectedProfilesHistory() = runBlocking {
        val first = watchHistoryProgress(1, 10, updatedAtMs = 10)
        val second = watchHistoryProgress(2, 20, updatedAtMs = 20)
        val stored = storage().apply {
            replaceAll(listOf(first))
            switchProfile(2)
            replaceAll(listOf(second))
        }
        val state = state(offline = true)
        val runtime = runtime(this, state, stored, fetch = { _, _ -> error("Offline") })
        for ((profile, expected) in listOf(1L to first, 2L to second, 1L to first)) {
            runtime.switchProfile(profile)
            state.value = state.value.copy(auth = AuthUiState(profile = UserProfile(profile, "Viewer", "")))
            runtime.syncPlaybackHistoryFromSite()
            coroutineContext.job.children.toList().joinAll()
            assertEquals(mapOf(expected.animeId to expected), state.value.historyProgress)
            assertEquals(listOf(expected.animeId), state.value.historyAnime.readyListOrEmpty().map { it.id })
        }
    }

    private fun state(offline: Boolean = false) = MutableStateFlow(YummyDroidUiState(
        auth = AuthUiState(profile = UserProfile(1, "User", "")),
        forcedOfflineMode = offline,
    ))

    private fun storage(profileId: Long? = 1): PlaybackProgressStorage {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("yummydroid_playback_progress", Context.MODE_PRIVATE)
            .edit().clear().commit()
        return PlaybackProgressStorage(context).apply { switchProfile(profileId) }
    }

    private fun runtime(
        scope: CoroutineScope,
        state: MutableStateFlow<YummyDroidUiState>,
        storage: PlaybackProgressStorage,
        fetch: suspend (Int, Int) -> List<PlaybackProgress>,
        readCachedAnime: (Collection<Long>) -> Map<Long, Anime> = { emptyMap() },
        delivery: ClientProgressDelivery = ClientProgressDelivery(),
        captcha: (Throwable, suspend () -> Unit) -> Boolean = { _, _ -> false },
        upload: suspend (Long, PlaybackProgress) -> Boolean = { _, _ -> error("Unexpected upload") },
    ): PlaybackHistoryStateRuntime {
        val coordinator = WatchHistoryCoordinator(
            pendingSync = PendingHistorySync(storage, upload, { _, _ -> false }, delivery),
            readProgress = storage::readAll,
            saveProgressIfNewer = { storage.saveIfNewer(it) },
            replaceProgressHistory = storage::replaceAll,
            readHistoryRevision = storage::readHistoryRevision,
            replaceHistoryIfRevision = storage::replaceAllIfRevision,
            readCachedAnime = readCachedAnime,
            saveCachedAnime = {},
            fetchHistoryPage = fetch,
            fetchAnimeSummary = { error("Missing summaries must use persisted progress") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        return PlaybackHistoryStateRuntime(
            scope = scope,
            uiState = state,
            playbackProgressStorage = storage,
            watchHistoryCoordinator = coordinator,
            playbackProgressOperations = delivery,
            playbackHistoryOperations = LatestStateOperationCoordinator(
                onActiveChanged = { state.value = state.value.copy(historyRefreshing = it) },
            ),
            profilePlaybackHistoryCache = ProfilePlaybackHistoryCache(),
            saveProgressToSite = upload,
            requestCaptchaRetry = captcha,
            isActiveProfile = { !state.value.forcedOfflineMode && state.value.auth.profile?.id == it },
        ).also { it.switchProfile(state.value.auth.profile?.id, restoreCachedSession = true) }
    }
}
