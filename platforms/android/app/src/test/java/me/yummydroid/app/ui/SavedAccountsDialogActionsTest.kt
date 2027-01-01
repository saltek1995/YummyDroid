package me.yummydroid.app.ui

import android.app.KeyguardManager
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.DeviceSessionStore
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.data.SessionTransferException
import me.yummydroid.app.data.SessionTransferException.Reason
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(
    sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi",
    shadows = [SavedAccountsDialogActionsTest.TransferStore::class],
)
class SavedAccountsDialogActionsTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val auth by lazy { GuiAuditSession.create(app) }
    private val events = CopyOnWriteArrayList<String>()
    private val lookup = "Find transferred sign-in"

    @After fun resetDeviceCopy() {
        TransferStore.copy = null
        TransferStore.failure = null
    }

    @Test fun offlineSwitchRetainsBothViewersAndForgettingOnlyRemovesTheConfirmedRow() {
        val viewer = UserProfile(2, "Bob", "")
        auth.saveSession("fixture", viewer)
        // The offline switch must stop before trying to open this unavailable saved credential.
        app.getSharedPreferences("yummydroid_saved_accounts", Context.MODE_PRIVATE).edit()
            .putString("account_1", """{"nickname":"Alice","avatarUrl":"","encrypted":"unavailable"}""")
            .apply()
        val vault = SavedAccounts(app)
        show(online = false)
        click("Alice")
        click("Cancel")
        assertTrue(events.isEmpty())
        click("Alice")
        click("Continue without saving")
        awaitText("You need an internet connection to sign in. Check your connection and try again.")
        assertEquals(viewer, auth.readProfile())
        assertEquals("Alice", vault.profiles().single().nickname)
        compose.onNodeWithContentDescription("Forget Alice").performScrollTo().performClick()
        click("Cancel")
        assertEquals(1, vault.profiles().size)
        compose.onNodeWithContentDescription("Forget Alice").performScrollTo().performClick()
        click("Forget")
        awaitText("Bob")
        compose.onNodeWithText("Alice").assertDoesNotExist()
        assertTrue(vault.profiles().isEmpty())
        assertEquals(viewer, auth.readProfile())
        assertTrue(events.isEmpty())
    }

    @Test fun guestMustConfirmTheSameTransferredViewerBeforeTheDialogPublishesIt() {
        secureDevice()
        TransferStore.copy = entry(42)
        show()
        click(lookup)
        click("Cancel")
        assertNull(auth.readProfile())
        assertTrue(events.isEmpty())

        click(lookup)
        awaitText(restoreMessage)
        TransferStore.copy = entry(7)
        click("Sign in")
        awaitText("The account or transfer copy changed. Try again.")
        assertNull(auth.readProfile())
        assertTrue(events.isEmpty())

        TransferStore.copy = entry(42)
        click(lookup)
        awaitText(restoreMessage)
        click("Sign in")
        // SessionTransfer posts its commit to Android's main dispatcher after releasing storage.
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            "published 42" in events
        }
        assertEquals(listOf("/profile", "dismissed", "published 42"), events.toList())
        assertEquals(42L, auth.readProfile()?.id)
        assertTrue(SavedAccounts(app).profiles().isEmpty())
    }

    @Test fun transferLookupExplainsDeviceAndServiceFailuresWithoutStartingASession() {
        shadowOf(checkNotNull(app.getSystemService(KeyguardManager::class.java))).setIsDeviceSecure(false)
        show()
        click(lookup)
        awaitText("Set a screen lock with a PIN, password or pattern to transfer sign-in.")
        secureDevice()
        click(lookup)
        awaitText("No transfer copy was found on this device.")
        for ((reason, explanation) in listOf(
            Reason.Unavailable to "Google Block Store is unavailable. Try again later.",
            Reason.ServicesMissing to "Google Play services are required to transfer sign-in on this device.",
            Reason.ServicesDisabled to "Enable Google Play services and try again.",
            Reason.ServicesOutdated to "Update Google Play services and try again.",
            Reason.Timeout to "Google Play services timed out. Try again.",
        )) {
            TransferStore.failure = reason
            click(lookup)
            awaitText(explanation)
        }
        TransferStore.failure = null
        TransferStore.copy = byteArrayOf(1)
        click(lookup)
        awaitText("This saved sign-in has expired. Sign in to the account again.")
        assertNull(TransferStore.copy)
        assertNull(auth.readProfile())
        assertTrue(events.isEmpty())
    }

    @Test fun aDialogOpenedByAGuestCannotRestoreOverANewerSignIn() {
        secureDevice()
        TransferStore.copy = entry(42)
        show()
        awaitText(lookup)
        val newerViewer = UserProfile(7, "New viewer", "")
        auth.saveSession("fixture", newerViewer)
        click(lookup)
        awaitText("Could not complete the transfer. Try again.")
        assertEquals(newerViewer, auth.readProfile())
        assertTrue(events.isEmpty())
    }

    private fun show(online: Boolean = true) {
        val repository = YummyAnimeRepository(
            authStorage = auth,
            isNetworkAvailable = { online },
            api = profileNavigationApi { request ->
                events += request.url.encodedPath
                check(request.url.encodedPath == "/profile")
                """{"id":42,"nickname":"Restored"}"""
            },
        )
        val current = auth.readProfile()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SavedAccountsDialog(
                        repository, current,
                        onSignedIn = { events += "published ${it.id}" },
                        onDismiss = { events += "dismissed" },
                        onAddAccount = { events += "add account" },
                    )
                }
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(text: String) {
        awaitText(text)
        compose.onNodeWithText(text).performScrollTo().performClick()
    }

    private val restoreMessage = "Sign in to account #42? The app will verify the sign-in with the server " +
        "and open the profile, lists and watch history."

    private fun secureDevice() {
        shadowOf(checkNotNull(app.getSystemService(KeyguardManager::class.java))).setIsDeviceSecure(true)
    }

    private fun entry(id: Long): ByteArray {
        val fixture = "fixture".encodeToByteArray()
        return ByteBuffer.allocate(Long.SIZE_BYTES + fixture.size).putLong(id).put(fixture).array()
    }

    // Only the device store is simulated. SessionTransfer checks ownership, validates
    // the profile through the offline API fixture and writes the isolated session.
    @Implements(value = DeviceSessionStore::class, isInAndroidSdk = false)
    class TransferStore {
        @Implementation suspend fun read(): ByteArray? {
            failure?.let { throw SessionTransferException(it) }
            return copy
        }

        @Implementation suspend fun delete(): Boolean {
            val present = copy != null
            copy = null
            return present
        }

        companion object {
            @Volatile var copy: ByteArray? = null
            @Volatile var failure: Reason? = null
        }
    }
}
