package me.yummydroid.app.ui

import androidx.activity.ComponentDialog
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class SavedAccountsDialogTest {
    @get:Rule val compose = createComposeRule()
    private val context = isolatedAuthContext("saved_accounts_dialog")
    private val auth = AuthStorage(context)
    private val vault = SavedAccounts(context)
    private val alice = UserProfile(1, "Alice", "")
    private val bob = UserProfile(2, "Bob", "")
    private val openedLogin = CopyOnWriteArrayList<List<Long>>()
    private val published = CopyOnWriteArrayList<UserProfile>()
    private val dismissals = AtomicInteger()

    @Before
    @After
    fun clearFixture() {
        auth.clear()
        vault.profiles().forEach { vault.forget(it.id) }
    }

    @Test
    fun guestCanSignInWithoutSavingAnything() {
        show()
        click("Sign in")
        compose.waitUntil(5_000) { openedLogin.isNotEmpty() }
        assertTrue(openedLogin.single().isEmpty())
        assertTrue(published.isEmpty())
    }

    @Test
    fun addingAnAccountOffersCancelSkipAndExplicitSaving() {
        auth.saveSession("bob-fixture", bob)
        show()
        click("Add account")
        click("Cancel")
        assertTrue(openedLogin.isEmpty())
        click("Add account")
        click("Continue without saving")
        compose.waitUntil(5_000) { openedLogin.size == 1 }
        assertTrue(openedLogin.single().isEmpty())
        click("Add account")
        click("Save and continue")
        compose.waitUntil(5_000) { openedLogin.size == 2 }
        assertEquals(listOf(bob.id), openedLogin.last())
        assertEquals(bob, auth.readProfile())
    }

    @Test
    fun forgettingCurrentAccountRequiresConfirmationAndKeepsTheSession() {
        auth.saveSession("alice-fixture", alice)
        show()
        click("Save this account")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Forget Alice").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Forget Alice").performScrollTo().performClick()
        click("Cancel")
        assertEquals(listOf(alice), vault.profiles())
        compose.onNodeWithContentDescription("Forget Alice").performScrollTo().performClick()
        click("Forget")
        awaitText("Save this account")
        assertTrue(vault.profiles().isEmpty())
        assertEquals("alice-fixture", auth.readToken())
    }

    @Test
    fun confirmedSwitchIgnoresBackUntilItPublishesTheValidatedViewer() {
        auth.saveSession("alice-fixture", alice)
        assertTrue(vault.rememberCurrent(alice.id))
        auth.saveSession("bob-fixture", bob)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        show {
            started.countDown()
            check(release.await(15, TimeUnit.SECONDS))
            200 to """{"response":{"id":1,"nickname":"Alice"}}"""
        }
        click("Alice")
        click("Cancel")
        assertEquals(1L, started.count)
        click("Alice")
        compose.onNode(hasDialogTitle("Switch to Alice?")).assertExists()
        val root = compose.onNodeWithText("Continue without saving").fetchSemanticsNode().root as ViewRootForTest
        try {
            click("Continue without saving")
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(bob, auth.readProfile())
            compose.runOnIdle {
                val dialog = root.view.findViewTreeOnBackPressedDispatcherOwner() as ComponentDialog
                dialog.onBackPressedDispatcher.onBackPressed()
                assertTrue(dialog.isShowing)
            }
            assertEquals(0, dismissals.get())
            assertTrue(published.isEmpty())
        } finally {
            release.countDown()
        }
        compose.waitUntil(5_000) { published.isNotEmpty() }
        assertEquals(1, dismissals.get())
        assertEquals(listOf(alice), published.toList())
        assertEquals(alice, auth.readProfile())
        assertEquals(listOf(alice), vault.profiles())
    }

    @Test
    fun rejectedSavedViewerLeavesGuestSignedOutAndOffersFreshSignIn() {
        auth.saveSession("alice-fixture", alice)
        assertTrue(vault.rememberCurrent(alice.id))
        auth.clear()
        show { 401 to """{"error":"expired"}""" }
        click("Alice")
        click("Switch")
        awaitText("This saved sign-in has expired. Sign in to the account again.")
        assertTrue(published.isEmpty())
        assertTrue(vault.profiles().isEmpty())
        click("Sign in")
        compose.waitUntil(5_000) { openedLogin.size == 1 }
    }

    private fun show(respond: () -> Pair<Int, String> = { error("Unexpected request") }) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.encodedPath == "/profile")
            check(request.header("Authorization") == "Bearer alice-fixture")
            val (code, body) = respond()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        val current = auth.readProfile()
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SavedAccountsDialog(
                        repository = repository,
                        profile = current,
                        onSignedIn = { published.add(it) },
                        onAddAccount = { openedLogin.add(vault.profiles().map { it.id }) },
                        onDismiss = { dismissals.incrementAndGet() },
                    )
                }
            }
        }
    }

    private fun click(label: String) {
        awaitText(label)
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun awaitText(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
}
