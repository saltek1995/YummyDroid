package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.InputAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class AndroidFocusTransitionsTest {
    @get:Rule val compose = createComposeRule()
    private val controls = AppNavigationController()

    @Test fun delayedBlockEntryWaitsForPlacementAndFocusabilityThenCompletesOnlyOnce() {
        val grid = VisualFocusGridState(3, { controls.focusContextRevision })
        val attached = mutableStateOf(false)
        val ready = mutableStateOf(false)
        var loads = 0
        grid.registerVirtualBlockEntry("episodes", 1) { loads++ }
        show {
            Column {
                Target("header", Modifier.visualFocusGridItemIfPresent(grid, 0))
                Row {
                    if (attached.value) {
                        val entry = Modifier.visualFocusGridItemIfPresent(grid, 1, "episodes")
                        if (ready.value) Target("first", entry) else Box(entry.size(40.dp))
                    }
                    Target("second", Modifier.visualFocusGridItemIfPresent(grid, 2, "episodes", 1))
                }
            }
        }
        focus("header")
        node("header").performKeyInput { pressKey(Key.DirectionDown) }.assertIsFocused()
        compose.runOnIdle {
            assertEquals(1, loads)
            assertFalse(grid.completePendingMaterializedFocus())
            attached.value = true
        }
        compose.runOnIdle {
            assertFalse(grid.completePendingMaterializedFocus())
            assertEquals(0, grid.focusedIndex)
            ready.value = true
        }
        compose.runOnIdle {
            assertTrue(grid.completePendingMaterializedFocus())
            assertFalse(grid.completePendingMaterializedFocus())
        }
        node("first").assertIsFocused()
        focus("header")
        compose.runOnIdle {
            assertTrue(grid.requestVirtualBlockEntry("episodes", 1))
            assertEquals(1, loads)
        }
        node("first").assertIsFocused()
    }

    @Test fun newInputOrAnInvalidReplacementPreventsLateEntryFromStealingFocus() {
        val grid = VisualFocusGridState(2, { controls.focusContextRevision })
        val visible = mutableStateOf(false)
        grid.registerVirtualBlockEntry("comments", 1) { visible.value = true }
        show {
            Column {
                Target("title", Modifier.visualFocusGridItemIfPresent(grid, 0))
                if (visible.value) Target("comments", Modifier.visualFocusGridItemIfPresent(grid, 1))
            }
        }
        focus("title")
        fun checkCancelled(replace: () -> Unit) {
            compose.runOnIdle {
                assertTrue(grid.requestVirtualBlockEntry("comments", 1))
                replace()
            }
            node("comments").assertExists()
            compose.runOnIdle {
                assertFalse(grid.completePendingMaterializedFocus())
                visible.value = false
            }
            node("title").assertIsFocused()
        }
        checkCancelled { controls.beginDirectionalInput() }
        checkCancelled { assertFalse(grid.requestVirtualBlockEntry("removed", 1)) }
        checkCancelled { assertFalse(grid.requestFocusTarget(-1, VisualGridDirection.Down, null)) }
        checkCancelled {
            val dialog = Any()
            controls.enterDialog(dialog)
            controls.leaveDialog(dialog)
        }
    }

    @Test fun updatingTheFocusedPosterKeyFollowsItAcrossReorderAndFallsBackIfRemoved() {
        val grid = VisualFocusGridState(2)
        val keys = mutableStateOf(listOf("a", "placeholder"))
        show {
            Column {
                Target("toolbar", Modifier)
                Row {
                    keys.value.forEachIndexed { index, key ->
                        Target(key, Modifier.visualFocusGridItem(grid, index, focusKey = key))
                    }
                }
            }
        }
        focus("placeholder")
        compose.runOnIdle { keys.value = listOf("a", "b") }
        node("b").assertIsFocused()
        compose.runOnIdle { assertEquals("b", grid.lastFocusedKey) }
        focus("toolbar")
        compose.runOnIdle { keys.value = listOf("b", "a") }
        node("toolbar").assertIsFocused()
        compose.runOnIdle {
            assertNull(grid.focusedIndex)
            assertEquals(1, grid.lastFocusedIndex)
            assertEquals("b", grid.lastFocusedKey)
            assertTrue(grid.requestLastFocusedFocus())
        }
        node("b").assertIsFocused()
        focus("toolbar")
        compose.runOnIdle { keys.value = listOf("c", "a") }
        node("toolbar").assertIsFocused()
        compose.runOnIdle {
            assertNull(grid.focusedIndex)
            assertEquals(0, grid.lastFocusedIndex)
            assertEquals("b", grid.lastFocusedKey)
            assertTrue(grid.requestLastFocusedFocus())
        }
        node("c").assertIsFocused()
    }

    @Test fun horizontalArrowLeavesAnEditorWithTheKeyboardHiddenUnlessItsExitHandlesTheKey() {
        var intercept = true
        var exits = 0
        show {
            Row(Modifier.navigationFocusBoundary()) {
                Target("query", Modifier.navigationFocusTarget(textInput = true) { exits++; intercept })
                Target("clear", Modifier.navigationFocusTarget())
            }
        }
        focus("query")
        node("query").performKeyInput { pressKey(Key.DirectionRight) }.assertIsFocused()
        compose.runOnIdle {
            assertEquals(1, exits)
            intercept = false
        }
        node("query").performKeyInput { pressKey(Key.DirectionRight) }
        node("clear").assertIsFocused()
        compose.runOnIdle { assertEquals(2, exits) }
    }

    @Test fun windowEntrySkipsUnplacedAndCollapsedTargetsAndTraversalNeedsAnActiveSource() {
        val window = Any()
        val requested = mutableListOf<String>()
        fun add(name: String, bounds: VisualFocusBounds?) = NavigationFocusTarget(
            enabled = { true }, bounds = { bounds }, requestFocus = { requested += name; true },
        ).also { controls.registerFocusTarget(window, it) }
        add("detached", null)
        add("collapsed", VisualFocusBounds(0, 0f, 0f, 0f, 40f))
        assertFalse(controls.moveWindowFocus(window, VisualGridDirection.Down))
        add("next row", rect(0, 0, 80))
        add("right", rect(0, 80, 20))
        val first = add("first", rect(0, 20, 20))
        assertFalse(controls.moveFocusedControl(VisualGridDirection.Right))
        assertTrue(controls.moveWindowFocus(window, VisualGridDirection.Down))
        first.focused = true
        assertTrue(controls.moveFocusedControl(VisualGridDirection.Right))
        assertEquals(listOf("first", "right"), requested)
    }

    @Test fun tiedControlsUseStableSlotOrderInBothDirectionsAndRespectTheirEnabledAxis() {
        val origin = rect(0, 0, 0).copy(blockKey = "row", vertical = false)
        val right = rect(1, 60, 0).copy(horizontal = false)
        val below = rect(2, 0, 60)
        val bounds = listOf(origin.copy(index = 5), right.copy(index = 4), below.copy(index = 3), below, right, origin)
        val moves = mapOf(
            InputAction.Right to Triple(origin, VisualGridDirection.Right, 1),
            InputAction.Left to Triple(right, VisualGridDirection.Left, 0),
            InputAction.Down to Triple(origin, VisualGridDirection.Down, 2),
            InputAction.Up to Triple(below, VisualGridDirection.Up, 0),
        )
        for ((action, move) in moves) {
            val (from, direction, expectedIndex) = move
            assertEquals(direction, action.toVisualGridDirectionOrNull())
            assertEquals(action == InputAction.Right || action == InputAction.Up, from.canNavigate(direction))
            assertEquals(expectedIndex, visualFocusDirectionalTarget(bounds, from.index, direction))
        }
        for (action in InputAction.entries - moves.keys) assertNull(action.toVisualGridDirectionOrNull())
    }

    @Test fun missingBlockEntryChoosesTheFirstVisibleSlotWithinItsOwnBlock() {
        val header = rect(0, 90, 0)
        fun episode(index: Int, x: Int, y: Int) = rect(index, x, y).copy(blockKey = "episodes", blockEntryIndex = 99)
        val bounds = listOf(
            header, episode(6, 90, 50), episode(5, 0, 100), episode(4, 0, 50), episode(3, 0, 50),
            rect(99, 0, 160).copy(blockKey = "comments"),
        )
        assertEquals(3, visualFocusDirectionalTarget(bounds, 0, VisualGridDirection.Down))
        assertEquals(6, visualFocusDirectionalTarget(bounds, 3, VisualGridDirection.Right))
    }

    @Test fun boundCalendarRequestScrollsOnlyTheScheduleAndANewerContentRequestCancelsPendingFocus() {
        lateinit var runtime: BrowseFocusRuntime
        lateinit var pager: BrowsePagerRuntime
        lateinit var coordinator: BrowseRootUiCoordinator
        lateinit var actions: BrowseFocusActions
        val top = FocusRequester()
        show {
            val scope = rememberCoroutineScope()
            pager = rememberBrowsePagerRuntime(0, BrowseSection.Schedule) { 4 }
            coordinator = rememberBrowseRootUiCoordinator(
                rememberLazyGridState(4), rememberLazyGridState(8), rememberLazyGridState(3),
            )
            runtime = remember { BrowseFocusRuntime(scope, top, controls) }
            actions = runtime.bindActions(
                BrowseSection.Schedule, true, false, coordinator.scheduleGridState, coordinator, emptyMap(), pager,
            ) { _, _ -> }
            val schedule = coordinator.scheduleGridState
            val showToolbar = remember(schedule) { derivedStateOf { schedule.firstVisibleItemIndex == 0 } }
            Column {
                if (showToolbar.value) {
                    Target("toolbar", Modifier.focusRequester(top))
                }
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.size(100.dp), state = coordinator.scheduleGridState) {
                    items(30) { Box(Modifier.size(40.dp)) }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(8, coordinator.scheduleGridState.firstVisibleItemIndex)
            pager.suppressedContentFocusSection = BrowseSection.Schedule
            assertTrue(actions.requestScheduleCalendarFocus())
            assertNull(pager.suppressedContentFocusSection)
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(0, coordinator.scheduleGridState.firstVisibleItemIndex)
            assertEquals(0, coordinator.scheduleGridState.firstVisibleItemScrollOffset)
            assertEquals(4, coordinator.catalogGridState.firstVisibleItemIndex)
            assertEquals(3, coordinator.historyGridState.firstVisibleItemIndex)
            assertEquals(1L, runtime.scheduleCalendarFocusRequestNonce)
            assertTrue(actions.requestScheduleCalendarFocus())
            assertTrue(actions.requestCurrentContentFocus())
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(1L, runtime.scheduleCalendarFocusRequestNonce)
            assertEquals(1L, runtime.contentFocusRequestNonce)
            coordinator.scheduleGridState.requestScrollToItem(8)
        }
        node("toolbar").assertDoesNotExist()
        compose.runOnIdle { assertTrue(actions.requestTopActionsFocus()) }
        compose.mainClock.advanceTimeBy(1_000)
        node("toolbar").assertIsFocused()
        compose.runOnIdle {
            assertEquals(0, coordinator.scheduleGridState.firstVisibleItemIndex)
            assertTrue(actions.requestTopActionsFocus())
            assertFalse(controls.isActive(UiControlOperation.NavigationLatest))
        }
    }

    @Test fun detachedTabFallsBackToCatalogThenToolbarAndOfflineDownloadsKeepTheirContentPosition() {
        val catalog = FocusRequester()
        val toolbar = FocusRequester()
        val showCatalog = mutableStateOf(true)
        lateinit var runtime: BrowseFocusRuntime
        lateinit var pager: BrowsePagerRuntime
        lateinit var coordinator: BrowseRootUiCoordinator
        lateinit var scope: CoroutineScope
        show {
            scope = rememberCoroutineScope()
            pager = rememberBrowsePagerRuntime(0, BrowseSection.Downloads) { 4 }
            coordinator = rememberBrowseRootUiCoordinator(
                rememberLazyGridState(), rememberLazyGridState(), rememberLazyGridState(),
            )
            runtime = remember { BrowseFocusRuntime(scope, toolbar, controls) }
            Row {
                if (showCatalog.value) Target("catalog", Modifier.focusRequester(catalog))
                Target("toolbar", Modifier.focusRequester(toolbar))
            }
        }
        fun bind(offline: Boolean) = runtime.bindActions(
            BrowseSection.Downloads, true, offline, coordinator.scheduleGridState, coordinator,
            mapOf(BrowseSection.History to FocusRequester(), BrowseSection.Catalog to catalog), pager,
        ) { _, _ -> }
        compose.runOnIdle { assertTrue(bind(false).requestSectionTabsFocus(BrowseSection.History, false)) }
        node("catalog").assertIsFocused()
        compose.runOnIdle { showCatalog.value = false }
        compose.runOnIdle { assertTrue(bind(false).requestSectionTabsFocus(BrowseSection.History, false)) }
        node("toolbar").assertIsFocused()
        compose.runOnIdle { showCatalog.value = true }
        focus("catalog")
        compose.runOnIdle {
            val offline = bind(true)
            assertTrue(offline.requestSectionTabsFocus(BrowseSection.Downloads, false))
            controls.launchRootUiTransition(scope) { awaitCancellation() }
            assertTrue(controls.isActive(UiControlOperation.NavigationLatest, controls))
            pager.suppressedContentFocusSection = BrowseSection.Downloads
            assertTrue(offline.requestFirstContentFocus())
            assertFalse(controls.isActive(UiControlOperation.NavigationLatest))
            assertNull(pager.suppressedContentFocusSection)
            assertEquals(1L, runtime.contentFocusRequestNonce)
            assertEquals(0L, runtime.firstFocusRequestNonce)
        }
        node("toolbar").assertIsFocused()
    }

    private fun rect(id: Int, x: Int, y: Int) =
        VisualFocusBounds(id, x.toFloat(), y.toFloat(), x + 40f, y + 40f)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides controls, content = content)
        }
    }

    @Composable private fun Target(tag: String, modifier: Modifier) {
        Box(modifier.size(40.dp).testTag(tag).focusable())
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    private fun focus(tag: String) {
        node(tag).performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
    }
}
