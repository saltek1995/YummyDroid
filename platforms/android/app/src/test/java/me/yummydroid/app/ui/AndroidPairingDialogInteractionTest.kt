package me.yummydroid.app.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.core.app.ActivityOptionsCompat
import com.google.zxing.client.android.Intents
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.LocalNetworks
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowViewRootImpl

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w420dp-h800dp-mdpi")
class AndroidPairingDialogInteractionTest : RobolectricComposeFixture() {
    private val app get() = RuntimeEnvironment.getApplication()
    private val qr = "yummydroid-pair://192.168.10.8:4567/" + "a".repeat(64) + "/" + "b".repeat(32)
    private val events = mutableListOf<String>()
    private val scanner = Scanner()

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi", shadows = [LocalNetworks::class])
    fun guestCanRetryWithTheRemoteAndGoBackWhenNoLocalNetworkIsAvailable() {
        val networks = Shadow.extract<LocalNetworks>(app.getSystemService(ConnectivityManager::class.java))
        val cellular = networks.add(TRANSPORT_CELLULAR)
        val auth = AuthStorage(app)
        val repository = offlineRepository(auth)
        show { dismiss -> TvPairingDialog(repository, null, { error("Offline sign-in") }, dismiss) }

        awaitText("Retry")
        message("Could not connect.")
        press("Retry", Key.DirectionCenter)
        awaitText("Retry")
        message("Could not connect.")
        assertEquals(listOf(cellular, cellular), networks.checked)
        press("Retry", Key.Back)
        compose.onNodeWithText("Retry").assertDoesNotExist()
        assertEquals(listOf("closed"), events)
        assertNull(auth.readProfile())
    }

    @Test
    @Config(shadows = [LocalNetworks::class])
    fun cameraFailuresAllowAnotherScanAndAnOfflinePhoneCanCancelAfterScanning() {
        val repository = offlineRepository(AuthStorage(app))
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        show { dismiss -> TvPairingDialog(repository, 42L, { error("Phone changed viewer") }, dismiss) }
        message("Camera unavailable.")
        assertEquals(0, scanner.launches)

        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        scanner.unavailable = true
        press("Retry", Key.Enter)
        message("Camera unavailable.")
        assertEquals(1, scanner.launches)

        scanner.unavailable = false
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        press("Retry", Key.Enter)
        compose.runOnIdle {
            scanner.result(Activity.RESULT_CANCELED, Intent().putExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, true))
        }
        message("Camera unavailable.")
        press("Retry", Key.Enter)
        scan(qr)
        awaitText("Retry")
        message("Could not connect.")
        compose.onNodeWithText("Confirm sign-in").assertDoesNotExist()
        press("Retry", Key.DirectionLeft)
        press("Cancel", Key.Enter)
        compose.onNodeWithText("Retry").assertDoesNotExist()
        assertEquals(3, scanner.launches)
        assertEquals(listOf("closed"), events)
    }

    @Test
    fun expiredComparisonAndEscapeBothStopThePhoneWithoutApprovingEitherCode() {
        var attempts = 0
        showPhone { _, confirm ->
            val attempt = ++attempts
            if (attempt == 1) throw SecurityException("private diagnostic")
            try {
                if (confirm(if (attempt == 2) "012345" else "543210")) events += "approved"
            } finally {
                events += "stopped $attempt"
            }
        }
        scan(qr)
        message("Allow YummyDroid to access your local network")
        compose.onNodeWithText("private diagnostic", substring = true).assertDoesNotExist()
        press("Retry", Key.Enter)
        scan(qr)
        compose.onNodeWithText("012 345").assertExists()
        compose.runOnIdle { ShadowSystemClock.advanceBy(Duration.ofMillis(PAIRING_LIMIT_MS)) }
        compose.mainClock.advanceTimeBy(1_100)
        message("Connection timed out.")
        compose.onNodeWithText("012 345").assertDoesNotExist()
        compose.onNodeWithText("Confirm sign-in").assertDoesNotExist()
        assertEquals(listOf("stopped 2"), events)

        press("Retry", Key.Enter)
        scan(qr)
        compose.onNodeWithText("543 210").assertExists()
        press("Decline", Key.Escape)
        compose.onNodeWithText("543 210").assertDoesNotExist()
        assertEquals(listOf("closed", "stopped 2", "stopped 3"), events.sorted())
    }

    @Test
    fun accountQrOpensThePublicAccountPageAndClosesWithoutPairing() {
        showPhone { _, _ -> error("An account QR must not start pairing") }
        scan(YUMMY_ID_ACCOUNT_URL)
        compose.onNodeWithText("Preparing connection…").assertDoesNotExist()
        assertEquals(listOf("browser", "closed"), events)
        val intent = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(YUMMY_ID_ACCOUNT_URL, intent.dataString)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun offlineRepository(auth: AuthStorage) = YummyAnimeRepository(
        api = profileNavigationApi { error("Pairing without a LAN must not query the profile") },
        authStorage = auth,
    )

    private fun message(prefix: String) = compose.onNodeWithText(prefix, substring = true).assertExists()

    private fun press(label: String, key: Key) {
        compose.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
    }

    private fun scan(payload: String) {
        compose.runOnIdle { scanner.result(Activity.RESULT_OK, Intent().putExtra(Intents.Scan.RESULT, payload)) }
    }

    private fun showPhone(exchange: TvPairingExchange.Sender) {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        show { dismiss -> TvPairingContent(exchange, { error("Phone changed viewer") }, dismiss) }
    }

    private fun show(content: @Composable (dismiss: () -> Unit) -> Unit) {
        val visible = mutableStateOf(true)
        setEnglishContent(
            LocalActivityResultRegistryOwner provides scanner,
            LocalYummyIdBrowserOpened provides { events += "browser" },
        ) {
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalClientInput provides rememberClientInput()) {
                if (mode.inputMode == InputMode.Keyboard && visible.value) content {
                    events += "closed"
                    visible.value = false
                }
            }
        }
        compose.runOnIdle {
            val decor = checkNotNull(frontDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    private class Scanner : ActivityResultRegistryOwner {
        var unavailable = false
        var launches = 0
        private var request = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                launches++
                if (unavailable) throw ActivityNotFoundException()
                request = requestCode
            }
        }

        fun result(code: Int, intent: Intent) {
            assertTrue(activityResultRegistry.dispatchResult(request, code, intent))
        }
    }
}
