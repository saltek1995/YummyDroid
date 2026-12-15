package me.yummydroid.app

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.VideoVariant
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

    private suspend fun resume() = resumeShelfEpisode(
        state = state,
        animeId = 1,
        open = {
            state.value = state.value.copy(
                route = AppRoute.Details(it),
                navigationBackStack = state.value.navigationStackAfterOptionalPush(true),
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
            route = AppRoute.Details(1), navigationBackStack = home.navigationStackAfterOptionalPush(true),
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
