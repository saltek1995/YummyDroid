package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class YummyIdAccountTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun browserReturnChecksOnlyTheInitiatingSessionAndOnlyOnce() {
        val session = mutableLongStateOf(1L)
        var verified = 0
        lateinit var launched: () -> Unit
        compose.setContent {
            YummyIdBrowserReturn(session.longValue, { verified++ }) {
                launched = LocalYummyIdBrowserOpened.current
            }
        }
        fun backgroundAndResume() {
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
        }
        compose.runOnIdle { assertEquals(0, verified) }
        backgroundAndResume()
        compose.runOnIdle { assertEquals(0, verified); launched() }
        backgroundAndResume()
        compose.runOnIdle { assertEquals(1, verified) }
        backgroundAndResume()
        compose.runOnIdle { assertEquals(1, verified); launched(); session.longValue++ }
        compose.waitForIdle()
        backgroundAndResume()
        compose.runOnIdle { assertEquals(1, verified) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tvQrDecodesToExactPublicAddressWithoutPairingData() {
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ClassicAuditTheme { YummyIdAccountDialog {} }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("YummyID").fetchSemanticsNodes().isNotEmpty()
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText(YUMMY_ID_ACCOUNT_URL).assertIsDisplayed()
        val bitmap = compose.runOnIdle {
            val view = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val input = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(input)))
        assertEquals("https://auth.yummyid.me/account", decoded.text)
        val directory = File("build/reports/gui-audit").apply { mkdirs() }
        File(directory, "tv-profile-yummyid.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
