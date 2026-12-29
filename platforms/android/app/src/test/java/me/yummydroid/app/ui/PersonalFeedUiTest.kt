package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.InMemorySharedPreferences
import me.yummydroid.app.LoadState
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.watchHistoryAnime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h640dp-mdpi")
class PersonalFeedUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun openingATabFromATitleKeepsItsFeedUntilBackAndDropsItOnExplicitTabSelection() {
        val title = AppScreenKey.Details(8)
        val navigation = CatalogNavigation().apply { owner = title }
        navigation.openMenuItem(SiteMenuAction.Home)
        val entry = navigation.stack.single()
        val session = navigation.feedSession(entry) { PersonalFeedSession() }
        session.openedSection = FeedSection.Schedule
        val page = checkNotNull(FeedSection.Schedule.destination(null, null, BrowseSection.History))
        navigation.open(page)
        navigation.keepLayers(listOf(AppScreenKey.Home))
        val mounted = checkNotNull(navigation.activePageFor(AppScreenKey.Home))
        assertEquals(page, mounted)
        var returned = false
        navigation.leavePrimary(mounted, { returned = true }, { error("Back must return to the title") })
        assertTrue(returned)
        assertEquals(entry, navigation.activePageFor(title))
        assertSame(session, navigation.feedSession(entry) { error("The feed must still be mounted") })
        navigation.reset()
        navigation.openMenuItem(SiteMenuAction.Home)
        assertTrue(session !== navigation.feedSession(navigation.stack.single()) { PersonalFeedSession() })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactEditorOnlySavesOnApplyAndRestoresHiddenRows() {
        var saved = PersonalFeedPreferences()
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ClassicAuditTheme { PersonalFeedEditor(saved, { saved = it }, {}) }
            }
        }
        compose.captureDialog("phone-personal-feed-editor")
        val actions = listOf("Reset", "Cancel", "Apply").map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue(actions.zipWithNext().all { (left, right) -> left.right < right.left && left.top == right.top })
        compose.onNodeWithText("Open my feed at startup").assertIsOff().performClick()
        compose.onNodeWithText("Continue watching").assertDoesNotExist()
        compose.onNodeWithText("New episodes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Move Recommendations up").performClick()
        compose.onNodeWithContentDescription("Hide Recently added section").performClick()
        compose.onNodeWithContentDescription("Show Recently added section").assertIsDisplayed()
        compose.runOnIdle { assertEquals(PersonalFeedPreferences(), saved) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            assertTrue(saved.onLaunch)
            assertEquals(FeedSection.Recommendations, saved.visible.first())
            assertFalse(FeedSection.Latest in saved.visible)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun recommendationsAndUpcomingShareOneRequestAndHiddenSourcesNeverStart() {
        val requests = CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            requests.add(request.url.encodedPath)
            """{"recommends":[{"anime_id":1,"title":"Pick"}],"announcements":[{"anime_id":2,"title":"Coming"}]}"""
        })
        val storage = PersonalFeedStorage(InMemorySharedPreferences())
        val sections = setOf(FeedSection.Recommendations, FeedSection.Upcoming)
        storage.save(null, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - sections))
        val opened = mutableListOf<Long>()
        val navigation = CatalogNavigation().apply { open(CatalogTarget.Feed) }
        val feed = navigation.stack.single()
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalCatalogNavigation provides navigation,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface {
                    if (navigation.stack.last() == feed) PersonalFeedDialog(
                        YummyDroidUiState(), repository, storage, loadHistory = { error("History is hidden") },
                        onOpenAnime = { opened += it }, onSignIn = {}, onDismiss = {}, entry = feed,
                    )
                }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Coming").fetchSemanticsNodes().isNotEmpty()
        }
        for ((heading, target) in listOf(
            "Recommendations" to CatalogTarget.Recommendations, "Upcoming titles" to CatalogTarget.Announcements,
        )) {
            compose.onNodeWithText(heading).assertHasClickAction().performClick()
            compose.runOnIdle {
                assertEquals(target, navigation.stack.last().target)
                navigation.close(navigation.stack.last()) { error("Back must return to the feed") }
            }
            compose.onNodeWithText(heading).assertIsDisplayed()
        }
        compose.captureCatalogPage("wide-personal-feed")
        val pick = compose.onNodeWithText("Pick").assertIsDisplayed()
        val bounds = pick.getUnclippedBoundsInRoot()
        assertTrue(kotlin.math.abs((bounds.bottom - bounds.top).value - (bounds.right - bounds.left).value * 1.5f) <= 1f)
        pick.performClick()
        compose.onNodeWithText("Coming").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(1L, 2L), opened)
            assertEquals(listOf("/feed"), requests.toList())
        }
    }

    @Test
    fun guestCanSignInFromLibraryWithoutASecondLibraryShortcut() {
        val storage = PersonalFeedStorage(InMemorySharedPreferences())
        storage.save(null, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - FeedSection.Library))
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("No guest library request expected") })
        var signIns = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface {
                    PersonalFeedDialog(
                        YummyDroidUiState(), repository, storage, loadHistory = { error("History is hidden") },
                        onOpenAnime = {}, onSignIn = { signIns++ }, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Library").assertHasClickAction()
        compose.onNodeWithText("Sign in to see your lists").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, signIns) }
    }

    @Test
    fun collectionCardsShowOnlyTheOwnerUntilDetailsConfirmTheSize() {
        val requests = CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            requests.add(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/collection" -> """[{"id":7,"title":"Films","owner":{"nickname":"Anya"},"animes":[]}]"""
                "/collection/7" -> """{"id":7,"title":"Films","animes":[{"anime_id":71,"title":"Festival"}]}"""
                else -> error("Unexpected request")
            }
        })
        val storage = PersonalFeedStorage(InMemorySharedPreferences())
        storage.save(null, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - FeedSection.Collections))
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface {
                    PersonalFeedDialog(
                        YummyDroidUiState(), repository, storage, loadHistory = { error("History is hidden") },
                        onOpenAnime = {}, onSignIn = {}, onDismiss = {},
                    )
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Films").fetchSemanticsNodes().isNotEmpty() }
        compose.assertCatalogPage("Home")
        compose.onNodeWithText("Anya").assertIsDisplayed()
        compose.onNodeWithText("Films").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Festival").fetchSemanticsNodes().isNotEmpty() }
        compose.assertCatalogPage("Films")
        compose.onNodeWithText("Anya").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.assertCatalogPage("Home")
        compose.onNodeWithText("Festival").assertDoesNotExist()
        compose.onNodeWithText("Anime (1) • Anya").assertIsDisplayed()
        assertEquals(listOf("/collection", "/collection/7"), requests.toList())
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun offscreenRowsWaitForScrollingAndScheduleDoesNotReloadHistory() {
        val requests = CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            requests.add(request.url.encodedPath)
            """{"recommends":[{"anime_id":9,"title":"Pick after scrolling"}]}"""
        })
        val order = listOf(FeedSection.History, FeedSection.Schedule, FeedSection.Recommendations)
        val other = FeedSection.entries - order.toSet()
        val storage = PersonalFeedStorage(InMemorySharedPreferences())
        storage.save(null, PersonalFeedPreferences(order + other, other.toSet()))
        val progress = PlaybackProgress(1, 21, "Anime 1", "", "group", "3", 42_000, 120_000, 10)
        val state = YummyDroidUiState(
            shelfResume = progress,
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(1))),
            historyProgress = mapOf(1L to progress),
            schedule = LoadState.Ready(emptyList()),
        )
        val historyLoads = mutableListOf<Boolean>()
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface {
                    PersonalFeedDialog(
                        state, repository, storage, loadHistory = { historyLoads += it },
                        onOpenAnime = {}, onSignIn = {}, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Continue watching").assertDoesNotExist()
        compose.onNodeWithText("New episodes").assertDoesNotExist()
        compose.onNodeWithText("History").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(false), historyLoads)
            assertTrue(requests.isEmpty())
        }
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("History")))
            .performScrollToIndex(2)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick after scrolling").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("/feed"), requests.toList())
        assertEquals(listOf(false), historyLoads)
    }

    @Test
    fun changingViewerOrRenewingTheSessionClosesThePreviousFeed() {
        var state by mutableStateOf(YummyDroidUiState())
        lateinit var open: androidx.compose.runtime.MutableState<Boolean>
        compose.setContent { open = rememberPersonalFeedOpen(state) }
        compose.runOnIdle {
            open.value = true
            state = state.copy(auth = AuthUiState(profile = UserProfile(1, "Viewer", "")))
        }
        compose.runOnIdle {
            assertFalse(open.value)
            open.value = true
            state = state.copy(contentSessionRevision = 1)
        }
        compose.runOnIdle { assertFalse(open.value) }
    }
}
