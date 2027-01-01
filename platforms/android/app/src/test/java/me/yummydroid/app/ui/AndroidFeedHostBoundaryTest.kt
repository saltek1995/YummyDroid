package me.yummydroid.app.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.time.Instant
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.FeedSection
import me.yummydroid.app.InMemorySharedPreferences
import me.yummydroid.app.LoadState
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PersonalFeedSource
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.hostAnime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w640dp-h840dp-mdpi")
class AndroidFeedHostBoundaryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val modal = YummyDroidAppModalState()
    private val menu = mutableStateOf<SiteMenuAction?>(null)
    private var state by mutableStateOf(YummyDroidUiState())
    private var focused by mutableStateOf(true)
    private lateinit var open: MutableState<Boolean>
    private val storage get() = PersonalFeedStorage(compose.activity)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun tvLaunchUsesTheChosenViewerOnceAndManualEntryKeepsItsOwnBackPath() {
        val pages = CatalogNavigation()
        val viewer = UserProfile(42, "Viewer", "")
        storage.save(viewer.id, PersonalFeedPreferences(onLaunch = true))
        compose.activity.askViewerOnLaunch = true
        state = state.copy(auth = AuthUiState(loading = true))
        showHost(launcher = true, pages = pages)
        val chooser = compose.runOnIdle {
            ViewModelProvider(compose.activity)[StartupViewerModel::class.java]
        }
        compose.runOnIdle {
            assertEquals(StartupViewerModel.Phase.Pending, chooser.phase)
            state = state.copy(auth = AuthUiState(viewer))
        }
        compose.runOnIdle {
            assertTrue(pages.stack.isEmpty())
            focused = false
            chooser.finish()
        }
        compose.runOnIdle {
            assertTrue(pages.stack.isEmpty())
            assertEquals(StartupViewerModel.Phase.Finished, chooser.phase)
            assertTrue(storage.load(viewer.id).onLaunch)
            focused = true
        }
        // The preference read resumes on the main looper before a second effect pushes the page.
        compose.waitUntil(5_000) { compose.runOnIdle { pages.stack.isNotEmpty() } }
        compose.runOnIdle {
            val entry = pages.stack.single()
            assertEquals(CatalogTarget.Feed, entry.target)
            assertEquals(CatalogOrigin.Parent, entry.origin)
            assertFalse(open.value)
            pages.close(entry) { error("Startup has no menu to return to") }
            state = state.copy(contentSessionRevision = 1)
        }
        compose.runOnIdle {
            assertTrue(pages.stack.isEmpty())
            open.value = true
        }
        compose.runOnIdle {
            val manual = pages.stack.single()
            assertEquals(CatalogOrigin.Menu, manual.origin)
            pages.close(manual) { menu.value = it }
            assertEquals(SiteMenuAction.Home, menu.value)
            assertTrue(pages.stack.isEmpty())
        }
    }

    @Test
    fun guestCanSignInFromTheLibraryAndOnlyExplicitBackRestoresTheMenu() {
        storage.save(null, only(FeedSection.Library))
        showHost()
        compose.runOnIdle { open.value = true }
        compose.onNodeWithText("Sign in to see your lists").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(modal.loginDialogOpen)
            assertFalse(open.value)
            assertNull(menu.value)
            modal.closeAllDialogs()
            open.value = true
        }
        compose.onNodeWithText("Library").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle {
            assertFalse(open.value)
            assertFalse(modal.loginDialogOpen)
            assertEquals(SiteMenuAction.Home, menu.value)
        }
    }

    @Test
    fun aDestinationIntentClosesTheFeedAndOfflineModeRejectsANewRequest() {
        storage.save(null, only(FeedSection.History).copy(onLaunch = true))
        showHost(launcher = true)
        awaitText("History is empty")
        compose.runOnIdle {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val activity = compose.activity
            instrumentation.callActivityOnNewIntent(activity, launcherIntent())
            assertTrue(open.value)
            instrumentation.callActivityOnNewIntent(activity, Intent(Intent.ACTION_SEARCH))
            assertFalse(open.value)
        }
        compose.onNodeWithText("History").assertDoesNotExist()
        compose.runOnIdle { open.value = true }
        awaitText("History is empty")
        compose.runOnIdle { state = state.copy(forcedOfflineMode = true) }
        compose.onNodeWithText("History").assertDoesNotExist()
        compose.runOnIdle { open.value = true }
        compose.runOnIdle {
            assertFalse(open.value)
            state = state.copy(forcedOfflineMode = false)
        }
        compose.runOnIdle {
            assertFalse(open.value)
            assertNull(menu.value)
        }
        compose.onNodeWithText("History").assertDoesNotExist()
    }

    @Test
    fun cachedBroadcastAndPrimaryHeadingEachLeaveTheFeedWithoutRestoringTheMenu() {
        val next = Instant.now().epochSecond + 86_400
        val episode = ScheduleAnime(hostAnime(9), 3, 12, 0, next)
        state = state.copy(schedule = LoadState.Ready(listOf(episode)))
        storage.save(null, only(FeedSection.Schedule))
        showHost()
        compose.runOnIdle { open.value = true }
        compose.onNodeWithText("Episode 4 ·", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Anime 9").performClick()
        compose.runOnIdle {
            assertFalse(open.value)
            assertNull(menu.value)
            open.value = true
        }
        compose.onNodeWithText("Schedule").performClick()
        compose.runOnIdle {
            assertFalse(open.value)
            assertNull(menu.value)
            assertFalse(modal.loginDialogOpen)
        }
    }

    @Test
    fun failedRefreshKeepsTheLastRecommendationAndRetryReplacesItOnce() {
        val requests = CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            requests.add(request.url.encodedPath)
            when (requests.size) {
                1 -> """{"recommends":[{"anime_id":1,"title":"First pick"}]}"""
                2 -> throw IOException("Connection lost")
                else -> """{"recommends":[{"anime_id":2,"title":"Replacement pick"}]}"""
            }
        })
        storage.save(null, only(FeedSection.Recommendations))
        showHost(repository = repository)
        compose.runOnIdle { open.value = true }
        awaitText("First pick")
        compose.onNodeWithContentDescription("Refresh").performClick()
        awaitText("Could not load this section")
        compose.onNodeWithText("First pick").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        awaitText("Replacement pick")
        compose.onNodeWithText("First pick").assertDoesNotExist()
        compose.onNodeWithText("Could not load this section").assertDoesNotExist()
        assertEquals(List(3) { "/feed" }, requests.toList())
    }

    @Test
    fun profileEditorDiscardsResetOnCancelAndAppliesVisibleRowsOnlyToThisViewer() {
        val preferences = only(FeedSection.Latest, FeedSection.Recommendations, FeedSection.Upcoming, FeedSection.Library)
        val store = PersonalFeedStorage(InMemorySharedPreferences())
        store.save(42L, preferences)
        val owners = CopyOnWriteArrayList<Long?>()
        val source = PersonalFeedSource(
            viewer = 42L,
            api = profileNavigationApi { "{}" },
            tokenForProfile = { if (it == 42L) "fixture" else null },
            cachedPage = { _, owner ->
                owners.add(owner)
                emptyList()
            },
        )
        val session = PersonalFeedSession()
        showScreen(session, source, store)
        for (text in listOf(
            "Nothing found", "No recommendations yet", "No upcoming releases yet",
            "Add anime to a list or your favorites to see it here.",
        )) awaitText(text)
        assertEquals(setOf(null, 42L), owners.toSet())
        compose.onNodeWithText("Sign in to see your lists").assertDoesNotExist()
        compose.onNodeWithContentDescription("Customize feed").performClick()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertFalse(session.editing)
            assertEquals(preferences, store.load(42L))
        }
        compose.onNodeWithContentDescription("Customize feed").performClick()
        compose.onNodeWithContentDescription("Hide Recently added section").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Recently added").assertDoesNotExist()
        compose.onNodeWithText("Library").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(preferences.toggle(FeedSection.Latest), store.load(42L))
            assertEquals(PersonalFeedPreferences(), store.load(null))
            assertFalse(FeedSection.Latest in session.requested)
            assertFalse(FeedSection.Latest in session.retained)
        }
    }

    @Test
    fun leavingDuringAScheduleRequestCancelsItAndReturningRestartsTheSameRevision() {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val store = PersonalFeedStorage(InMemorySharedPreferences())
        store.save(null, only(FeedSection.Schedule))
        val source = PersonalFeedSource(
            viewer = null,
            api = profileNavigationApi { throw IOException("Only the schedule is visible") },
            tokenForProfile = { null },
            schedule = {
                if (started.complete(Unit)) {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
                emptyList()
            },
        )
        val session = PersonalFeedSession()
        var mounted by mutableStateOf(true)
        showScreen(session, source, store) { mounted }
        compose.waitUntil(5_000) { compose.runOnIdle { started.isCompleted } }
        compose.runOnIdle { mounted = false }
        compose.waitUntil(5_000) { compose.runOnIdle { cancelled.isCompleted } }
        compose.runOnIdle { mounted = true }
        awaitText("Schedule is empty")
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, session.revision) }
    }

    private fun showScreen(
        session: PersonalFeedSession,
        source: PersonalFeedSource,
        store: PersonalFeedStorage,
        mounted: () -> Boolean = { true },
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface {
                    if (mounted()) CatalogPage("Home", {}, session.toolbarTools()) {
                        PersonalFeedScreen(
                            session, source, store, Locale.ENGLISH, cachedSchedule = null,
                            history = LoadState.Ready(emptyList()), progress = emptyMap(),
                            loadHistory = {}, onOpenAnime = {}, onOpenCollection = {}, onOpenSection = {},
                        )
                    }
                }
            }
        }
    }

    private fun only(vararg sections: FeedSection) =
        PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - sections.toSet())

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun launcherIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun showHost(
        launcher: Boolean = false,
        pages: CatalogNavigation? = null,
        repository: YummyAnimeRepository = YummyAnimeRepository(api = profileNavigationApi {
            throw IOException("No remote feed expected")
        }),
    ) {
        val activity = compose.activity
        val metrics = activity.resources.displayMetrics
        val window = object : WindowInfo {
            override val isWindowFocused get() = focused
            override val containerSize = IntSize(metrics.widthPixels, metrics.heightPixels)
        }
        val original = compose.runOnUiThread { activity.intent }
        val actions = noOpActions(repository = repository)
        try {
            compose.runOnUiThread { activity.intent = if (launcher) launcherIntent() else Intent(Intent.ACTION_VIEW) }
            compose.setContent {
                open = rememberPersonalFeedOpen(state)
                val viewer = state.auth.profile
                CompositionLocalProvider(
                    LocalWindowInfo provides window,
                    LocalAppNavigationController provides remember { AppNavigationController() },
                    LocalCommunity provides remember(viewer) { CommunityContext(repository, viewer) { _, _ -> } },
                    LocalPersonalFeedOpen provides open,
                    LocalSiteMenuReturn provides menu,
                    LocalCatalogNavigation provides pages,
                    LocalUiLanguage provides ContentLanguage.English,
                ) {
                    CatalogTestSurface { PersonalFeedHost(state, actions, modal, blocked = false) }
                }
            }
            compose.waitForIdle()
        } finally {
            compose.runOnUiThread { activity.intent = original }
        }
    }
}
