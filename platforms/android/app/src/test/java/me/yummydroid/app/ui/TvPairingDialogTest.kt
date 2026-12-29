package me.yummydroid.app.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import com.google.zxing.client.android.Intents
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.TV_PAIRING_TIMEOUT_SECONDS
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class TvPairingDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val address = "192.168.1.25:42380"
    private val oldQr = "yummydroid-pair://$address/" + "a".repeat(64)
    private val qr = "$oldQr/" + "b".repeat(32)
    private val code = "482915"
    private val qrDescription = "QR code for signing in with your phone"
    private val profile = UserProfile(42, "user", "")
    private var signedIn: UserProfile? = null
    private var dismissals = 0
    private var publications = 0
    private var scanRequest = 0
    private var launchCount = 0
    private var launchUnavailable = false
    private lateinit var launchIntent: Intent
    private val registry = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                if (launchUnavailable) throw ActivityNotFoundException()
                launchCount++
                scanRequest = requestCode
                launchIntent = contract.createIntent(RuntimeEnvironment.getApplication(), input)
            }
        }
    }

    @Test
    fun signedInPhoneOpensPairingFromProfileAndClosesItWhenTheViewerChanges() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected API call") })
        val viewer = mutableStateOf<UserProfile?>(profile)
        enableCamera()
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                ProfileNavigationFixture(repository, viewer.value, ContentLanguage.English)
            }
        }
        compose.onNodeWithText("Sign in with phone").assertDoesNotExist()
        compose.onNodeWithText("Scan QR").performScrollTo().performClick()
        compose.onNodeWithText("Preparing connection…").assertExists()
        compose.runOnIdle {
            assertEquals(1, launchCount)
            assertEquals(PairingScannerActivity::class.java.name, launchIntent.component?.className)
            viewer.value = null
        }
        compose.onNodeWithText("Preparing connection…").assertDoesNotExist()
        compose.onNodeWithText("Scan QR").assertDoesNotExist()
        compose.onNodeWithText("Sign in with phone").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "television")
    fun guestTvReplacesThePairingEntryWithAccountActionsAfterSignIn() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected API call") })
        val viewer = mutableStateOf<UserProfile?>(null)
        compose.setContent { ProfileNavigationFixture(repository, viewer.value, ContentLanguage.English) }
        compose.onNodeWithText("Sign in with phone").assertExists()
        compose.onNodeWithText("Scan QR").assertDoesNotExist()
        compose.runOnIdle { viewer.value = profile }
        compose.onNodeWithText(profile.nickname).assertExists()
        compose.onNodeWithText("Sign in with phone").assertDoesNotExist()
        compose.onNodeWithText("Scan QR").assertDoesNotExist()
    }

    @Test
    fun offlineProfileDoesNotOfferPairing() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected API call") })
        compose.setContent { ProfileNavigationFixture(repository, profile, ContentLanguage.English, offline = true) }
        compose.onNodeWithText("Scan QR").assertDoesNotExist()
        compose.onNodeWithText("Sign in with phone").assertDoesNotExist()
    }

    @Test
    fun tvReplacesQrWithOneCodeAndWaitsForThePhoneWithoutOfferingActions() {
        val connected = CompletableDeferred<Unit>()
        val remote = CompletableDeferred<Unit>()
        showTv { ready, committed, onCode ->
            ready(TvPairingOffer(qr))
            connected.await()
            onCode(code)
            remote.await()
            committed(profile)
        }
        compose.onNodeWithText("Time left ", substring = true).assertExists()
        assertNoManualEntry()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithContentDescription(qrDescription).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { connected.complete(Unit) }
        compose.onNodeWithContentDescription(qrDescription).assertDoesNotExist()
        compose.onNodeWithText("482 915").assertExists()
        compose.onNodeWithText("confirm sign-in on your phone", substring = true).assertExists()
        compose.onNodeWithText("Confirm sign-in").assertDoesNotExist()
        compose.onNodeWithText("Decline").assertDoesNotExist()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.runOnIdle {
            assertNull(signedIn)
            remote.complete(Unit)
        }
        compose.runOnIdle {
            assertEquals(profile, signedIn)
            assertEquals(1, publications)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun lateCommitPublishesOnceWithoutClosingAnotherDialog() {
        lateinit var saved: (UserProfile) -> Unit
        showTv { _, onCommitted, onCode ->
            saved = onCommitted
            onCode(code)
            awaitCancellation()
        }
        compose.onNodeWithText("482 915").assertExists()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .performSemanticsAction(SemanticsActions.Dismiss)
        compose.runOnIdle {
            assertEquals(1, dismissals)
            saved(profile)
            saved(profile)
            assertEquals(profile, signedIn)
            assertEquals(1, publications)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun scannerOpensDirectlyAndOnlyFreshQrPayloadsCanStartAnExchange() {
        var connections = 0
        val saved = CompletableDeferred<Unit>()
        showPhone { target, confirm ->
            connections++
            assertEquals(qr, target)
            if (!confirm(code)) throw IOException()
            saved.await()
        }
        assertNoManualEntry()
        compose.runOnIdle {
            assertEquals(1, launchCount)
            val app = RuntimeEnvironment.getApplication()
            val activity = app.packageManager.getActivityInfo(checkNotNull(launchIntent.component), 0)
            assertEquals(PairingScannerActivity::class.java.name, activity.name)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.screenOrientation)
            assertFalse(activity.exported)
            assertFalse(launchIntent.getBooleanExtra(Intents.Scan.ORIENTATION_LOCKED, true))
            assertEquals(TV_PAIRING_TIMEOUT_SECONDS * 1000L, launchIntent.getLongExtra(Intents.Scan.TIMEOUT, 0L))
            assertEquals("QR_CODE", launchIntent.getStringExtra(Intents.Scan.FORMATS))
            assertEquals(false, launchIntent.getBooleanExtra(Intents.Scan.BARCODE_IMAGE_ENABLED, true))
            registry.activityResultRegistry.dispatchResult(scanRequest, Activity.RESULT_CANCELED, null)
        }
        compose.onNodeWithText("Scan cancelled.", substring = true).assertExists()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle {
            val expired = Intent().putExtra(Intents.Scan.TIMEOUT, true)
            registry.activityResultRegistry.dispatchResult(scanRequest, Activity.RESULT_CANCELED, expired)
        }
        compose.onNodeWithText("Connection timed out.", substring = true).assertExists()
        for (invalid in listOf(address, oldQr)) {
            compose.onNodeWithText("Retry").performClick()
            scan(invalid)
            compose.onNodeWithText("Invalid QR code.", substring = true).assertExists()
            assertNoManualEntry()
        }
        compose.runOnIdle { assertEquals(0, connections) }
        compose.onNodeWithText("Retry").performClick()
        scan(qr)
        assertNoManualEntry()
        compose.onNodeWithText("482 915").assertExists()
        compose.captureDialog("android-auth-tv-comparison")
        compose.onNodeWithText("Confirm sign-in").performClick()
        compose.onNodeWithText("Signing in on the TV or PC…").assertExists()
        compose.onNodeWithText("Signed in on the TV or PC.").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, connections)
            saved.complete(Unit)
        }
        compose.onNodeWithText("Signed in on the TV or PC.").assertExists()
    }

    @Test
    fun scannerFollowsSystemRotationWhenRestoredWithoutLockingTheCamera() {
        showPhone { _, _ -> error("Rotation must not start an exchange") }
        compose.runOnIdle {
            val saved = Bundle()
            // CaptureActivity opens the camera on resume. Only recreate its UI here.
            Robolectric.buildActivity(PairingScannerActivity::class.java, launchIntent).create().use { scanner ->
                assertEquals(Configuration.ORIENTATION_PORTRAIT, scanner.get().resources.configuration.orientation)
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, scanner.get().requestedOrientation)
                scanner.saveInstanceState(saved)
            }
            try {
                RuntimeEnvironment.setQualifiers("w800dp-h360dp-land-mdpi")
                Robolectric.buildActivity(PairingScannerActivity::class.java, launchIntent).create(saved).use { scanner ->
                    assertEquals(Configuration.ORIENTATION_LANDSCAPE, scanner.get().resources.configuration.orientation)
                    assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, scanner.get().requestedOrientation)
                }
            } finally {
                RuntimeEnvironment.setQualifiers("w360dp-h800dp-port-mdpi")
            }
            assertEquals(1, launchCount)
        }
    }

    @Test
    fun deniedCameraPermissionAndUnavailableScannerAllowRetryWithoutManualEntry() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        show(TvPairingExchange.Sender { _, confirm -> confirm(code) })
        compose.runOnIdle {
            registry.activityResultRegistry.dispatchResult(scanRequest, Activity.RESULT_CANCELED, null)
        }
        compose.onNodeWithText("Camera unavailable.", substring = true).assertExists()
        assertNoManualEntry()
        enableCamera()
        launchUnavailable = true
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Camera unavailable.", substring = true).assertExists()
        launchUnavailable = false
        compose.onNodeWithText("Retry").performClick()
        scan(qr)
        compose.onNodeWithText("482 915").assertExists()
    }

    @Test
    fun decliningRequiresAnotherScanAndANewPhoneDecision() {
        val answers = mutableListOf<Boolean>()
        val nextQr = "$oldQr/" + "c".repeat(32)
        showPhone { target, confirm ->
            assertEquals(if (answers.isEmpty()) qr else nextQr, target)
            val approved = confirm(if (answers.isEmpty()) code else "002015")
            answers.add(approved)
            if (!approved) throw IOException("rejected")
        }
        scan(qr)
        compose.onNodeWithText("482 915").assertExists()
        compose.onNodeWithText("Decline").performClick()
        compose.onNodeWithText("Sign-in cancelled.", substring = true).assertExists()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Confirm sign-in").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(false), answers) }
        scan(nextQr)
        compose.onNodeWithText("002 015").assertExists()
        compose.onNodeWithText("Confirm sign-in").performClick()
        compose.onNodeWithText("Signed in on the TV or PC.").assertExists()
        compose.runOnIdle {
            assertEquals(listOf(false, true), answers)
            assertNull(signedIn)
        }
    }

    @Test
    fun failedQrRenderingCancelsTheListenerAndOffersRetry() {
        var cancelled = false
        var attempts = 0
        showTv { ready, _, _ ->
            ready(TvPairingOffer(if (++attempts == 1) "" else qr))
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Could not display the QR code.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertNoManualEntry()
        compose.runOnIdle { assertTrue(cancelled) }
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Time left ", substring = true).assertExists()
        compose.runOnIdle { assertEquals(2, attempts) }
    }

    @Test
    fun tvWaitingForPhoneExpiresAndRemovesTheCode() {
        var cancelled = false
        showTv { _, _, onCode ->
            onCode(code)
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        compose.onNodeWithText("482 915").assertExists()
        compose.runOnIdle { ShadowSystemClock.advanceBy(Duration.ofSeconds(TV_PAIRING_TIMEOUT_SECONDS.toLong())) }
        compose.mainClock.advanceTimeBy(1_100)
        compose.onNodeWithText("Connection timed out.", substring = true).assertExists()
        compose.onNodeWithText("482 915").assertDoesNotExist()
        compose.captureDialog("android-auth-tv-expired-retry")
        compose.runOnIdle { assertTrue(cancelled) }
    }

    @Test
    fun comparisonArrivingAtTheDeadlineCannotBeApprovedAndRetryHasItsOwnTimer() {
        val connected = CompletableDeferred<Unit>()
        var runs = 0
        showPhone { _, confirm ->
            if (++runs == 1) connected.await()
            assertTrue(confirm(code))
        }
        scan(qr)
        compose.onNodeWithText("Time left ", substring = true).assertExists()
        compose.runOnIdle {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(TV_PAIRING_TIMEOUT_SECONDS.toLong()))
            connected.complete(Unit)
        }
        compose.onNodeWithText("Confirm sign-in").assertDoesNotExist()
        compose.onNodeWithText("Connection timed out.", substring = true).assertExists()
        compose.onNodeWithText("Retry").performClick()
        scan(qr)
        compose.onNodeWithText("Confirm sign-in").performClick()
        compose.onNodeWithText("Signed in on the TV or PC.").assertExists()
        compose.runOnIdle { assertEquals(2, runs) }
    }

    @Test
    fun timeoutAllowsFreshOfferAndClosingCancelsTheListener() {
        var runs = 0
        var cancelled = false
        showTv { ready, _, _ ->
            if (++runs == 1) throw SocketTimeoutException()
            ready(TvPairingOffer(qr))
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        compose.onNodeWithText("Connection timed out. Get a new code on the TV or PC.").assertExists()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Time left ", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(2, runs)
            assertEquals(1, dismissals)
            assertTrue(cancelled)
            assertNull(signedIn)
        }
    }

    @Test
    fun malformedCodesCannotBeApproved() {
        val codes = listOf("12345", "1234567", "12A456", "123 456")
        var attempt = 0
        showPhone { _, confirm ->
            confirm(codes[attempt++])
            error("Malformed code was accepted")
        }
        for (index in codes.indices) {
            if (index > 0) compose.onNodeWithText("Retry").performClick()
            scan(qr)
            compose.onNodeWithText("Confirm sign-in").assertDoesNotExist()
            compose.onNodeWithText("Invalid QR code.", substring = true).assertExists()
        }
        compose.runOnIdle { assertEquals(codes.size, attempt) }
    }

    private fun assertNoManualEntry() {
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText(address, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Connect").assertDoesNotExist()
    }

    private fun enableCamera() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
    }

    private fun scan(payload: String) {
        compose.runOnIdle {
            val data = Intent().putExtra(Intents.Scan.RESULT, payload)
            assertTrue(registry.activityResultRegistry.dispatchResult(scanRequest, Activity.RESULT_OK, data))
        }
    }

    private fun showPhone(exchange: TvPairingExchange.Sender) {
        enableCamera()
        show(exchange)
    }

    private fun showTv(exchange: TvPairingExchange.Receiver) = show(exchange)

    private fun show(exchange: TvPairingExchange) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalActivityResultRegistryOwner provides registry,
            ) {
                ClassicAuditTheme {
                    TvPairingContent(
                        onSignedIn = { profile ->
                            publications++
                            signedIn = profile
                        },
                        onDismiss = { dismissals++ },
                        exchange = exchange,
                    )
                }
            }
        }
    }
}
