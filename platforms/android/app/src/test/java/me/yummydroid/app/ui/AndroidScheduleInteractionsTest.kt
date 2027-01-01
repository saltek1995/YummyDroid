package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.watchHistoryAnime
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-mdpi")
class AndroidScheduleInteractionsTest : RobolectricComposeFixture() {
    private val first = LocalDate.of(2024, 1, 31)
    private val selected = mutableLongStateOf(first.toEpochDay())
    private val changes = mutableListOf<Long>()
    private val opened = mutableListOf<Long>()
    private var focused = 0
    private var back: HomeBackToTopHandler? = null
    private lateinit var grid: LazyGridState

    @Test
    fun remoteCrossesTheMonthAndDownOpensTheBroadcastForTheNewDay() {
        val days = days(listOf(broadcast(1), broadcast(2, 1, aired = 4)))
        showReady(days, remote = true)
        node("Wed 31").assertIsSelected()
        press(Key.A)
        press(Key.DirectionLeft)
        compose.runOnIdle { assertTrue(changes.isEmpty()) }
        press(Key.DirectionRight)
        node("Thu 1").assertIsSelected()
        node("Episode 5").assertIsDisplayed()
        node("Anime 1").assertDoesNotExist()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        node("Anime 2").assertIsFocused().performClick()
        compose.runOnIdle {
            assertEquals(listOf(first.plusDays(1).toEpochDay()), changes)
            assertEquals(listOf(2L), opened)
            assertEquals(0, focused)
        }
    }

    @Test
    fun changingDaysResetsThePosterIndexAndBackScrollsOnlyTheSelectedDaysGrid() {
        val records = listOf(broadcast(1), broadcast(2)) + (10L..45L).map { broadcast(it, 1) }
        showReady(days(records))
        compose.runOnIdle { focused = 1 }
        node("Thu 1").performClick()
        node("Anime 10").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, focused)
            assertEquals(first.plusDays(1).toEpochDay(), selected.longValue)
            grid.requestScrollToItem(19)
        }
        compose.runOnIdle {
            val handler = checkNotNull(back)
            assertEquals(BrowseSection.Schedule, handler.section)
            assertTrue(handler.canHandleBackToTop())
            assertTrue(handler.handleBackToTop(withFocus = false))
        }
        node("Thu 1").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle {
            assertEquals(0, grid.firstVisibleItemIndex)
            assertEquals(0, grid.firstVisibleItemScrollOffset)
            assertFalse(checkNotNull(back).handleBackToTop(withFocus = false))
            assertEquals(listOf(first.plusDays(1).toEpochDay()), changes)
            assertTrue(opened.isEmpty())
        }
    }

    @Test
    fun gridWithoutAnEmbeddedCalendarReturnsUpToItsHostAndOpensTheVisibleTitle() {
        var exits = 0
        showReady(days(listOf(broadcast(11))), embedded = false, remote = true, exitUp = { exits++; true })
        node("Wed 31").assertDoesNotExist()
        node("All").assertDoesNotExist()
        val card = node("Anime 11")
        card.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        card.performKeyInput { pressKey(Key.DirectionUp) }
        compose.runOnIdle {
            assertEquals(1, exits)
            assertTrue(opened.isEmpty())
        }
        card.performClick()
        compose.runOnIdle { assertEquals(listOf(11L), opened) }
    }

    @Test
    fun libraryHidesTheChosenDayTemporarilyAndGuestRestoresTheUnfilteredCalendar() {
        val records = listOf(broadcast(1), broadcast(2, 1), broadcast(3, 2))
        val session = mutableStateOf(
            YummyDroidUiState(
                auth = AuthUiState(UserProfile(12, "Fixture", "")),
                schedule = LoadState.Ready(records),
                cardAnimeMarks = mapOf(1L to UserAnimeMark(isFavorite = true)),
                cardAnimeMarksReady = true, cardAnimeMarksComplete = true,
            ),
        )
        setEnglishContent(initialSection = BrowseSection.Schedule) {
            val viewer = session.value
            CompositionLocalProvider(LocalViewerId provides viewer.auth.profile?.id) {
                ScheduleSection(
                    state = rememberScheduleDays(viewer.schedule, ZoneOffset.UTC, Locale.ENGLISH),
                    viewer = viewer, gridState = rememberLazyGridState(), focusFirstRequest = FocusFirstRequest(),
                    focusCurrentRequestNonce = 0L, selectedEpochDay = selected.longValue,
                    onSelectedEpochDayChange = ::select, currentFocusedIndex = { focused },
                    onFocusedIndexChange = { focused = it }, onRetry = {}, onOpenAnime = { opened += it },
                )
            }
        }
        node("Thu 1").performClick()
        node("Anime 2").assertIsDisplayed()
        node("In my library").performClick()
        node("Wed 31").assertIsSelected()
        node("Thu 1").assertDoesNotExist()
        node("Anime 1").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(first.plusDays(1).toEpochDay(), selected.longValue)
            session.value = YummyDroidUiState(schedule = LoadState.Ready(records))
        }
        node("In my library").assertDoesNotExist()
        node("All").assertIsSelected()
        node("Thu 1").assertIsSelected()
        node("Anime 2").performClick()
        compose.runOnIdle {
            assertEquals(listOf(2L), opened)
            session.value = session.value.copy(schedule = LoadState.Ready(records.filterNot { it.anime.id == 2L }))
        }
        node("Fri 2").assertIsSelected()
        node("Anime 3").assertIsDisplayed()
        compose.runOnIdle { assertEquals(first.plusDays(2).toEpochDay(), selected.longValue) }
    }

    @Test
    fun compactDayPickerShowsTheActiveDateAndScopeChangesKeepTheOriginalSelection() {
        val days = days(listOf(broadcast(1), broadcast(2, 1), broadcast(3, 1)))
        val scope = mutableStateOf(ScheduleScope.All)
        var refreshes = 0
        setEnglishContent(initialSection = BrowseSection.Schedule) {
            val listing = remember(scope.value) {
                ScheduleListing(
                    days, ScheduleAccess(scope.value, signedIn = true, marksReady = true, marksComplete = true),
                    mapOf(1L to UserAnimeMark(isFavorite = true)), first,
                ) { _, _, _ -> emptyList() }
            }
            Box(Modifier.width(640.dp)) {
                ClientScheduleControls(
                    page = listing.page(selected.longValue), onSelectScope = { scope.value = it },
                    entry = remember { FocusRequester() }, onSelectDay = ::select,
                    layout = ScheduleLayout.Inline(
                        rowInput = Modifier, menuInput = { Modifier }, stepSection = { false },
                        scopeConfirmed = { scope.value == it }, enabled = true, refresh = { refreshes++ },
                    ),
                )
            }
        }
        button("Previous day").assertIsNotEnabled()
        button("Choose day").performClick()
        compose.onNode(isSelectable() and hasText("Wed, 31 January", substring = true)).assertIsSelected()
        val next = compose.onNode(isSelectable() and hasText("Thu, 1 February", substring = true))
        next.assertIsNotSelected().performClick()
        next.assertDoesNotExist()
        button("Next day").assertIsNotEnabled()
        button("Choose schedule view").performClick()
        node("In my library").performClick()
        compose.onNodeWithText("Wed, 31 January", substring = true).assertIsDisplayed()
        button("Choose schedule view").performClick()
        node("All").performClick()
        compose.onNodeWithText("Thu, 1 February", substring = true).assertIsDisplayed()
        button("Refresh schedule").performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertEquals(listOf(first.plusDays(1).toEpochDay()), changes)
        }
    }

    @Test
    fun draggingTheMonthLabelScrollsTheDatesWithoutSelectingADifferentRelease() {
        val start = LocalDate.of(2024, 1, 1)
        val groups = (0L..20L).map { day ->
            val date = start.plusDays(day)
            ScheduleDayGroup(date, date.toEpochDay(), emptyList())
        }
        val calendar = ScheduleCalendarModel(groups, Locale.ENGLISH)
        lateinit var runtime: ScheduleCalendarRuntime
        setEnglishContent(initialSection = BrowseSection.Schedule) {
            Box(Modifier.width(380.dp)) {
                ScheduleCalendarBlock(
                    calendar, 380.dp, groups.first().epochDay,
                    focusEffect = { current -> SideEffect { runtime = current } },
                    onExitUp = { false }, onExitDown = { false }, onSelectDay = ::select,
                )
            }
        }
        node("January").assertIsDisplayed().performTouchInput {
            swipe(center, center - Offset(36f, 0f), durationMillis = 220)
        }
        compose.runOnIdle {
            assertTrue(runtime.listState.canScrollBackward)
            assertEquals(groups.first().epochDay, runtime.navigationEpochDay)
            assertTrue(changes.isEmpty())
        }
    }

    @Test
    fun emptyCalendarAbsorbsMovementAndRecoversWhenOnlyOtherDatesReturn() {
        val calendar = mutableStateOf(ScheduleCalendarModel(emptyList(), Locale.ENGLISH))
        lateinit var runtime: ScheduleCalendarRuntime
        setEnglishContent(initialSection = BrowseSection.Schedule) {
            ScheduleCalendarBlock(
                calendar.value, 960.dp, selected.longValue,
                focusEffect = { current -> SideEffect { runtime = current } },
                onExitUp = { false }, onExitDown = { false }, onSelectDay = ::select,
            )
        }
        compose.runOnIdle {
            assertTrue(runtime.moveSelectedDay(1))
            assertTrue(changes.isEmpty())
            calendar.value = days(listOf(broadcast(2, 1), broadcast(3, 2))).calendar
        }
        compose.runOnIdle {
            assertEquals(0, runtime.selectedDayIndex())
            assertTrue(runtime.moveSelectedDay(1))
        }
        node("Fri 2").assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(first.plusDays(2).toEpochDay()), changes) }
    }

    @Test
    fun incomingMonthPushesThePinnedMonthOutOnlyAsFarAsItsVisibleSlot() {
        val groups = scheduleDayGroups(first, first.plusDays(1))
        val entries = scheduleCalendarEntries(groups, Locale.ENGLISH)
        val overlay = resolveScheduleCalendarMonthOverlay(
            groups, entries,
            visibleItems = listOf(
                VisibleScheduleCalendarItem(1, -56, 90),
                VisibleScheduleCalendarItem(2, 40, 84),
                VisibleScheduleCalendarItem(3, 130, 90),
            ),
            fallbackDayIndex = 0, monthSlotWidthPx = 90f, viewportEndPx = 380,
        )
        val chips = checkNotNull(overlay).chips
        assertEquals(listOf("January", "February"), chips.map { it.title })
        assertEquals(listOf(-50f, 40f), chips.map { it.offsetPx })
    }

    @Test
    fun aDateMissingFromTheMeasuredWindowEntersFromTheNavigationEdge() {
        val gap = listOf(VisibleScheduleCalendarItem(2, 90, 90), VisibleScheduleCalendarItem(4, 282, 90))
        for (window in listOf(emptyList(), gap)) {
            val move = ScheduleCalendarTargetScrollRequest(window, 90, 380, targetIndex = 3, direction = 1)
            assertEquals(ScheduleCalendarScrollAnchor.End, scheduleCalendarTargetScrollAnchor(move))
            assertEquals(ScheduleCalendarScrollAnchor.Start, scheduleCalendarTargetScrollAnchor(move.copy(direction = -1)))
        }
        assertNull(scheduleCalendarTargetScrollAnchor(ScheduleCalendarTargetScrollRequest(gap, 90, 380, 2, 0)))
    }

    @Test
    fun upcomingListDropsTheCurrentBroadcastAndPreservesSourceOrder() {
        val current = System.currentTimeMillis() / 1000L
        val earlier = broadcast(1).copy(nextEpisodeAtSeconds = current - 3600)
        val now = broadcast(2).copy(nextEpisodeAtSeconds = current)
        val later = broadcast(3).copy(nextEpisodeAtSeconds = current + 7200)
        val next = broadcast(4).copy(nextEpisodeAtSeconds = current + 3600)
        val records = listOf(later, earlier, now, next)
        assertEquals(listOf(later, next), upcomingScheduleItems(records))
        assertEquals(listOf(later), upcomingScheduleItems(records, current + 3600))
    }

    private fun showReady(
        days: ScheduleDays,
        embedded: Boolean = true,
        remote: Boolean = false,
        exitUp: () -> Boolean = { false },
    ) {
        val listing = ScheduleListing(
            days, ScheduleAccess(ScheduleScope.All, signedIn = false, marksReady = false, marksComplete = false),
            emptyMap(), first,
        ) { _, _, _ -> emptyList() }
        setEnglishContent(initialSection = BrowseSection.Schedule) {
            val input = LocalInputModeManager.current
            LaunchedEffect(remote) { if (remote) input.requestInputMode(InputMode.Keyboard) }
            grid = rememberLazyGridState()
            ScheduleReadySection(
                page = listing.page(selected.longValue), onSelectScope = {},
                gridState = grid, focusFirstRequest = FocusFirstRequest(), focusCurrentRequestNonce = 0L,
                calendarFocusRequestNonce = if (remote && embedded) 1L else 0L,
                showCalendarInGrid = embedded, selectedEpochDay = selected.longValue,
                onSelectedEpochDayChange = ::select, currentFocusedIndex = { focused },
                onFocusedIndexChange = { focused = it }, onRegisterBackToTopHandler = { back = it },
                onExitUp = exitUp, onOpenAnime = { opened += it },
            )
        }
    }

    private fun select(day: Long) {
        selected.longValue = day
        changes += day
    }

    private fun days(records: List<ScheduleAnime>) = ScheduleDays(records, ZoneOffset.UTC, Locale.ENGLISH)

    private fun broadcast(id: Long, offset: Long = 0, aired: Int = 1) = ScheduleAnime(
        watchHistoryAnime(id), aired, 12, 0,
        first.plusDays(offset).atTime(12, 0).toEpochSecond(ZoneOffset.UTC) + id,
    )

    private fun press(key: Key) = compose.onNode(isFocused()).performKeyInput { pressKey(key) }
    private fun node(text: String) = compose.onNodeWithText(text)
    private fun button(description: String) = compose.onNodeWithContentDescription(description)
}
