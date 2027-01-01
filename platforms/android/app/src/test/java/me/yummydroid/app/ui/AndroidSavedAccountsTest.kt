package me.yummydroid.app.ui

import android.app.Activity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ClientAccountRequests
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Test
import org.robolectric.annotation.Config

@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
class AndroidSavedAccountsTest : RobolectricComposeFixture() {
    private val current = UserProfile(12, "Lee", "")
    private val other = UserProfile(37, "Sam", "android.resource://android/drawable/ic_menu_gallery")
    private val events = mutableListOf<String>()

    @Test
    fun guestCanBackOutOfAddingAnAccountWithoutRestoringItsFormForANewViewer() {
        val api = profileNavigationApi { error("Offline sign-in must not contact the site") }
        val actions = noOpActions(repository = YummyAnimeRepository(api = api, isNetworkAvailable = { false }))
        val state = YummyDroidUiState(forcedOfflineMode = true)
        val visit = ClientAccountNavigation().apply { show(ClientAccountPage.Accounts) }
        setEnglishContent {
            ClientAccountDialogs(visit) { page, visible, dismiss ->
                AndroidProfilePage(page, visit, visible, state, actions, {}, dismiss)
            }
        }
        click("Sign in")
        awaitDisplayedText("Save this account")
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        compose.onNodeWithText("Sign in with a passkey").assertDoesNotExist()
        val path = compose.runOnIdle { visit.savedPath(null) }
        val restored = ClientAccountNavigation()
        assertTrue(restored.restore(path, null))
        assertEquals(ClientAccountPage.SignIn(false), restored.current)
        assertFalse(ClientAccountNavigation().restore(path, current.id))
        back()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText("Guest").assertIsDisplayed()
        back()
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun failedSwitchRetainsTheTemporaryViewerAndExplicitRetryRemembersOnlyTheOutgoingLogin() {
        val commit = CompletableDeferred<Unit>()
        val switches = mutableListOf<Pair<Long, Boolean>>()
        var active by mutableStateOf(current)
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            if (active == current) ClientSavedAccounts(
                profile = active, accounts = listOf(current.copy(nickname = "Previous Lee"), other),
                remembered = false, onAddAccount = { error("Unexpected sign-in") },
                onRemember = { error("Remembering separately could overwrite the previous sign-in") },
                onForget = { error("Unexpected removal") }, onDismiss = { events += "dismissed" },
                onSwitch = { id, keep ->
                    switches += id to keep
                    if (switches.size == 1) throw IOException("offline")
                    commit.await()
                    active = other
                    events += "switched"
                },
                errorMessage = { null },
            )
        }
        val warning = "Saving the current sign-in for Lee will replace the previous one."
        awaitDisplayedText(warning)
        click(other.nickname)
        compose.onNodeWithText(warning, substring = true).assertIsDisplayed()
        back()
        assertTrue(switches.isEmpty())
        click(other.nickname)
        click("Continue without saving")
        awaitDisplayedText("Could not switch accounts. Try again.")
        compose.onNodeWithText(current.nickname).assertIsDisplayed()
        click(other.nickname)
        click("Save and continue")
        back()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        assertTrue(events.isEmpty())
        compose.runOnIdle { commit.complete(Unit) }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(other, active)
        assertEquals(listOf(other.id to false, other.id to true), switches)
        assertEquals(listOf("switched"), events)
    }

    @Test
    fun copyAndDeletionRequireSeparateConfirmationAndReportAMissingCopy() {
        var stored = false
        val transfer = SavedAccountTransfer(
            save = { stored = true },
            clear = { stored.also { stored = false } },
            find = { error("Unexpected lookup") }, restore = { error("Unexpected restore") },
        )
        setEnglishContent { Accounts(current, transfer = transfer) }
        val save = "Transfer sign-in to another device"
        click(save)
        back()
        assertFalse(stored)
        click(save)
        click("Save copy")
        compose.onNodeWithText("Sign-in saved.", substring = true).assertIsDisplayed()
        assertTrue(stored)
        val clear = compose.onNodeWithContentDescription("Delete transfer copy")
        clear.performScrollTo().performClick()
        click("Cancel")
        assertTrue(stored)
        clear.performScrollTo().performClick()
        click("Delete")
        awaitDisplayedText("Transfer copy deleted.")
        assertFalse(stored)
        clear.performScrollTo().performClick()
        click("Delete")
        awaitDisplayedText("No transfer copy was found on this device.")
        compose.onNodeWithText(current.nickname).assertIsDisplayed()
        assertTrue(events.isEmpty())
    }

    @Test
    fun offlineLegacyLoginCanRefreshAndRetryWithoutForgettingUntilConfirmed() {
        var refreshes = 0
        var legacy by mutableStateOf(true)
        val previous = LegacyAccountLogin(
            restore = {
                events += "restore"
                throw IOException("offline")
            },
            forget = {
                legacy = false
                events += "forget"
            },
        )
        setEnglishContent {
            Accounts(null, legacy = previous.takeIf { legacy }, refresh = {
                if (++refreshes == 1) throw IOException("storage unavailable")
            })
        }
        awaitDisplayedText("Could not update saved accounts. Try again.")
        click("Refresh")
        compose.onNodeWithText("Refresh").assertDoesNotExist()
        click("Try signing in again")
        awaitDisplayedText("Could not switch accounts. Try again.")
        compose.onNodeWithText("Sign in").assertDoesNotExist()
        click("Forget previous sign-in")
        back()
        assertEquals(listOf("restore"), events)
        click("Forget previous sign-in")
        click("Forget")
        awaitDisplayedText("Guest")
        compose.onNodeWithText("Try signing in again").assertDoesNotExist()
        assertEquals(2, refreshes)
        assertEquals(listOf("restore", "forget"), events)
    }

    @Composable
    private fun Accounts(
        profile: UserProfile?, transfer: SavedAccountTransfer? = null,
        legacy: LegacyAccountLogin? = null, refresh: (suspend () -> Unit)? = null,
    ) {
        ClientSavedAccounts(
            profile = profile, accounts = listOfNotNull(profile), transfer = transfer, legacy = legacy, onRefresh = refresh,
            onAddAccount = { events += "add" }, onForget = { events += "forget $it" },
            onRemember = { events += "remember" }, onSwitch = { id, _ -> events += "switch $id" },
            onDismiss = { events += "dismissed" }, errorMessage = { null },
        )
    }

    @Test
    fun failedRecoveryHandoffKeepsTheAddressForRetryWithoutSubmittingTheForm() {
        val requests = ClientAccountRequests(profileNavigationApi { error("Unexpected submission") })
        val address = "viewer@example.invalid"
        setEnglishContent {
            ClientAccountDialog(
                AccountFormMode.Recover, requests, initialEmail = address, onDismiss = { events += "dismissed" },
                onOpenSite = { path ->
                    events += path
                    if (events.size == 1) throw IOException("browser unavailable")
                },
            )
        }
        val website = "Continue on the website"
        click(website)
        awaitDisplayedText("Could not open the site")
        compose.onNodeWithText(address).assertIsDisplayed()
        click(website)
        compose.onNodeWithText("Could not open the site").assertDoesNotExist()
        assertEquals(listOf("login/reset-password", "login/reset-password"), events)
    }

    @Test
    fun aLateActivityCancellationCannotCancelTheNextSignIn() {
        var request by mutableLongStateOf(1L)
        val results = LocalResults()
        setEnglishContent(LocalActivityResultRegistryOwner provides results) {
            CaptchaChallengeEffect(request, { error("Unexpected completion") }, { events += "cancel $request" })
        }
        compose.runOnIdle { request = 2L }
        compose.runOnIdle { results.cancel() }
        compose.runOnIdle {
            assertTrue(events.isEmpty())
            results.cancel()
        }
        compose.runOnIdle {
            assertEquals(2, results.requests.size)
            assertEquals(listOf("cancel 2"), events)
        }
    }

    private class LocalResults : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        val requests = mutableListOf<Int>()
        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
        ) {
            requests += requestCode
        }

        fun cancel() = assertTrue(dispatchResult(requests.last(), Activity.RESULT_CANCELED, null))
    }

    private fun click(label: String) {
        awaitText(label)
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun back() {
        compose.runOnIdle { pressDialogBack() }
        compose.waitForIdle()
    }
}
