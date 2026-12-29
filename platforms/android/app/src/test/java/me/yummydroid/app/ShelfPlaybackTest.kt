package me.yummydroid.app

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.toAnimeSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfPlaybackTest {
    private val state = MutableStateFlow(
        YummyDroidUiState(
            shelfResume = watchHistoryProgress(
                animeId = 1, videoId = 2, episode = "2", positionMs = 42_000, durationMs = 120_000, updatedAtMs = 10,
            ),
        ),
    )
    private val started = mutableListOf<Pair<Long, Long>>()
    private var missing = false

    private suspend fun resume(
        readProgress: suspend () -> PlaybackProgress? = { state.value.playbackProgress },
    ) = resumeShelfEpisode(
        state = state,
        animeId = 1,
        readProgress = readProgress,
        open = {
            state.value = state.value.copy(
                route = AppRoute.Details(it),
                navigationBackStack = state.value.screenPath().push(true),
                playbackProgress = state.value.shelfResume,
            )
        },
        play = { video, position ->
            assertEquals(AppRoute.Details(1), state.value.route)
            started.add(video.id to position)
        },
        unavailable = { missing = true },
    )

    @Test
    fun cachedDetailsDoNotOverrideACompletedOrMoreRecentStoredEpisode() = runBlocking {
        val home = state.value.copy(details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(2))))
        state.value = home
        val saved = checkNotNull(home.shelfResume)
        resume { saved.copy(positionMs = saved.durationMs) }
        assertTrue(missing && started.isEmpty())
        state.value = home
        resume { saved.copy(episode = "2.0", positionMs = 57_000) }
        assertEquals(listOf(2L to 57_000L), started)
    }

    @Test
    fun markingTitleWatchedWhileLoadingCancelsResume() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        state.value = state.value.copy(
            details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(2))),
            cardAnimeMarks = mapOf(1L to UserAnimeMark(UserAnimeListMark.Watched)),
        )
        withTimeout(2000) { job.join() }
        assertTrue(started.isEmpty() && missing)
    }

    @Test
    fun opensDetailsThenPlaysSavedEpisodeOnce() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        assertEquals(AppRoute.Details(1), state.value.route)
        state.value = state.value.copy(details = LoadState.Ready(details()))
        assertTrue(started.isEmpty())
        state.value = state.value.copy(videos = LoadState.Ready(listOf(video(1), video(2))))
        withTimeout(2000) { job.join() }
        resume()
        assertEquals(listOf(2L to 42_000L), started)
    }

    @Test
    fun staleCatalogBannerCannotLaunchThePlayerAfterChangingTabs() = runBlocking {
        for (section in BrowseSection.entries - BrowseSection.Catalog) {
            state.value = state.value.copy(homeSection = section)
            withTimeout(2000) { resume() }
            assertEquals(AppRoute.Home, state.value.route)
            assertTrue(started.isEmpty())
        }
    }

    @Test
    fun backDuringLoadCancelsPlayback() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        state.value = state.value.copy(route = AppRoute.Home)
        withTimeout(2000) { job.join() }
        assertTrue(started.isEmpty() && !missing)
    }

    @Test
    fun unavailableEpisodeDoesNotStartAnotherOne() = runBlocking {
        state.value = state.value.copy(details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(1))))
        withTimeout(2000) { resume() }
        assertTrue(missing && started.isEmpty())
    }

    @Test
    fun usesUpdatedPositionWhenDetailsFinishLoading() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        state.value = state.value.copy(
            details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(2))),
            playbackProgress = state.value.shelfResume!!.copy(positionMs = 62_000),
        )
        withTimeout(2000) { job.join() }
        assertEquals(listOf(2L to 62_000L), started)
    }

    @Test
    fun changedOrClearedHistoryNeverStartsStaleEpisode() = runBlocking {
        val home = state.value
        val saved = home.shelfResume!!
        for (latest in listOf(null, saved.copy(positionMs = 0), saved.copy(positionMs = saved.durationMs),
            saved.copy(episode = "1"), saved.copy(animeId = 3))) {
            state.value = home
            missing = false
            val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
            state.value = state.value.copy(
                details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(1), video(2))),
                playbackProgress = latest,
            )
            withTimeout(2000) { job.join() }
            assertTrue(missing && started.isEmpty())
        }
    }

    @Test
    fun rapidBackAndReopenOfSameTitleDoesNotAutoplay() = runBlocking {
        val home = state.value
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        state.value = home
        state.value = home.copy(
            route = AppRoute.Details(1), navigationBackStack = home.screenPath().push(true),
            details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(2))),
            playbackProgress = home.shelfResume,
        )
        withTimeout(2000) { job.join() }
        assertTrue(started.isEmpty() && !missing)
    }

    @Test
    fun loadErrorEndsRequestWithoutPlayingAfterRetry() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        state.value = state.value.copy(details = LoadState.Error("offline"))
        withTimeout(2000) { job.join() }
        state.value = state.value.copy(details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video(2))))
        assertTrue(started.isEmpty() && !missing)
    }

    @Test
    fun newSessionDuringLoadCancelsPlayback() = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { resume() }
        state.value = state.value.copy(
            contentSessionRevision = 1, details = LoadState.Ready(details()),
            videos = LoadState.Ready(listOf(video(2))),
        )
        withTimeout(2000) { job.join() }
        assertTrue(started.isEmpty() && !missing)
    }

    @Test
    fun onlyMoreThan95PercentOfAReleasedFinaleSkipsTheEntireTitle() {
        val saved = checkNotNull(state.value.shelfResume)
        val finale = saved.copy(episode = "2.0", positionMs = 114_001)
        val first = saved.copy(episode = "1", videoId = 1, updatedAtMs = 9)
        val prior = saved.copy(animeId = 3, updatedAtMs = 8)
        val title = details().copy(status = "Вышел", episodeAired = 2, episodeCount = 2).toAnimeSummary()
        fun pick(progress: PlaybackProgress, anime: Anime? = title) =
            listOf(first, prior, progress).latestUnfinishedAnime(emptyMap()) { anime }

        assertEquals(prior, pick(finale))
        val boundary = finale.copy(positionMs = 114_000)
        assertEquals(boundary, pick(boundary))
        val intermediate = finale.copy(episode = "1")
        assertEquals(intermediate, pick(intermediate))
        assertEquals(finale, pick(finale, title.copy(status = "ongoing")))
        val nearEnd = finale.copy(positionMs = finale.durationMs - 1)
        assertEquals(nearEnd, pick(nearEnd, title.copy(status = "ongoing")))
        assertEquals(prior, pick(nearEnd))
        assertEquals(finale, pick(finale, title.copy(status = "Не вышел")))
        assertEquals(finale, pick(finale, title.copy(episodeCount = 12)))
        assertEquals(finale, pick(finale, title.copy(episodeAired = 1)))
        assertEquals(finale, pick(finale, title.copy(episodeCount = 0, episodeAired = 0)))
        assertEquals(finale, pick(finale, null))
        val unknownDuration = finale.copy(durationMs = 0)
        assertEquals(unknownDuration, pick(unknownDuration))
        assertEquals(prior, pick(finale.copy(episode = "2,0"), title.copy(status = "released", episodeCount = 0)))
    }

    @Test
    fun finalEpisodeRuleIsRecheckedBeforePlaybackWhenDetailsArrive() = runBlocking {
        val title = details().copy(status = "released", episodeAired = 2, episodeCount = 2)
        val saved = checkNotNull(state.value.shelfResume).copy(positionMs = 115_000)
        val home = state.value.copy(shelfResume = saved, videos = LoadState.Ready(listOf(video(2))))
        state.value = home.copy(details = LoadState.Ready(title))
        resume()
        assertTrue(started.isEmpty() && missing)
        state.value = home.copy(details = LoadState.Ready(title.copy(status = "ongoing")))
        resume()
        assertEquals(listOf(2L to 115_000L), started)
    }

    @Test
    fun lastDownloadIsNotNecessarilyTheFinale() {
        val saved = checkNotNull(state.value.shelfResume).copy(positionMs = 116_000)
        fun pick(count: Int): PlaybackProgress? {
            val title = details().copy(status = "released", episodeAired = count, episodeCount = count)
            val download = OfflineAnimeEntry(title.toAnimeSummary(), title,
                listOf(video(2).copy(localPlaybackUrl = "file:///fixture.mp4")), 1L)
            return listOf(saved).latestUnfinishedAnime(emptyMap(), listOf(download))
        }
        assertEquals(saved, pick(12))
        assertEquals(null, pick(2))
    }

    @Test
    fun offlineShelfSkipsUnplayableRecentEntriesAndKeepsTheNewestDownloadedOne() {
        val saved = checkNotNull(state.value.shelfResume)
        val other = saved.copy(animeId = 99L, updatedAtMs = saved.updatedAtMs + 1)
        val title = details()
        val download = OfflineAnimeEntry(title.toAnimeSummary(), title,
            listOf(video(2).copy(localPlaybackUrl = "file:///fixture.mp4")), 1L)
        assertEquals(saved, listOf(other, saved).latestUnfinishedAnime(emptyMap(), listOf(download)))
        assertEquals(null, listOf(other, saved).latestUnfinishedAnime(emptyMap(), emptyList()))
    }

    @Test
    fun offlineResumeRequiresDownloadedEpisode() = runBlocking {
        val home = state.value.copy(forcedOfflineMode = true, details = LoadState.Ready(details()))
        val downloaded = video(2).copy(localPlaybackUrl = "file:///fixture.mp4")
        state.value = home.copy(videos = LoadState.Ready(listOf(video(2))))
        withTimeout(2000) { resume() }
        assertTrue(started.isEmpty() && missing)
        state.value = home.copy(videos = LoadState.Ready(listOf(downloaded)))
        withTimeout(2000) { resume() }
        assertEquals(listOf(2L to 42_000L), started)
    }

    @Test
    fun offlineLibraryOverlayIsReversibleAndClearedOnAccountChange() {
        val original = state.value.copy(
            auth = AuthUiState(profile = UserProfile(1, "A", "")), forcedOfflineMode = true,
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            cardAnimeMarks = mapOf(1L to UserAnimeMark(UserAnimeListMark.Planned)),
            cardAnimeRatings = mapOf(1L to 9),
            accountEdits = AccountEditState(listOf(OfflineAccountAction.Favorite(1, true),
                OfflineAccountAction.ListMark(1, null), OfflineAccountAction.Rating(1, null)), loading = false),
        )
        val visible = original.withAccountEdits()
        assertEquals(UserAnimeMark(isFavorite = true), visible.animeMark.readyDataOrNull())
        assertEquals(visible.animeMark.readyDataOrNull(), visible.cardAnimeMarks[1L])
        assertTrue(visible.cardAnimeRatings.containsKey(1L) && visible.cardAnimeRatings[1L] == null)
        assertEquals(9, original.cardAnimeRatings[1L])
        val other = original.withSignedInProfile(UserProfile(2, "B", "")).withContentContextTransition(original)
        assertTrue(other.accountEdits.pending.isEmpty() && other.cardAnimeMarks.isEmpty())
        assertTrue(other.historyProgress.isEmpty() && other.shelfResume == null)
    }

    private fun details() = AnimeDetails(
        id = 1, title = "Fixture Anime", otherTitles = emptyList(), description = "Offline render fixture", posterUrl = "",
        backdropUrl = null, year = 2025, rating = 8.2, views = 42, status = "ongoing", type = "TV", minAge = "16+",
        genreTags = emptyList(), genres = listOf("Action"), episodeSummary = "3 / 12", episodeAired = 3, episodeCount = 12,
        nextEpisodeText = "", durationSeconds = 1_400, ratingDetails = RatingDetails(), studios = emptyList(), creators = emptyList(),
        original = "", commentsCount = 0, listsCount = 0, translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
    )

    private fun video(id: Int) = VideoVariant(
        id = id.toLong(), animeId = 1, player = "Fixture Player", dubbing = "Fixture Voice", episode = id.toString(),
        url = "", index = id, durationSeconds = 1_400, views = 0,
    )
}
