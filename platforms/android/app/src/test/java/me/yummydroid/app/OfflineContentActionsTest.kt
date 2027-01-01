package me.yummydroid.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.uiLanguage
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class OfflineContentActionsTest : OfflineGuestFixture() {
    private val video = planEpisode(11)
    private val videos = listOf(video, planEpisode(12, episode = "2"))
    private val plan = testDownloadPlan(videos, voices = listOf(video)).plan
    private val viewer = UserProfile(42, "Viewer", "")

    @Test
    fun batchIsSavedForItsViewerBeforeOpeningDownloads() = withActions {
        runtime.downloadAllVideosForOffline(plan)
        maintenance.awaitPending()
        val intent = takeCommand()
        assertEquals(DOWNLOAD_ACTION_PLAN, intent.action)
        assertEquals(viewer.id.downloadOwnerKey, intent.getStringExtra(DOWNLOAD_EXTRA_OWNER))
        assertEquals(plan.animeId, intent.getLongExtra(DOWNLOAD_EXTRA_ANIME_ID, 0))
        val id = assertNotNull(intent.getStringExtra(DOWNLOAD_EXTRA_PLAN_ID))
        assertEquals(plan, DownloadPlanStorage(app, viewer.id).read(id))
        assertNull(DownloadPlanStorage(app, null).read(id))
        assertEquals(BrowseSection.Downloads, state.homeSection)
        assertTrue(state.offlineDownload.isRunning)
        assertNull(state.offlineDownload.videoId)
        assertEquals(app.getString(R.string.ui_added), state.offlineDownload.message)
    }

    @Test
    fun singleEpisodeKeepsTheRequestedQualityAndSource() = withActions {
        runtime.downloadVideoForOffline(video, PreferredQuality.P720)
        val target = assertNotNull(takeCommand().downloadTarget())
        assertEquals(video.id, target.videoId)
        assertEquals(video.animeId, target.animeId)
        assertEquals(video.downloadSourceKey, target.sourceKey)
        assertEquals(video.playerId, target.playerId)
        assertEquals(PreferredQuality.P720.name, target.preferredQualityName)
        assertEquals(video.id, state.offlineDownload.videoId)
        assertEquals(1L, state.offlineDownload.startNonce)
    }

    @Test
    fun leavingDetailsWhileThePlanIsPendingDoesNotRedirectTheNewScreen() = withActions {
        runtime.downloadAllVideosForOffline(plan)
        state = state.copy(route = AppRoute.Home, homeSection = BrowseSection.History)
        maintenance.awaitPending()
        assertEquals(plan.id, takeCommand().getStringExtra(DOWNLOAD_EXTRA_PLAN_ID))
        assertEquals(AppRoute.Home, state.route)
        assertEquals(BrowseSection.History, state.homeSection)
        assertEquals(OfflineDownloadUiState(), state.offlineDownload)
    }

    @Test
    fun switchingAccountsDiscardsPendingAndStaleRequests() = withActions {
        runtime.downloadAllVideosForOffline(plan)
        DownloadCenter.switchAccount(app, null)
        maintenance.awaitPending()
        runtime.downloadAllVideosForOffline(plan)
        runtime.downloadVideoForOffline(video)
        maintenance.awaitPending()
        assertNull(DownloadPlanStorage(app, viewer.id).read(plan.id))
        assertNull(DownloadPlanStorage(app, null).read(plan.id))
        assertNull(shadowOf(app).nextStartedService)
        assertEquals(OfflineDownloadUiState(), state.offlineDownload)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun savedTitleCannotStartANewBatchEvenWithTheOnlineCatalogUnderneath() = withActions {
        state = state.copy(savedTitleId = video.animeId)
        assertFalse(state.forcedOfflineMode)
        runtime.downloadAllVideosForOffline(plan)
        maintenance.awaitPending()
        assertEquals(app.getString(R.string.ui_download_unavailable_offline), state.offlineDownload.message)
        assertFalse(state.offlineDownload.isRunning)
        assertNull(shadowOf(app).nextStartedService)
        assertNull(DownloadPlanStorage(app, viewer.id).read(plan.id))
    }

    class ServiceUnavailableApplication : Application() {
        override fun startForegroundService(service: Intent): ComponentName? = null
    }

    @Test
    @Config(application = ServiceUnavailableApplication::class)
    fun refusedServiceStartReportsFailureAndReleasesTheReservation() = withActions {
        runtime.downloadVideoForOffline(video)
        assertEquals(listOf(app.getString(R.string.ui_download_start_failed)), notices)
        assertTrue(DownloadService.commands.isIdle())
        assertEquals(AppRoute.Details(video.animeId), state.route)
        assertEquals(OfflineDownloadUiState(), state.offlineDownload)
    }

    @Test
    fun clearingGuestCacheRemovesLocalContentAndOnlyTheGuestsQueueAndPlans() {
        saveEpisode()
        val guestPlans = DownloadPlanStorage(app, null)
        val otherPlans = DownloadPlanStorage(app, viewer.id)
        guestPlans.save(plan)
        otherPlans.save(plan)
        val history = HistoryAnimeCacheStorage(app)
        history.save(hostAnime(video.animeId))
        val cached = app.cacheDir.resolve("fixture").apply { writeText("temporary") }
        withGuest {
            assertEquals(video.animeId, uiState.value.offlineEntries.readyListOrEmpty().single().anime.id)
            DownloadCenter.addTask(video.animeId, video.id, "Title", "Episode 1")
            awaitState("queued episode visible") { it.downloadQueue.tasks.isNotEmpty() }
            val cleared = app.localizedString(R.string.ui_cache_cleared, uiState.value.settings.uiLanguage)
            clearAppContentCache()
            // Queue and inventory changes can arrive before the cache directories are cleared.
            awaitState("cache cleanup completed with an empty inventory and queue") {
                it.offlineDownload.message == cleared && it.offlineEntries.readyDataOrNull()?.isEmpty() == true &&
                    it.downloadQueue.tasks.isEmpty()
            }
            assertNull(OfflineAnimeStorage(app).read(video.animeId))
            assertNull(guestPlans.read(plan.id))
            assertEquals(plan, otherPlans.read(plan.id))
            assertNull(history.read(video.animeId))
            assertFalse(cached.exists())
            assertTrue(uiState.value.forcedOfflineMode)
        }
    }

    private fun takeCommand(): Intent {
        // Robolectric records this intent without starting a worker or resolving media.
        val intent = assertNotNull(shadowOf(app).nextStartedService)
        DownloadService.commands.discard(assertNotNull(intent.getStringExtra(DOWNLOAD_EXTRA_COMMAND_ID)))
        assertEquals(DownloadService::class.java.name, intent.component?.className)
        return intent
    }

    private fun withActions(test: suspend OfflineRuntimeFixture.() -> Unit) =
        withOfflineRuntime(app, YummyDroidUiState(route = AppRoute.Details(video.animeId), auth = AuthUiState(profile = viewer)), test)
}
