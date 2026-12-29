package me.yummydroid.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.EXTRA_OPEN_PROFILE_NOTIFICATIONS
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class StartupViewerChooserTest {
    @get:Rule val compose = createComposeRule()

    private val setting = "Ask who’s watching when the app starts on TV"

    @Test
    fun onlyAPlainLauncherIntentCanOfferViewerSelection() {
        fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        assertTrue(launcher().isViewerLauncherIntent())
        assertTrue(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).isViewerLauncherIntent())
        assertFalse(Intent(Intent.ACTION_MAIN).isViewerLauncherIntent())
        assertFalse(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/a")).isViewerLauncherIntent())
        assertFalse(launcher().setData(Uri.parse("https://example.invalid/a")).isViewerLauncherIntent())
        assertFalse(launcher().setAction(Intent.ACTION_SEARCH).isViewerLauncherIntent())
        assertFalse(launcher().putExtra("anime_id", 15L).isViewerLauncherIntent())
        assertFalse(launcher().putExtra("video_url", "https://example.invalid/v").isViewerLauncherIntent())
        assertFalse(launcher().putExtra(EXTRA_OPEN_PROFILE_NOTIFICATIONS, true).isViewerLauncherIntent())
        assertFalse(launcher().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).isViewerLauncherIntent())
    }

    @Test
    fun waitsForRestorationAndFocusThenOffersExactlyOnce() = runBlocking {
        val model = StartupViewerModel(true)
        var reads = 0
        suspend fun update(loading: Boolean = false, focused: Boolean = true) {
            model.update(blocked = false, loading, focused) { reads++; true }
        }
        update(loading = true)
        update(focused = false)
        assertEquals(Phase.Pending, model.phase)
        assertEquals(0, reads)
        update()
        assertEquals(Phase.Showing, model.phase)
        update(focused = false)
        assertEquals(Phase.Showing, model.phase)
        model.finish()
        update()
        assertEquals(Phase.Finished, model.phase)
        assertEquals(1, reads)
    }

    @Test
    fun optOutEmptyAccountsAndAnInterveningModalCannotOpenLater() = runBlocking {
        val disabled = StartupViewerModel(false)
        disabled.update(false, false, true) { error("Disabled chooser read accounts") }
        val empty = StartupViewerModel(true)
        empty.update(false, false, true) { false }
        val interrupted = StartupViewerModel(true)
        interrupted.update(true, true, true) { error("A modal is already open") }
        for (model in listOf(disabled, empty, interrupted)) {
            model.update(false, false, true) { error("A finished startup cannot be resumed") }
            assertEquals(Phase.Finished, model.phase)
        }
    }

    @Test
    fun newIntentWhileReadingAccountsSuppressesThePendingChooser() = runBlocking {
        val model = StartupViewerModel(true)
        val reading = CompletableDeferred<Unit>()
        val stored = CompletableDeferred<Boolean>()
        val job = launch {
            model.update(false, false, true) {
                reading.complete(Unit)
                stored.await()
            }
        }
        reading.await()
        model.finish()
        stored.complete(true)
        job.join()
        assertEquals(Phase.Finished, model.phase)
    }

    @Test
    fun televisionSettingDefaultsOffAndDoesNotSaveTheCurrentAccount() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(app.askViewerOnLaunch)
        showAccounts(choosingViewer = false)
        val option = compose.onNodeWithText(setting)
        option.assertIsOff().performClick()
        option.assertIsOn()
        assertTrue(app.askViewerOnLaunch)
        assertTrue(SavedAccounts(app).profiles().isEmpty())
        option.performClick()
        option.assertIsOff()
        assertFalse(app.askViewerOnLaunch)
    }

    @Test
    @Config(qualifiers = "w412dp-h900dp-mdpi")
    fun phoneAccountManagerHasNoTvStartupSetting() {
        showAccounts(choosingViewer = false)
        compose.onNodeWithText(setting).assertDoesNotExist()
    }

    @Test
    fun currentViewerCanContinueWithoutSavingOrSwitching() {
        var dismissed = false
        showAccounts(choosingViewer = true) { dismissed = true }
        compose.onNode(hasDialogTitle("Who’s watching?")).assertExists()
        compose.onNodeWithText("Who’s watching?").assertDoesNotExist()
        compose.onNodeWithText(setting).assertDoesNotExist()
        compose.onNodeWithText("Save this account").assertDoesNotExist()
        compose.onNodeWithText("Continue as guest").assertDoesNotExist()
        compose.onNodeWithText("Current viewer").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    fun signedOutViewerCanContinueAsGuestWithoutSwitchingOrOpeningLogin() {
        var dismissals = 0
        showAccounts(choosingViewer = true, profile = null) { dismissals++ }
        compose.onNodeWithText("Continue as guest").performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    private fun showAccounts(
        choosingViewer: Boolean,
        profile: UserProfile? = UserProfile(42, "Current viewer", ""),
        onDismiss: () -> Unit = {},
    ) {
        val repository = YummyAnimeRepository()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SavedAccountsDialog(
                        repository,
                        profile,
                        onSignedIn = { error("Unexpected account switch") },
                        onAddAccount = { error("Unexpected add account") },
                        onDismiss = onDismiss,
                        choosingViewer = choosingViewer,
                    )
                }
            }
        }
    }
}
