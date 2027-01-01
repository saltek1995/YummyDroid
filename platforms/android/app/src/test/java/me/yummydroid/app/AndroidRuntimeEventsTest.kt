package me.yummydroid.app

import android.app.Application
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.playerSelection
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidRuntimeEventsTest : OfflineGuestFixture() {
    @Test
    fun losingALinkedDownloadRestoresThePausedPlayerAndItsParent() {
        val recording = saveEpisode()
        val other = episode().copy(animeId = 200, id = 21)
        val missing = install(other)
        withGuest(defaults.copy(defaultQuality = PreferredQuality.P720)) {
            val entries = uiState.value.offlineEntries.readyListOrEmpty()
            val video = entries.single { it.anime.id == 100L }.downloadedVariants.single()
            assertTrue(entries.any { it.anime.id == other.animeId })
            playVideo(video, "Local title", 8_000L)
            awaitState("first recording ready") { it.playerStream is LoadState.Ready }
            val generation = assertNotNull(uiState.value.playerStream.readyDataOrNull()).playbackGeneration
            savePlaybackCheckpoint(PlaybackCheckpoint(video, generation, 24_000L, false))
            val paused = assertIs<AppRoute.Player>(uiState.value.route)
            assertFalse(paused.playWhenReady)
            assertEquals(24_000L, paused.startPositionMs)
            assertEquals(PreferredQuality.P720, paused.preferredQuality)
            val parents = uiState.value.navigationBackStack

            // The file disappeared outside the app after the inventory was displayed.
            assertTrue(missing.delete())
            openAnime(other.animeId)
            awaitState("lost download reported and previous recording reopened") {
                it.playerNotice != null && it.playerStream.readyDataOrNull()?.playbackGeneration != generation &&
                    it.playerStream.readyDataOrNull()?.url == recording.playbackUrl
            }
            assertEquals(paused, uiState.value.route)
            assertEquals(parents, uiState.value.navigationBackStack)
            navigateBack()
            assertEquals(AppRoute.Home, uiState.value.route)
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
            assertTrue(uiState.value.navigationBackStack.isEmpty())
        }
    }

    @Test
    fun refreshingGuestHistoryUpdatesTheOpenTitleAndResetClearsItsCoveredSnapshot() {
        saveEpisode()
        val other = episode().copy(animeId = 200, id = 21)
        install(other)
        val storage = PlaybackProgressStorage(app)
        HistoryAnimeCacheStorage(app).save(hostAnime(100))
        withGuest {
            openLocalTitle(100)
            val video = uiState.value.videos.readyListOrEmpty().single()
            assertNull(uiState.value.playbackProgress)
            val saved = watchHistoryProgress(100, video.id, positionMs = 35_000, durationMs = 180_000, updatedAtMs = 90_000)
                .copy(groupKey = video.groupKey)
            storage.replaceAll(listOf(saved))
            loadLibraryHistory(force = true)
            awaitState("title and history agree on the guest position") {
                !it.historyRefreshing && it.historyProgress[100L]?.positionMs == saved.positionMs &&
                    it.playbackProgress?.positionMs == saved.positionMs
            }
            assertEquals(video.groupKey, uiState.value.selectedVideoGroup)
            assertEquals(saved.videoId, uiState.value.playbackHistory.single().videoId)
            playVideoAt(video, saved.positionMs)
            awaitState("guest playback resumed") { it.playerStream is LoadState.Ready }
            savePlaybackProgress(video, 52_000L, saved.durationMs)
            navigateBack()
            awaitState("returned title displays the newer playback position") {
                it.route == AppRoute.Details(100) && it.playbackProgress?.positionMs == 52_000L
            }

            openLocalTitle(other.animeId)
            resetAnimeWatchProgress(100)
            awaitState("covered title reset") {
                100L !in it.historyProgress && storage.readForProfile(null, 100).isEmpty()
            }
            assertEquals(AppRoute.Details(other.animeId), uiState.value.route)
            navigateBack()
            // A cached title must not flash the cleared position before its asynchronous read.
            assertEquals(100L, uiState.value.details.readyDataOrNull()?.id)
            assertNull(uiState.value.playbackProgress)
            assertTrue(uiState.value.playbackHistory.isEmpty())
            navigateBack()
            assertEquals(AppRoute.Home, uiState.value.route)
        }
    }

    @Test
    fun unfinishedEpisodeNeedsConfirmationAndBackKeepsTheOriginalRecordingPaused() {
        saveEpisode()
        val second = episode().copy(id = 12, episode = "2", index = 2)
        val other = episode().copy(animeId = 200, id = 21)
        install(second)
        install(other)
        withGuest {
            openLocalTitle(second.animeId)
            val videos = uiState.value.videos.readyListOrEmpty()
            val first = videos.single { it.episode == "1" }
            val target = videos.single { it.id == second.id }
            playVideo(target)
            awaitState("second recording ready") { it.playerStream is LoadState.Ready }
            savePlaybackProgress(target, 42_000L, 180_000L)
            playVideoAt(first, 9_000L)
            awaitState("first recording ready") { it.playerStream.readyDataOrNull()?.url == first.localPlaybackUrl }
            val stream = uiState.value.playerStream
            val change = first.playerSelection(target, 9_000L, PreferredQuality.P720, playWhenReady = false)
            selectPlayerVideo(change)
            val pending = assertIs<AppRoute.Player>(uiState.value.route)
            val offer = assertNotNull(pending.episodeResumeChoice)
            assertEquals(42_000L, offer.positionMs)
            assertEquals(target.id, offer.video.id)
            handlePlaybackEnded(first)
            assertEquals(pending, uiState.value.route)
            navigateBack()
            assertEquals(pending.copy(episodeResumeChoice = null), uiState.value.route)
            assertFalse(assertIs<AppRoute.Player>(uiState.value.route).playWhenReady)
            assertEquals(stream, uiState.value.playerStream)

            selectPlayerVideo(change)
            openLocalTitle(other.animeId)
            navigateBack()
            awaitState("return to the paused first episode") {
                it.playerStream.readyDataOrNull()?.url == first.localPlaybackUrl
            }
            assertEquals(pending, uiState.value.route)
            assertEquals(first.animeId, uiState.value.details.readyDataOrNull()?.id)
            assertEquals(listOf(first, target), uiState.value.videos.readyListOrEmpty())
            choosePlayerResumePosition(offer.positionMs)
            awaitState("second recording resumed") { it.playerStream.readyDataOrNull()?.url == target.localPlaybackUrl }
            val resumed = assertIs<AppRoute.Player>(uiState.value.route)
            assertEquals(target.id, resumed.video.id)
            assertEquals(offer.positionMs, resumed.startPositionMs)
            assertEquals(offer.preferredQuality, resumed.preferredQuality)
            assertNull(resumed.episodeResumeChoice)
            handlePlaybackEnded(first)
            assertEquals(resumed, uiState.value.route)
        }
    }

    private fun YummyDroidViewModel.openLocalTitle(id: Long) {
        openAnime(id)
        awaitState("local title $id loaded") {
            it.route == AppRoute.Details(id) && it.details.readyDataOrNull()?.id == id && it.videos is LoadState.Ready
        }
        assertTrue(uiState.value.offlineTitleMode)
    }

    private fun install(video: VideoVariant): File = installEpisode(video).first
}
