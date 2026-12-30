package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-mdpi")
class PhoneHomeLayoutTest {
    @get:Rule val compose = createComposeRule()

    private var handler: ((InputActionEvent) -> Boolean)? = null

    private fun pressPageBack() = compose.runOnIdle {
        assertTrue(checkNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = true)))
    }

    private val catalog = YummyDroidUiState(
        settings = AppSettings(contentLanguage = ContentLanguage.English),
        featured = LoadState.Ready(emptyList()), searchResults = LoadState.Ready(emptyList()),
    )

    @Test fun toolbarReservesOnlyOneSlotForQuickActions() {
        assertEquals(4, shelfToolCount(offline = false, hasShortcuts = false))
        assertEquals(5, shelfToolCount(offline = false, hasShortcuts = true))
        assertEquals(2, shelfToolCount(offline = true, hasShortcuts = false))
        assertEquals(3, shelfToolCount(offline = true, hasShortcuts = true))
    }

    @Test fun historyKeepsOneRefreshTargetOnNarrowPhonesEvenWhenEmptyBusyOrFailed() {
        val state = mutableStateOf(catalog.copy(homeSection = BrowseSection.History))
        var refreshes = 0
        val actions = noOpActions(refresh = { refreshes++ }, repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Toolbar actions must use the supplied callback") },
        ))
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) }
        }
        val refresh = action("Refresh history")
        val tools = listOf("Search", "Filters", "Refresh history", "Settings", "Account").map {
            action(it).assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        }
        assertTrue(tools.zipWithNext().all { (left, right) -> left.right <= right.left })
        assertTrue(tools.first().left >= 0.dp && tools.last().right <= 320.dp)
        compose.onNodeWithText("History").assertDoesNotExist()
        val menu = action("Menu").getUnclippedBoundsInRoot()
        assertTrue(menu.right - menu.left >= 48.dp && menu.right <= tools[2].left)
        refresh.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, refreshes)
            state.value = state.value.copy(historyAnime = LoadState.Loading, historyRefreshing = true)
        }
        refresh.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            state.value = state.value.copy(historyAnime = LoadState.Error("Offline"), historyRefreshing = false)
        }
        refresh.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(2, refreshes)
            state.value = catalog
        }
        compose.mainClock.advanceTimeBy(600)
        refresh.assertDoesNotExist()
        action("Menu").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-mdpi")
    fun historyRefreshIsReachableFromSettingsWithTheTvRemote() {
        var refreshes = 0
        val actions = noOpActions(refresh = { refreshes++ })
        val state = catalog.copy(
            homeSection = BrowseSection.History,
            settings = catalog.settings.copy(interfaceMode = InterfaceMode.Television),
        )
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) }
        }
        val lastTab = action("Downloads").getUnclippedBoundsInRoot()
        val firstTool = action("Search").getUnclippedBoundsInRoot()
        action("Settings").performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        val title = compose.onNodeWithText("History").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(title.left >= lastTab.right && title.right <= firstTool.left)
        assertTrue(kotlin.math.abs((lastTab.right + firstTool.left - title.left - title.right).value) <= 2f)
        action("Settings").performKeyInput { pressKey(Key.DirectionLeft) }
        action("Refresh history").assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun emptyHistoryOpensUpcomingEvenWhenCatalogHasASavedSearchAndResumeBanner() {
        val actions = noOpActions(register = { handler = it }, repository = YummyAnimeRepository(api = profileNavigationApi {
            check(it.url.encodedPath == "/anime")
            check(it.url.queryParameter("status") == "announcement")
            """[{"anime_id":7,"title":"Upcoming fixture"}]"""
        }))
        val state = catalog.copy(
            homeSection = BrowseSection.History, searchQuery = "saved",
            shelfResume = PlaybackProgress(42, 2, "Resume", "", "group", "2", 42_000, 120_000, 20),
        )
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) }
        }
        action("History").assertIsSelected()
        action("Menu").assertIsDisplayed().performClick()
        compose.onNodeWithText("Home").assertIsDisplayed()
        compose.onNodeWithText("Recommendations").assertIsDisplayed()
        for (label in listOf("Continue watching", "Hide from Continue", "New episodes", "Library")) {
            compose.onNodeWithText(label).assertDoesNotExist()
        }
        compose.onNodeWithText("Collections").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Announcements").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Upcoming fixture").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Upcoming fixture").assertIsDisplayed()
        val page = compose.assertCatalogPage("Announcements")
        assertPageNavigation()
        pressPageBack()
        page.assertDoesNotExist()
        compose.onNodeWithText("Upcoming fixture").assertDoesNotExist()
        // The narrow menu restores the last selected row, even when the first row is off screen.
        compose.onNodeWithText("Announcements").assertIsDisplayed()
        compose.onNodeWithText("Home").performScrollTo().assertIsDisplayed()
        compose.onNode(hasDialogTitle("Menu")).performSemanticsAction(SemanticsActions.Dismiss)
        action("History").assertIsSelected()
        action("Menu").assertIsDisplayed()
    }

    @Test fun feedAndRecommendationsCloseBackToOneMenuAndThenTheOriginalTab() {
        PersonalFeedStorage(RuntimeEnvironment.getApplication()).save(
            null, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - FeedSection.History),
        )
        val actions = noOpActions(register = { handler = it }, repository = YummyAnimeRepository(api = profileNavigationApi {
            check(it.url.encodedPath == "/feed")
            """{"recommends":[]}"""
        }))
        val state = catalog.copy(homeSection = BrowseSection.History)
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) }
        }
        action("Menu").performClick()
        val menu = compose.onNode(hasDialogTitle("Menu"))
        for ((entry, panel) in listOf("Home" to "Home", "Recommendations" to "Recommendations")) {
            compose.onNodeWithText(entry).performScrollTo().performClick()
            menu.assertDoesNotExist()
            val page = compose.assertCatalogPage(panel)
            assertPageNavigation()
            pressPageBack()
            page.assertDoesNotExist()
            menu.assertIsDisplayed()
            compose.onNodeWithText(entry).assertIsDisplayed()
        }
        menu.performSemanticsAction(SemanticsActions.Dismiss)
        menu.assertDoesNotExist()
        action("History").assertIsSelected()
    }

    @Test fun guestCanEnterACollectionReturnToTheListAndChooseTheCatalogTab() {
        val actions = noOpActions(register = { handler = it }, repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            check(request.header("Authorization") == null)
            when (request.url.encodedPath) {
                "/collection" -> """[{"id":7,"title":"Films"}]"""
                "/collection/7" -> """{"id":7,"title":"Films","animes":[{"anime_id":71,"title":"Festival"}]}"""
                else -> error("Unexpected request")
            }
        }))
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(catalog, false, false, 0, actions) }
        }
        action("Menu").performClick()
        compose.onNodeWithText("Collections").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Films").fetchSemanticsNodes().isNotEmpty() }
        val browser = compose.assertCatalogPage("Collections")
        compose.onNodeWithText("Films").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Festival").fetchSemanticsNodes().isNotEmpty() }
        val collection = compose.assertCatalogPage("Films")
        browser.assertDoesNotExist()
        assertPageNavigation()
        pressPageBack()
        collection.assertDoesNotExist()
        browser.assertIsDisplayed()
        compose.onNodeWithText("Films").assertIsDisplayed()
        action("Catalog").performClick()
        browser.assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        action("Catalog").assertIsSelected()
        action("Search").assertIsDisplayed()
    }

    private fun assertPageNavigation() {
        action("Back").assertDoesNotExist()
        for (label in listOf("Menu", "Settings", "Account", "Catalog", "History", "Schedule", "Downloads")) {
            action(label).assertIsDisplayed().assertHasClickAction()
        }
        action("Search").assertDoesNotExist()
        action("Filters").assertDoesNotExist()
        action("Refresh history").assertDoesNotExist()
    }

    @Test fun shortcutsStayInToolbarAndFocusMovesDownToFullWidthResumeAtDoubleFontScale() {
        val progress = PlaybackProgress(42, 2, "Resume", "", "group", "2", 42_000, 120_000, 20)
        val state = catalog.copy(shelfResume = progress)
        val clicks = mutableListOf<Long>()
        val actions = noOpActions(
            resume = { clicks += it },
            repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected request") }),
        )
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) }
            }
        }
        val menu = action("Menu").assertIsDisplayed()
        val bounds = menu.getUnclippedBoundsInRoot()
        assertEquals(48.dp, bounds.right - bounds.left)
        assertEquals(48.dp, bounds.bottom - bounds.top)
        assertEquals(action("Settings").getUnclippedBoundsInRoot().top, bounds.top)
        val resume = compose.onNodeWithText(progress.animeTitle).assertIsDisplayed()
        val card = resume.getUnclippedBoundsInRoot()
        assertTrue(card.top >= bounds.bottom)
        assertEquals(320.dp - shelfHorizontalPadding(320.dp) * 2, card.right - card.left)
        menu.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        menu.performKeyInput { pressKey(Key.DirectionDown) }
        resume.assertIsFocused().performClick()
        assertEquals(listOf(42L), clicks)
    }

    @Test fun activeQuerySitsBelowToolsAndLabeledTabsHaveSeparateTouchTargets() {
        val state = catalog.copy(searchQuery = "A very long search query")
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state, false, false, 0, remember { noOpActions() }) }
        }
        val tools = listOf("Search", "Filters", "Settings", "Account").map {
            action(it).assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        }
        assertTrue(tools.all { it.right - it.left >= 48.dp && it.bottom - it.top >= 48.dp })
        assertTrue(tools.zipWithNext().all { (a, b) -> a.top == b.top && a.right <= b.left })
        listOf("Edit query", "Clear search").forEach {
            assertTrue(action(it).assertHasClickAction().getUnclippedBoundsInRoot().top >= tools.first().bottom)
        }
        action("Catalog").assertIsSelected()
        val tabs = listOf("Catalog", "History", "Schedule", "Downloads").map {
            action(it).assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        }
        // A tab includes the entire caption. Adjacent slots can touch, but never overlap.
        assertTrue(tabs.all { it.top > 440.dp && it.bottom <= 568.dp && it.right - it.left >= 64.dp && it.bottom - it.top == 65.dp })
        assertTrue(tabs.zipWithNext().all { (a, b) -> a.right <= b.left && a.top == b.top })
        assertTrue(tabs.first().left >= 0.dp && tabs.last().right <= 320.dp)
    }

    @Test fun phoneDownloadsKeepTheTitleOnlyInTheBottomTab() {
        val state = catalog.copy(homeSection = BrowseSection.Downloads)
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state, false, false, 0, remember { noOpActions() }) }
        }
        action("Downloads").assertIsSelected()
        action("Settings").assertIsDisplayed()
        action("Account").assertIsDisplayed()
        action("Search").assertDoesNotExist()
        action("Filters").assertDoesNotExist()
        compose.onNodeWithText("Downloads").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun phoneKeepsTitlesInTabsAndUsesTheFlexibleSlotForSearch() {
        val state = androidx.compose.runtime.mutableStateOf(catalog)
        val actions = noOpActions(repository = YummyAnimeRepository(api = profileNavigationApi {
            error("Opening shortcuts should not make a network request")
        }))
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) }
        }
        val names = listOf("Menu", "Settings", "Account")
        fun positions() = names.map { action(it).assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot() }
        val initial = positions()
        val search = action("Search").assertIsDisplayed().getUnclippedBoundsInRoot()
        val filters = action("Filters").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(search.right <= filters.left && filters.right <= initial.first().left)
        compose.onNodeWithText("Catalog").assertDoesNotExist()
        assertTrue(search.right - search.left >= 92.dp)
        action("Community").assertDoesNotExist()
        assertTrue(initial.zipWithNext().all { (left, right) -> left.right <= right.left })
        for (page in listOf(BrowseSection.Schedule, BrowseSection.Downloads)) {
            compose.runOnIdle { state.value = catalog.copy(homeSection = page) }
            compose.mainClock.advanceTimeBy(600)
            val current = positions()
            assertEquals(initial.drop(1), current.drop(1))
            action("Search").assertDoesNotExist()
            action("Filters").assertDoesNotExist()
            val heading = if (page == BrowseSection.Schedule) "Schedule" else "Downloads"
            compose.onNodeWithText(heading).assertDoesNotExist()
            action(heading).assertIsSelected()
            assertTrue(current.first().right <= current[1].left)
            action("Menu").performClick()
            compose.onNodeWithText("Announcements").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Continue watching").assertDoesNotExist()
            compose.runOnIdle { pressDialogBack() }
            compose.onNodeWithText("Announcements").assertDoesNotExist()
        }
    }

    private fun action(description: String) = compose.onNodeWithContentDescription(description)
}
