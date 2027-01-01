package me.yummydroid.app

import android.app.Activity
import android.content.Context
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.core.content.edit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeContentCacheStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.ui.ViewerSessionRestoreTest
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerSessionRestoreTest.SessionApplication::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidViewModelActionTest : OfflineGuestFixture() {
    @Test
    fun switchingViewersClosesPlaybackAndLogoutReturnsToTheGuestsOwnHistory() = withIsolatedWidgetHistory {
        saveEpisode()
        val first = UserProfile(42, "First", "")
        val second = UserProfile(77, "Second", "")
        val guest = watchHistoryProgress(300, 31, updatedAtMs = 8_000)
        val saved = watchHistoryProgress(200, 21, updatedAtMs = 9_000)
        val history = PlaybackProgressStorage(app)
        history.replaceAll(listOf(guest))
        history.switchProfile(second.id)
        history.replaceAll(listOf(saved))
        val titles = HistoryAnimeCacheStorage(app)
        titles.save(hostAnime(guest.animeId))
        titles.save(hostAnime(saved.animeId))
        withGuest(defaults.copy(notificationsEnabled = false)) {
            activateCachedViewer(first)
            val original = uiState.value.contentContext()
            setHistoryMode(original, SiteHistoryMode.Disabled)
            assertEquals(SiteHistoryMode.Disabled, history.historyMode(first.id))
            val entry = uiState.value.offlineEntries.readyListOrEmpty().single()
            openAnime(AnimeOpenTarget(entry.anime.id, savedTitle = entry.savedTitle))
            playVideo(uiState.value.videos.readyListOrEmpty().single())
            awaitState("first viewer playing a download") { it.playerStream is LoadState.Ready }
            val video = assertIs<AppRoute.Player>(uiState.value.route).video
            savePlaybackProgress(video, 24_000L, 180_000L)
            assertEquals(24_000L, history.readForProfile(first.id).single().positionMs)

            activateCachedViewer(second)
            awaitState("replacement viewer history loaded") {
                !it.historyRefreshing && it.historyProgress[saved.animeId] == saved
            }
            assertEquals(AppRoute.Home, uiState.value.route)
            assertTrue(uiState.value.navigationBackStack.isEmpty())
            assertNull(uiState.value.playerStream.readyDataOrNull())
            assertNull(uiState.value.savedTitleId)
            verifyYummyIdSession()
            clearHistory(original)
            setHistoryMode(original, SiteHistoryMode.Synchronize)
            savePlaybackProgress(video, 55_000L, 180_000L)
            assertEquals(second, uiState.value.auth.profile)
            assertEquals(SiteHistoryMode.Receive, uiState.value.historyMode)
            assertEquals(mapOf(saved.animeId to saved), uiState.value.historyProgress)
            assertEquals(listOf(saved), history.readForProfile(second.id))
            assertEquals(24_000L, history.readForProfile(first.id).single().positionMs)

            logout()
            awaitState("guest restored") { !it.auth.loading && it.auth.profile == null }
            assertNull(communityRepository.cachedProfile())
            loadLibraryHistory(force = true)
            awaitState("only guest history is visible") {
                !it.historyRefreshing && it.historyProgress == mapOf(guest.animeId to guest)
            }
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
            assertEquals(listOf(saved), history.readForProfile(second.id))
        }
    }

    @Test
    fun lateRecoveryEventsCannotOverrideTheViewersManualRetryOfALocalFile() {
        val file = saveEpisode()
        withGuest {
            val entry = uiState.value.offlineEntries.readyListOrEmpty().single()
            playVideo(entry.downloadedVariants.single(), entry.anime.title)
            awaitState("download playing") { it.playerStream is LoadState.Ready }
            val video = assertIs<AppRoute.Player>(uiState.value.route).video
            val generation = assertNotNull(uiState.value.playerStream.readyDataOrNull()).playbackGeneration
            fallbackPlaybackSource(video, 12_000L, PlaybackFailure(
                PlaybackFailureKind.SourceUnavailable, playbackGeneration = generation,
            ))
            assertIs<LoadState.Error>(uiState.value.playerStream)
            assertEquals(12_000L, assertIs<AppRoute.Player>(uiState.value.route).startPositionMs)
            updatePendingPlaybackPosition(video, 31_000L)
            updatePendingPlaybackIntent(video, playWhenReady = false)
            // A local file has no automatic source retry. Only the error screen owns these controls.
            updatePendingRecoveryPosition(video, 0L)
            updatePendingRecoveryIntent(video, playWhenReady = true)
            retryVideo()
            awaitState("new playback of the same download") {
                val stream = it.playerStream.readyDataOrNull()
                stream != null && stream.url == file.playbackUrl && stream.playbackGeneration > generation
            }
            val retried = assertIs<AppRoute.Player>(uiState.value.route)
            assertEquals(31_000L, retried.startPositionMs)
            assertFalse(retried.playWhenReady)
            navigateBack()
            assertEquals(AppRoute.Home, uiState.value.route)
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
        }
    }

    @Test
    fun offlinePasskeyFailureLeavesTheGuestAbleToDismissTheLogin() = withGuest {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val installed = assertNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
            installed.signingInfo = SigningInfo().also {
                shadowOf(it).setSignatures(arrayOf(Signature("installed signer".encodeToByteArray())))
            }
            loginWithPasskey(PasskeyLogin(host.get()))
            awaitState("offline sign-in rejected") { !it.auth.loading && it.auth.error != null }
            val offlineMessage = app.localizedString(R.string.saved_accounts_offline, uiState.value.settings.uiLanguage)
            assertEquals(offlineMessage, uiState.value.auth.error)
            cancelLogin()
            assertEquals(AuthUiState(), uiState.value.auth)
            assertNull(communityRepository.cachedProfile())
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
        }
    }

    @Test
    fun refreshingFilterOptionsReadsTheActiveLanguageWithoutLeavingDownloads() = withGuest {
        awaitState("initial empty catalog") { it.filterCatalog.readyDataOrNull() == FilterCatalog.Empty }
        val cache = AnimeContentCacheStorage(app)
        val current = FilterCatalog(genres = listOf(FilterOption("Drama", "drama")))
        cache.saveFilterCatalog(ContentLanguage.Russian, current)
        cache.saveFilterCatalog(ContentLanguage.English, FilterCatalog(types = listOf(FilterOption("Film", "movie"))))
        refreshFilterCatalog()
        awaitState("cached filter options published") { it.filterCatalog.readyDataOrNull() == current }
        assertTrue(uiState.value.forcedOfflineMode)
        assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
    }

    private fun YummyDroidViewModel.activateCachedViewer(profile: UserProfile) {
        // The chooser has already committed the profile. No credential is needed to read its local data.
        app.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).edit {
            putLong("profile_id", profile.id)
            putString("profile_nickname", profile.nickname)
        }
        onSessionActivated(profile.copy(nickname = "Stale chooser label"))
        awaitState("stored viewer ${profile.id} activated") { !it.auth.loading && it.auth.profile == profile }
    }
}
