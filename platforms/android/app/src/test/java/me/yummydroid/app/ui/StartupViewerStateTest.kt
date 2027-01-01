package me.yummydroid.app.ui

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.AppRoute
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.StartupViewerModel.Phase
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class StartupViewerStateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val modal = YummyDroidAppModalState()
    private val navigation = AppNavigationController()
    private val state = mutableStateOf(YummyDroidUiState())
    private val focused = mutableStateOf(true)
    private val repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected network request") })

    @Test
    fun startupBelongsToTheCurrentViewerAndYieldsToNavigationOrOfflineMode() {
        val viewer = UserProfile(42, "Current", "")
        val home = YummyDroidUiState(auth = AuthUiState(viewer, loading = true))
        val launch = home.clientStartup(blocked = false, choosing = true, focused = false)
        assertEquals(42L, launch.viewer)
        assertTrue(launch.restoring)
        assertTrue(launch.choosing)
        assertFalse(launch.focused)
        assertFalse(launch.blocked)
        assertNull(home.copy(auth = AuthUiState()).clientStartup(false).viewer)
        assertTrue(home.copy(route = AppRoute.Details(10)).clientStartup(false).blocked)
        assertTrue(home.copy(forcedOfflineMode = true).clientStartup(false).blocked)
        assertTrue(home.copy(auth = AuthUiState(error = "Unavailable")).clientStartup(false).blocked)
    }

    @Test
    fun restoredViewerIsShownOnlyAfterFocusAndCanContinueWithoutBeingSaved() {
        focused.value = false
        state.value = state.value.copy(auth = AuthUiState(loading = true))
        val model = launch()
        compose.runOnIdle {
            assertEquals(Phase.Pending, model.phase)
            state.value = state.value.copy(auth = AuthUiState(UserProfile(42, "Current viewer", "")))
        }
        compose.runOnIdle {
            assertEquals(Phase.Pending, model.phase)
            focused.value = true
        }
        awaitChoice()
        compose.onNodeWithText("Continue as guest").assertDoesNotExist()
        compose.onNodeWithText("Current viewer").performClick()
        compose.runOnIdle {
            assertEquals(Phase.Finished, model.phase)
            assertFalse(modal.loginDialogOpen)
            assertEquals(listOf(7L), SavedAccounts(compose.activity).profiles().map { it.id })
        }
    }

    @Test
    fun continuingAsGuestClosesTheChooserForTheRestOfTheVisit() {
        val model = launch()
        awaitChoice()
        compose.onNodeWithText("Continue as guest").performClick()
        compose.runOnIdle {
            assertEquals(Phase.Finished, model.phase)
            focused.value = false
        }
        compose.runOnIdle { focused.value = true }
        compose.onNodeWithText("Saved viewer").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(modal.loginDialogOpen)
            assertNull(repository.cachedProfile())
        }
    }

    @Test
    fun guestSignInReplacesTheChooserWithTheLoginDialog() {
        val model = launch()
        awaitChoice()
        compose.onNodeWithText("Sign in").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { modal.loginDialogOpen }
        compose.onNodeWithText("Saved viewer").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Phase.Finished, model.phase) }
    }

    @Test
    fun destinationIntentDuringRestorePermanentlyCancelsThePendingChooser() {
        state.value = state.value.copy(auth = AuthUiState(loading = true))
        val model = launch()
        compose.runOnIdle {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val activity = compose.activity
            instrumentation.callActivityOnNewIntent(activity, launcher(activity.intent))
            assertEquals(Phase.Pending, model.phase)
            instrumentation.callActivityOnNewIntent(activity, Intent(activity.intent).setAction(Intent.ACTION_SEARCH))
            assertEquals(Phase.Finished, model.phase)
            state.value = YummyDroidUiState()
        }
        compose.onNodeWithText("Saved viewer").assertDoesNotExist()
    }

    @Test
    fun noSavedViewersFinishesWithoutPromptingForLogin() {
        val model = launch(saved = false)
        compose.waitUntil(timeoutMillis = 5_000) { model.phase == Phase.Finished }
        compose.onNodeWithText("Continue as guest").assertDoesNotExist()
        compose.runOnIdle { assertFalse(modal.loginDialogOpen) }
    }

    @Test
    fun anotherWindowOwningFocusPreventsTheChooserFromOpeningLater() {
        val dialog = Any()
        navigation.enterDialog(dialog)
        val model = launch()
        compose.waitUntil(timeoutMillis = 5_000) { model.phase == Phase.Finished }
        compose.runOnIdle { navigation.leaveDialog(dialog) }
        compose.onNodeWithText("Saved viewer").assertDoesNotExist()
    }

    private fun launcher(original: Intent) =
        Intent(original).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)

    private fun awaitChoice() {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Saved viewer").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun launch(saved: Boolean = true): StartupViewerModel {
        val activity = compose.activity
        val original = compose.runOnUiThread {
            activity.askViewerOnLaunch = true
            // Only account display metadata is read. No test switches into this account.
            if (saved) {
                activity.getSharedPreferences("yummydroid_saved_accounts", Context.MODE_PRIVATE).edit()
                    .putString("account_7", """{"nickname":"Saved viewer","avatarUrl":"","encrypted":"fixture"}""")
                    .apply()
            }
            activity.intent
        }
        val window = object : WindowInfo {
            override val isWindowFocused get() = focused.value
            override val containerSize = IntSize(960, 540)
        }
        val actions = noOpActions(repository = repository)
        try {
            // ActivityScenario matches lifecycle events against its original launch intent.
            compose.runOnUiThread { activity.intent = launcher(original) }
            compose.setContent {
                CompositionLocalProvider(
                    LocalWindowInfo provides window,
                    LocalAppNavigationController provides navigation,
                    LocalUiLanguage provides ContentLanguage.English,
                ) {
                    YummyDroidTheme { StartupViewerChooser(state.value, actions, modal, blocked = false) }
                }
            }
            return compose.runOnIdle { ViewModelProvider(activity)[StartupViewerModel::class.java] }
        } finally {
            compose.runOnUiThread { activity.intent = original }
        }
    }
}
