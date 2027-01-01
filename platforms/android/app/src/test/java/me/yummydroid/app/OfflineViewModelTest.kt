package me.yummydroid.app

import android.app.Application
import android.net.ConnectivityManager
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.hasInternetConnection
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class OfflineViewModelTest : OfflineGuestFixture() {
    @Test
    fun resettingGuestFiltersKeepsDownloadsVisibleAndPreservesPlaybackSettings() {
        val saved = BrowseFilters(fromYear = 2020, userMarks = setOf("favorite"))
        withGuest(defaults.copy(savedBrowseFilters = saved)) {
            assertEquals(saved.copy(userMarks = emptySet()), uiState.value.filters)
            updateSettings(uiState.value.settings.copy(seekSeconds = 15))
            resetFilters()
            assertEquals(BrowseFilters(), uiState.value.filters)
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
            val storage = AppSettingsStorage(app)
            awaitState("guest settings persisted") {
                val persisted = storage.read()
                persisted.seekSeconds == 15 && persisted.savedBrowseFilters == BrowseFilters()
            }
        }
    }

    @Test
    fun unavailableSearchKeepsIndependentRecentListsAndOnlyDismissesTheCurrentNotice() {
        val history = SearchHistoryStorage(app)
        history.add("Catalog title")
        history.add("History title", catalog = false)
        withGuest {
            awaitState("guest queries restored") { it.searchHistory == listOf("Catalog title") }
            editSearchHistory("Catalog title", catalog = true, restoreAt = null)
            assertTrue(uiState.value.searchHistory.isEmpty())
            editSearchHistory("Catalog title", catalog = true, restoreAt = 0)
            selectSearchHistoryQuery("Catalog title")
            val first = assertNotNull(uiState.value.playerNotice)
            updateFilters(BrowseFilters(fromYear = 2007))
            val latest = assertNotNull(uiState.value.playerNotice)
            consumePlayerNotice(first.id)
            assertEquals(latest, uiState.value.playerNotice)
            consumePlayerNotice(latest.id)
            assertNull(uiState.value.playerNotice)
            assertEquals("", uiState.value.searchQuery)
            assertEquals(listOf("Catalog title"), uiState.value.searchHistory)
            assertEquals(listOf("History title"), uiState.value.historySearchHistory)
            assertNull(uiState.value.filters.fromYear)
        }
    }

    @Test
    fun cancelledLoginAndLateVerificationAnswersCannotResumeAGuestAction() = withGuest {
        login(" ", "")
        assertFalse(uiState.value.auth.error.isNullOrBlank())
        cancelLogin()
        assertNull(uiState.value.auth.error)

        val challenge = CaptchaRequiredException("Verification")
        var retries = 0
        assertTrue(requestCaptchaRetry(challenge) { retries++ })
        assertTrue(uiState.value.auth.captchaRequestNonce > 0)
        assertFalse(requestCaptchaRetry(challenge) { retries++ })
        cancelCaptchaChallenge(null)
        submitCaptchaResponse("late answer")
        assertEquals(0, retries)
        assertEquals(0L, uiState.value.auth.captchaRequestNonce)
        assertNull(uiState.value.auth.profile)
    }

    @Test
    fun retryingASavedEpisodePreservesPauseAndRejectsLatePlayerDisposal() {
        val file = saveEpisode()
        withGuest {
            val entry = uiState.value.offlineEntries.readyListOrEmpty().single()
            openAnime(AnimeOpenTarget(entry.anime.id, savedTitle = entry.savedTitle))
            val video = uiState.value.videos.readyListOrEmpty().single()
            assertEquals(entry.anime.id, uiState.value.savedTitleId)
            playVideoAt(video, 12_000L)
            awaitState("local stream ready") { it.playerStream is LoadState.Ready }
            val stream = assertNotNull(uiState.value.playerStream.readyDataOrNull())
            assertEquals(file.playbackUrl, stream.url)
            val route = assertIs<AppRoute.Player>(uiState.value.route)
            assertEquals(12_000L, route.startPositionMs)
            val checkpoint = PlaybackCheckpoint(route.video, stream.playbackGeneration, 24_000L, false)
            savePlaybackCheckpoint(checkpoint)
            retryVideo()
            awaitState("new playback generation") {
                val generation = it.playerStream.readyDataOrNull()?.playbackGeneration
                generation != null && generation != checkpoint.playbackGeneration
            }
            savePlaybackCheckpoint(checkpoint.copy(positionMs = 0L, playWhenReady = true))
            val retried = assertIs<AppRoute.Player>(uiState.value.route)
            assertEquals(24_000L, retried.startPositionMs)
            assertFalse(retried.playWhenReady)
            navigateBack()
            assertEquals(AppRoute.Details(video.animeId), uiState.value.route)
            navigateBack()
            assertEquals(AppRoute.Home, uiState.value.route)
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
        }
    }

    @Test
    fun localPlaybackProgressIsStoredForTheGuestAndCanBeReset() {
        saveEpisode()
        withGuest {
            val entry = uiState.value.offlineEntries.readyListOrEmpty().single()
            val video = entry.downloadedVariants.single()
            playVideo(video, entry.anime.title, 8_000L)
            awaitState("local playback") { it.playerStream is LoadState.Ready }
            savePlaybackProgress(video, 32_000L, 180_000L)
            val storage = PlaybackProgressStorage(app)
            assertEquals(32_000L, storage.readForProfile(null, video.animeId).single().positionMs)
            assertTrue(storage.readForProfile(11L, video.animeId).isEmpty())
            resetAnimeWatchProgress(video.animeId)
            awaitState("guest progress cleared") { storage.readForProfile(null, video.animeId).isEmpty() }
            assertEquals(video.id, assertIs<AppRoute.Player>(uiState.value.route).video.id)
        }
    }

    @Test
    fun missingDownloadKeepsTheFailedEpisodeAndOnlyAcceptsItsPlaybackCommands() = withGuest {
        val missing = episode()
        playVideo(missing)
        awaitState("missing file reported") { it.playerStream is LoadState.Error }
        updatePendingPlaybackIntent(missing, playWhenReady = false)
        updatePendingPlaybackPosition(missing, 22_000L)
        val other = missing.copy(id = 12L, episode = "2")
        updatePendingPlaybackIntent(other, playWhenReady = true)
        updatePendingPlaybackPosition(other, 0L)
        val current = assertIs<AppRoute.Player>(uiState.value.route)
        assertEquals(missing.id, current.video.id)
        assertEquals(22_000L, current.startPositionMs)
        assertFalse(current.playWhenReady)
        assertIs<LoadState.Error>(uiState.value.playerStream)
    }

}

internal fun withIsolatedWidgetHistory(test: suspend CoroutineScope.() -> Unit) = runBlocking {
    val previous = ContinueWidgetHistory.history.value
    try {
        withTimeout(10_000, test)
    } finally {
        ContinueWidgetHistory.history.value = previous
    }
}

abstract class OfflineGuestFixture {
    protected val app: Application get() = RuntimeEnvironment.getApplication()
    protected val defaults = AppSettings(autoCheckUpdates = false, siteDomains = listOf("https://offline.invalid/"))

    protected fun episode() = VideoVariant(
        id = 11L, animeId = 100L, player = "Local", dubbing = "Voice", episode = "1",
        url = "https://offline.invalid/episode", index = 1, durationSeconds = 180, views = 0L,
    )

    protected fun saveEpisode(quality: String = "720p") = installEpisode(episode(), quality).second

    protected fun installEpisode(video: VideoVariant, quality: String = "720p"): Pair<File, OfflineVideoFile> {
        val storage = OfflineAnimeStorage(app)
        // The ViewModel resolves a committed file URI. No decoder or media source is started.
        val target = storage.targetFile(video, qualityTitle = quality).apply { writeText("local fixture") }
        val saved = storage.markVideoDownloaded(hostAnimeDetails(video.animeId), listOf(video), video, target, "video/mp4")
        return target to saved
    }

    protected fun withGuest(settings: AppSettings = defaults, test: YummyDroidViewModel.() -> Unit) {
        val connectivity = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        shadowOf(connectivity).clearAllNetworks()
        check(!app.hasInternetConnection())
        AppSettingsStorage(app).save(settings)
        val store = ViewModelStore()
        try {
            val provider = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))
            val model = provider[YummyDroidViewModel::class.java]
            model.awaitState("guest inventory restored") { !it.auth.loading && it.offlineEntries is LoadState.Ready }
            assertTrue(model.uiState.value.forcedOfflineMode)
            assertNull(model.uiState.value.auth.profile)
            model.test()
        } finally {
            store.clear()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    protected fun YummyDroidViewModel.awaitState(description: String, ready: (YummyDroidUiState) -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!ready(uiState.value) && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(ready(uiState.value), description)
    }
}
