package me.yummydroid.app

import android.app.Application
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.player.playerSelection
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class OfflineViewModelActionsTest : OfflineGuestFixture() {
    @Test
    fun guestsCannotQueueAccountChangesOrSubmitCommentsFromASavedTitle() = withSavedTitle { video ->
        selectAnimeListMark(UserAnimeListMark.Watching)
        toggleFavorite()
        setAnimeRating(9)
        setEpisodesWatched(listOf(video), watched = true)
        retryAccountEdits()
        assertTrue(uiState.value.accountEdits.pending.isEmpty())
        assertNull(uiState.value.animeMark.readyDataOrNull())
        assertNull(uiState.value.details.readyDataOrNull()?.userRating)
        assertTrue(uiState.value.playbackHistory.isEmpty())

        addAnimeComment("Guest draft")
        assertEquals(AUTH_REQUIRED_ERROR_KEY, uiState.value.auth.error)
        assertNull(uiState.value.commentSubmission)
        assertEquals(0L, uiState.value.details.readyDataOrNull()?.commentsCount)
    }

    @Test
    fun commentsFromAnotherTitleCannotOverwriteTheCurrentThread() = withSavedTitle { video ->
        val comment = AnimeComment(12, 7, "Author", "", "Original", 1, 0, 0, 0)
        onCommentAdded(video.animeId, comment)
        onCommentAdded(video.animeId, comment)
        onCommentChanged(video.animeId + 1, comment.copy(text = "Another title"))
        assertEquals(listOf(comment), uiState.value.detailsExtras.readyDataOrNull()?.comments)
        val edited = comment.copy(text = "Edited")
        onCommentChanged(video.animeId, edited)
        assertEquals(listOf(edited), uiState.value.detailsExtras.readyDataOrNull()?.comments)
        assertEquals(1L, uiState.value.details.readyDataOrNull()?.commentsCount)
    }

    @Test
    fun aGuestCannotSubscribeThroughEitherTheSavedTitleOrItsPlayer() = withSavedTitle { video ->
        val subscription = VideoSubscription(video.animeId, "Title", "", video.player, video.dubbing, videoId = video.id)
        refreshVideoSubscriptions()
        toggleVideoSubscription(video)
        assertFalse(uiState.value.videos.readyListOrEmpty().single().subscribed)
        playVideo(video)
        awaitState("local player ready") { it.playerStream is LoadState.Ready }
        togglePlayerVideoSubscription(video)
        unsubscribeVideoSubscription(subscription)
        assertFalse(assertIs<AppRoute.Player>(uiState.value.route).video.subscribed)
        assertEquals(SubscriptionInboxState(), uiState.value.globalSubscriptions)
        assertEquals(VoiceSubscriptionEdit(), uiState.value.voiceEdit)
    }

    @Test
    fun lateAccountEventsAndInboxCommandsCannotRestoreAnOldViewer() = withGuest {
        val previous = UserProfile(45, "Previous", "", unreadNotifications = 2, unreadMessages = 3)
        val notification = SiteNotification(7, "Title", "Body", "", "comment", "", 4, 1, false)
        onProfileSaved(previous)
        onMessagesRead(previous.id, 1)
        onLibraryMarkChanged(previous.id, 100, UserAnimeMark(isFavorite = true))
        onSessionEnded(previous.id)
        assertNull(uiState.value.auth.profile)
        assertTrue(uiState.value.cardAnimeMarks.isEmpty())

        refreshProfileNotifications()
        loadMoreProfileNotifications()
        markProfileNotificationRead(notification)
        markAllProfileNotificationsRead()
        deleteProfileNotification(notification)
        var selection = setOf(notification.id)
        deleteSelectedProfileNotifications(previous.id, selection) { selection = it }
        assertEquals(setOf(notification.id), selection)
        assertEquals(LoadState.Ready(emptyList()), uiState.value.profileNotifications)
        assertFalse(uiState.value.profileNotificationPaging.canLoadMore)
    }

    @Test
    fun guestHistoryCannotBeUploadedOrClearedByAnOldConfirmation() = withSavedTitle { video ->
        playVideo(video, "Saved title")
        awaitState("local playback") { it.playerStream is LoadState.Ready }
        savePlaybackProgress(video, 32_000L, 180_000L)
        val guest = uiState.value.contentContext()
        val mode = uiState.value.historyMode
        setHistoryMode(guest, SiteHistoryMode.Synchronize)
        assertEquals(mode, uiState.value.historyMode)
        assertFalse(uiState.value.canSendSiteProgress)
        val history = PlaybackProgressStorage(app)
        clearHistory(guest.copy(profileId = 45))
        assertEquals(32_000L, history.readForProfile(null, video.animeId).single().positionMs)
        val before = uiState.value.historyBrowseRevision
        clearHistory(guest)
        awaitState("guest history cleared") { it.historyBrowseRevision > before }
        assertTrue(history.readForProfile(null).isEmpty())
        assertTrue(uiState.value.historyProgress.isEmpty())
        assertEquals(video.id, assertIs<AppRoute.Player>(uiState.value.route).video.id)
    }

    @Test
    fun offlineQualitySelectionPreservesPauseAndIgnoresTheOldStreamsFailure() {
        val high = saveEpisode("1080p")
        withSavedTitle { video ->
            setPlaybackScreenHeightPx(720)
            selectVideoGroup(video.groupKey)
            playVideo(video)
            awaitState("automatic quality ready") { it.playerStream is LoadState.Ready }
            val first = assertNotNull(uiState.value.playerStream.readyDataOrNull())
            assertTrue(first.url.endsWith("_720p.mp4"))
            val playing = assertIs<AppRoute.Player>(uiState.value.route).video
            confirmPlaybackSource(playing)
            selectPlayerVideo(playing.playerSelection(playing, 18_000L, PreferredQuality.P1080, playWhenReady = false))
            awaitState("explicit quality ready") { it.playerStream.readyDataOrNull()?.url == high.playbackUrl }
            fallbackPlaybackSource(playing, 0, PlaybackFailure(
                PlaybackFailureKind.PlayerError, playbackGeneration = first.playbackGeneration,
            ))
            retryMetadata()
            val current = assertIs<AppRoute.Player>(uiState.value.route)
            assertEquals(18_000L, current.startPositionMs)
            assertFalse(current.playWhenReady)
            assertEquals(high.playbackUrl, uiState.value.playerStream.readyDataOrNull()?.url)
            assertFalse(uiState.value.playbackMetadataLoading)
        }
    }

    @Test
    fun offlineDownloadRequestsDoNotProbeTheProviderOrEnqueueWork() = withGuest {
        val video = planEpisode(11)
        val videos = listOf(video)
        val plan = testDownloadPlan(videos, voices = videos).plan
        assertTrue(plan.items.isNotEmpty())
        runBlocking {
            assertTrue(resolveAvailableDownloadQualities(video, videos, allEpisodes = true).isEmpty())
            assertTrue(resolveSampledDownloadQualities(setOf(video.matchingVoiceKey), videos).isEmpty())
        }
        downloadVideoForOffline(video)
        val rejected = uiState.value.offlineDownload
        assertEquals(video.id, rejected.videoId)
        assertFalse(rejected.message.isNullOrBlank())
        downloadAllVideosForOffline(plan)
        assertNull(uiState.value.offlineDownload.videoId)
        assertEquals(rejected.message, uiState.value.offlineDownload.message)
        assertTrue(uiState.value.downloadQueue.tasks.isEmpty())
    }

    @Test
    fun cancelAndClearRetireTheTaskEvenIfALateResumeArrives() = withGuest {
        val task = DownloadCenter.addTask(100, 11, "Title", "Episode 1")
        pauseDownload(task)
        awaitState("task paused") { it.downloadQueue.tasks.singleOrNull()?.state == DownloadTaskState.Paused }
        cancelDownload(task)
        awaitState("task cancelled") { it.downloadQueue.tasks.singleOrNull()?.state == DownloadTaskState.Cancelled }
        clearDownloadHistory()
        awaitState("finished tasks removed") { it.downloadQueue.tasks.isEmpty() }
        resumeDownload(task)
        assertTrue(DownloadCenter.state.value.tasks.isEmpty())
    }

    @Test
    fun deletingTheWholeDownloadInvalidatesTheSavedTitleAndItsStaleLink() = withSavedTitle { video ->
        val old = uiState.value.offlineEntries.readyListOrEmpty().single().savedTitle
        openTitleCatalog(video.animeId, BrowseFilters(fromYear = 2020))
        retrySimilarTitles()
        refresh()
        assertEquals(AppRoute.Details(video.animeId), uiState.value.route)
        assertTrue(uiState.value.offlineTitleMode)
        navigateBack()
        deleteOfflineAnime(video.animeId)
        awaitState("title removed") { it.offlineEntries.readyDataOrNull()?.isEmpty() == true }
        assertNull(OfflineAnimeStorage(app).read(video.animeId))
        openAnime(AnimeOpenTarget(video.animeId, savedTitle = old))
        resumeFromShelf(video.animeId)
        assertEquals(AppRoute.Home, uiState.value.route)
        assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
    }

    private fun withSavedTitle(test: YummyDroidViewModel.(VideoVariant) -> Unit) {
        saveEpisode()
        withGuest {
            val entry = uiState.value.offlineEntries.readyListOrEmpty().single()
            openAnime(AnimeOpenTarget(entry.anime.id, savedTitle = entry.savedTitle))
            assertEquals(AppRoute.Details(entry.anime.id), uiState.value.route)
            test(uiState.value.videos.readyListOrEmpty().single())
        }
    }
}
