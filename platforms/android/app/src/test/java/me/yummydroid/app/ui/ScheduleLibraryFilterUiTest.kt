package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class ScheduleLibraryFilterUiTest {
    @get:Rule val compose = createComposeRule()

    private val state = mutableStateOf(
        YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(1, "User", "")),
            cardAnimeMarksReady = true,
            cardAnimeMarksComplete = true,
            schedule = LoadState.Ready((1L..2L).map { ScheduleAnime(watchHistoryAnime(it), 1, 2, 0, it) }),
        ),
    )

    private val loading get() = compose.onNodeWithText("Loading your library…")
    private val incomplete get() = compose.onNodeWithText("Incomplete library. Some episodes may be missing.")
    private val noEpisodes get() = compose.onNodeWithText("No new episodes for you this week.", substring = true)

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun signedInEmptyWeekWaitsForCompleteMarksBeforeDeclaringNoEpisodes() {
        state.value = state.value.copy(cardAnimeMarksReady = false, cardAnimeMarksComplete = false)
        showSchedule()
        loading.assertDoesNotExist()
        val week = compose.onNodeWithText("My week")
        week.performClick()
        val tab = week.assertIsSelected().fetchSemanticsNode().boundsInRoot
        val loadingText = loading.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(loadingText.top >= tab.bottom)
        noEpisodes.assertDoesNotExist()
        incomplete.assertDoesNotExist()

        compose.runOnIdle { state.value = state.value.copy(cardAnimeMarksReady = true) }
        val hint = incomplete.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue(hint.top >= tab.bottom && hint.left >= screen.left && hint.right <= screen.right)
        assertTrue(hint.height <= with(compose.density) { 56.dp.toPx() })
        loading.assertDoesNotExist()
        noEpisodes.assertDoesNotExist()
        compose.onNodeWithText("All").performClick()
        incomplete.assertDoesNotExist()
        week.performClick()
        incomplete.assertIsDisplayed()

        compose.runOnIdle { state.value = state.value.copy(cardAnimeMarksComplete = true) }
        week.assertIsSelected()
        incomplete.assertDoesNotExist()
        loading.assertDoesNotExist()
        noEpisodes.assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun weekKeepsHistoryBroadcastAndRemoteFocusWhileMarksLoad() {
        val start = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        state.value = state.value.copy(
            schedule = LoadState.Ready(listOf(ScheduleAnime(watchHistoryAnime(1), 3, 12, 0, start + 3600))),
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(1))),
            cardAnimeMarksReady = false,
            cardAnimeMarksComplete = false,
        )
        showSchedule(remote = true)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("All").performKeyInput { pressKey(Key.DirectionRight) }
        val week = compose.onNodeWithText("My week")
        val tab = week.assertIsFocused().assertIsSelected().fetchSemanticsNode().boundsInRoot
        loading.assertIsDisplayed()
        val card = compose.onNodeWithText("Anime 1")
        card.assertIsDisplayed()

        compose.runOnIdle { state.value = state.value.copy(cardAnimeMarksReady = true) }
        val hint = incomplete.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(hint.top >= tab.bottom && hint.bottom <= card.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top)
        assertTrue(hint.height <= with(compose.density) { 28.dp.toPx() }, "Hint $hint, screen ${compose.onRoot().fetchSemanticsNode().boundsInRoot}")
        week.assertIsFocused()
        loading.assertDoesNotExist()
        noEpisodes.assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(cardAnimeMarksComplete = true) }
        incomplete.assertDoesNotExist()
        week.assertIsFocused().assertIsSelected()
        card.assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun narrowScheduleHeaderSwipesBetweenScopesWithoutMovingTheCalendar() {
        showSchedule()
        val all = compose.onNodeWithText("All")
        val library = compose.onNodeWithText("In my library")
        val week = compose.onNodeWithText("My week")
        val first = all.assertIsSelected().fetchSemanticsNode().boundsInRoot
        val middle = library.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val last = week.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(first.right < middle.left && middle.right < last.left)
        assertTrue(first.height == middle.height && middle.height == last.height)
        library.performTouchInput { swipeLeft() }
        library.assertIsSelected().performTouchInput { swipeLeft() }
        week.assertIsSelected()
        library.performTouchInput { swipeRight() }
        library.assertIsSelected().performTouchInput { swipeRight() }
        all.assertIsSelected()
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
    }

    @Test
    fun touchFilterTracksMarkChangesAndClearsOnAccountChange() {
        state.value = state.value.copy(cardAnimeMarksComplete = false)
        showSchedule()
        val filter = compose.onNodeWithText("In my library")
        filter.assertDoesNotExist()
        compose.onNodeWithText("My week").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(cardAnimeMarksComplete = true) }
        filter.assertIsNotSelected().performClick()
        compose.onNodeWithText("No anime from your library are on the schedule").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(cardAnimeMarks = mapOf(2L to UserAnimeMark(isFavorite = true))) }
        filter.assertIsSelected()
        compose.onNodeWithText("Anime 1").assertDoesNotExist()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(auth = AuthUiState(profile = UserProfile(2, "Other", ""))) }
        filter.assertIsNotSelected()
        compose.onNodeWithText("All").assertIsSelected()
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(auth = AuthUiState()) }
        filter.assertDoesNotExist()
        compose.onNodeWithText("My week").assertIsDisplayed()
    }

    @Test
    fun removingTheFilterRestoresTheDayHiddenByIt() {
        state.value = state.value.copy(
            schedule = LoadState.Ready(listOf(
                ScheduleAnime(watchHistoryAnime(1), 1, 2, 0, 100),
                ScheduleAnime(watchHistoryAnime(2), 1, 2, 0, 90_000),
            )),
            cardAnimeMarks = mapOf(2L to UserAnimeMark(isFavorite = true)),
        )
        showSchedule()
        val filter = compose.onNodeWithText("In my library")
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        filter.performClick()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
    }

    @Test
    fun scheduleDoesNotRepeatProfileQueueWhenEmptyOrOffline() {
        showSchedule()
        compose.onNodeWithText("In my library").performClick()
        compose.onNodeWithText("No anime from your library are on the schedule").assertIsDisplayed()
        compose.onNodeWithText("New episodes").assertDoesNotExist()
        compose.runOnIdle {
            state.value = state.value.copy(auth = AuthUiState(), schedule = LoadState.Ready(emptyList()))
        }
        compose.onNodeWithText("Watch later").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(schedule = LoadState.Error("Offline")) }
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithText("Watch later").assertDoesNotExist()
    }

    @Test
    fun cardMatchesNextBroadcastAndUnknownEpisodeNeverDisplaysZero() {
        state.value = state.value.copy(schedule = LoadState.Ready(listOf(
            ScheduleAnime(watchHistoryAnime(1), 3, 12, 100, 200),
            ScheduleAnime(watchHistoryAnime(2), 0, 0, 0, 300),
        )))
        showSchedule()
        compose.onNodeWithText("Episode 4").assertIsDisplayed()
        compose.onNodeWithText("Broadcast").assertIsDisplayed()
        compose.onNodeWithText("Episode 0", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun remoteMovesBetweenScopesAndKeepsFocusWhenTheCalendarReturns() {
        showSchedule(remote = true)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
        val all = compose.onNodeWithText("All")
        val library = compose.onNodeWithText("In my library")
        all.assertIsFocused().assertIsSelected().performKeyInput { pressKey(Key.DirectionRight) }
        library.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("My week").assertIsFocused().assertIsSelected().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("New episodes").assertDoesNotExist()
        library.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        all.assertIsSelected().assertIsFocused()
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        all.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
        all.assertIsFocused()
    }

    @Test
    fun guestCanSeeBothBroadcastsOfOneTitleAndStartingAnEpisodeRemovesOnlyThatNumber() {
        val start = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        state.value = YummyDroidUiState(
            schedule = LoadState.Ready(listOf(
                ScheduleAnime(watchHistoryAnime(1), 3, 12, start + 3600, start + 7200),
                ScheduleAnime(watchHistoryAnime(2), 4, 12, 0, start + 10_800),
            )),
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(1))),
        )
        showSchedule()
        compose.onNodeWithText("In my library").assertDoesNotExist()
        compose.onNodeWithText("My week").performClick()
        loading.assertDoesNotExist()
        incomplete.assertDoesNotExist()
        compose.onNodeWithText("Episode 3").assertIsDisplayed()
        compose.onNodeWithText("Episode 4").assertIsDisplayed()
        compose.onNodeWithText("01:00").assertIsDisplayed()
        compose.onNodeWithText("02:00").assertIsDisplayed()
        compose.onNodeWithText("Anime 2").assertDoesNotExist()
        compose.runOnIdle {
            state.value = state.value.copy(historyProgress = mapOf(1L to watchHistoryProgress(1, 11, "3", updatedAtMs = 30)))
        }
        compose.onNodeWithText("Episode 3").assertDoesNotExist()
        compose.onNodeWithText("Episode 4").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(historyStartedThrough = mapOf(1L to 4)) }
        compose.onNodeWithText("Episode 4").assertDoesNotExist()
        noEpisodes.assertIsDisplayed()
        loading.assertDoesNotExist()
        incomplete.assertDoesNotExist()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun tvMountPreservesBothRowsAndAnImmediateFocusRequest() {
        state.value = state.value.copy(
            schedule = LoadState.Ready((1L..12L).map { ScheduleAnime(watchHistoryAnime(it), 1, 2, 0, it) }),
        )
        compose.mainClock.autoAdvance = false
        showSchedule()
        fun poster(id: Int) = compose.onNode(
            hasClickAction() and (hasContentDescription("Anime $id") or hasText("Anime $id")),
        )
        val initial = listOf(1, 7).map { poster(it).fetchSemanticsNode().boundsInRoot }
        assertTrue(initial[0].top < initial[1].top)
        val first = poster(1).fetchSemanticsNode().id
        poster(1).performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(5) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            poster(1).assertIsFocused()
            kotlin.test.assertEquals(first, poster(1).fetchSemanticsNode().id)
            kotlin.test.assertEquals(initial, listOf(1, 7).map { poster(it).fetchSemanticsNode().boundsInRoot })
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Anime 7").assertIsDisplayed()
        poster(1).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        poster(7).assertIsFocused()
    }

    private fun showSchedule(remote: Boolean = false) {
        compose.setContent {
            val mode = LocalInputModeManager.current
            val day = remember { mutableStateOf(0L) }
            LaunchedEffect(Unit) { if (remote) mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalViewerId provides state.value.auth.profile?.id,
            ) {
                YummyDroidTheme {
                    val schedule = rememberScheduleDays(state.value.schedule, ZoneOffset.UTC, Locale.ENGLISH)
                    ScheduleSection(
                        state = schedule,
                        viewer = state.value,
                        gridState = rememberLazyGridState(),
                        focusFirstRequest = FocusFirstRequest(),
                        focusCurrentRequestNonce = 0L,
                        calendarFocusRequestNonce = if (remote) 1L else 0L,
                        selectedEpochDay = day.value,
                        onSelectedEpochDayChange = { day.value = it },
                        currentFocusedIndex = { 0 },
                        onFocusedIndexChange = {},
                        onRetry = {},
                        onOpenAnime = {},
                    )
                }
            }
        }
    }
}
