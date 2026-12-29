package me.yummydroid.app

import android.app.Application
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.LinkedContent.Section
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SectionLinksTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val state = MutableStateFlow(YummyDroidUiState())
    private val opened = mutableListOf<Long>()
    private val selected = mutableListOf<BrowseSection>()
    private var closed = 0

    private suspend fun dispatch(
        target: Section,
        consume: () -> Boolean = { true },
        readLatest: suspend (YummyDroidUiState) -> Long? = app::latestContinueAnimeId,
    ) = openSectionLink(
        target, state, readLatest, consume, { closed++ }, { selected += it }, { opened += it },
    )

    @Test
    fun navigationFromDetailsDoesNotWaitForLoginOrReadHistory() = runBlocking {
        state.value = state.value.copy(route = AppRoute.Details(15), auth = AuthUiState(loading = true))
        dispatch(Section.Schedule) { error("Unexpected history read") }
        dispatch(Section.Downloads) { error("Unexpected history read") }
        state.value = state.value.copy(forcedOfflineMode = true)
        dispatch(Section.Schedule) { error("Unexpected history read") }
        assertEquals(listOf(BrowseSection.Schedule, BrowseSection.Downloads, BrowseSection.Downloads), selected)
        assertEquals(3, closed)
    }

    @Test
    fun coldStartWaitsForViewerAndMarksAndOpensOnlyTheirLatestUnfinishedTitle() = runBlocking {
        val storage = PlaybackProgressStorage(app)
        storage.switchProfile(7)
        storage.replaceAll(listOf(
            watchHistoryProgress(10, 1, updatedAtMs = 10),
            watchHistoryProgress(20, 2, updatedAtMs = 20),
            watchHistoryProgress(30, 3, positionMs = 2_000, updatedAtMs = 30),
        ))
        storage.switchProfile(8)
        storage.save(watchHistoryProgress(40, 4, updatedAtMs = 40))
        state.value = state.value.copy(auth = AuthUiState(loading = true))
        val request = launch(start = CoroutineStart.UNDISPATCHED) { dispatch(Section.ContinueWatching) }
        assertFalse(request.isCompleted)
        state.value = state.value.copy(
            auth = AuthUiState(profile = UserProfile(7, "Viewer", "")),
            cardAnimeMarks = mapOf(20L to UserAnimeMark(UserAnimeListMark.Watched)),
            cardAnimeMarksReady = true,
        )
        withTimeout(5_000) { request.join() }
        assertEquals(listOf(10L), opened)
        assertTrue(selected.isEmpty())
        assertEquals(1, closed)
    }

    @Test
    fun guestSkipsAccountHistoryAndOfflineSkipsUndownloadedEpisodes() = runBlocking {
        val storage = PlaybackProgressStorage(app)
        storage.switchProfile(8)
        storage.save(watchHistoryProgress(42, 4, updatedAtMs = 40))
        dispatch(Section.ContinueWatching)
        storage.switchProfile(null)
        storage.save(watchHistoryProgress(15, 2, updatedAtMs = 20))
        dispatch(Section.ContinueWatching)
        state.value = state.value.copy(forcedOfflineMode = true, offlineEntries = LoadState.Ready(emptyList()))
        dispatch(Section.ContinueWatching)
        assertEquals(listOf(15L), opened)
        assertEquals(listOf(BrowseSection.History, BrowseSection.Downloads), selected)
    }

    @Test
    fun replacedRequestAndLateResultsFromAnOldSessionCannotNavigateOrCloseDialogs() = runBlocking {
        dispatch(Section.ContinueWatching, consume = { false }) { 42L }
        dispatch(Section.ContinueWatching) {
            state.value = it.copy(contentSessionRevision = it.contentSessionRevision + 1)
            42L
        }
        assertTrue(opened.isEmpty())
        assertTrue(selected.isEmpty())
        assertEquals(0, closed)
    }
}
