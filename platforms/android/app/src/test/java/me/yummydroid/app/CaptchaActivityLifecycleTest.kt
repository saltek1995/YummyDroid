package me.yummydroid.app

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.core.view.descendants
import com.hcaptcha.sdk.HCaptchaConfig
import com.hcaptcha.sdk.HCaptchaDialogFragment
import com.hcaptcha.sdk.HCaptchaError
import com.hcaptcha.sdk.HCaptchaException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = Application::class,
    shadows = [CaptchaActivityLifecycleTest.OfflineMarkup::class],
)
@LooperMode(LooperMode.Mode.PAUSED)
class CaptchaActivityLifecycleTest {
    @Test
    fun successConsumesTheResponseAndReturnsOnlyTheToken() {
        withCaptcha { activity, dialog ->
            dialog.onSuccess("local-test-token")
            assertTrue(activity.isFinishing)

            // An unconsumed token would emit a timeout and overwrite the success result.
            val expiry = HCaptchaConfig.builder().siteKey("local-test-key").build().tokenExpiration
            shadowOf(Looper.getMainLooper()).idleFor(expiry, TimeUnit.SECONDS)
            val result = shadowOf(activity)
            assertEquals(Activity.RESULT_OK, result.resultCode)
            val data = assertNotNull(result.resultIntent)
            assertEquals("local-test-token", data.getStringExtra(HCaptchaActivity.EXTRA_CAPTCHA_TOKEN))
            assertFalse(data.hasExtra(HCaptchaActivity.EXTRA_CAPTCHA_ERROR))
        }
    }

    @Test
    fun cancelingTheDialogReportsClosureWithoutAToken() {
        withCaptcha { activity, dialog ->
            dialog.requireDialog().cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertCanceled(activity, HCaptchaError.CHALLENGE_CLOSED.message)
        }
    }

    @Test
    fun failedVerificationReturnsTheErrorWithoutAToken() {
        withCaptcha { activity, dialog ->
            dialog.onFailure(HCaptchaException(HCaptchaError.NETWORK_ERROR, "local failure"))
            assertCanceled(activity, "local failure")
        }
    }

    @Test
    fun backCancelsAndDestroyedActivityIgnoresBothLateCallbacks() {
        val (closed, dialog) = withCaptcha { activity, _ ->
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(activity.isFinishing)
        }

        val result = shadowOf(closed)
        assertEquals(Activity.RESULT_CANCELED, result.resultCode)
        assertNull(result.resultIntent)
        dialog.onSuccess("late-test-token")
        assertNull(result.resultIntent)
        dialog.onFailure(HCaptchaException(HCaptchaError.NETWORK_ERROR, "late failure"))
        assertEquals(Activity.RESULT_CANCELED, result.resultCode)
        assertNull(result.resultIntent)
    }

    private fun assertCanceled(activity: HCaptchaActivity, message: String) {
        assertTrue(activity.isFinishing)
        val result = shadowOf(activity)
        assertEquals(Activity.RESULT_CANCELED, result.resultCode)
        val data = assertNotNull(result.resultIntent)
        assertEquals(message, data.getStringExtra(HCaptchaActivity.EXTRA_CAPTCHA_ERROR))
        assertFalse(data.hasExtra(HCaptchaActivity.EXTRA_CAPTCHA_TOKEN))
    }

    private fun withCaptcha(
        block: (HCaptchaActivity, HCaptchaDialogFragment) -> Unit,
    ): Pair<HCaptchaActivity, HCaptchaDialogFragment> {
        val (activity, dialog, browser) = Robolectric.buildActivity(HCaptchaActivity::class.java).setup().use { host ->
            val screen = host.get()
            assertFalse(screen.isFinishing)
            val manager = screen.supportFragmentManager
            manager.executePendingTransactions()
            val fragment = manager.fragments.filterIsInstance<HCaptchaDialogFragment>().single()
            val root = fragment.requireView() as ViewGroup
            val web = shadowOf(root.descendants.filterIsInstance<WebView>().single())
            assertEquals(OFFLINE_PAGE, web.lastLoadDataWithBaseURL.data)
            block(screen, fragment)
            Triple(screen, fragment, web)
        }
        assertTrue(browser.wasDestroyCalled())
        return activity to dialog
    }

    // Replace the SDK document before it reaches Robolectric's in-memory WebView.
    @Implements(className = "com.hcaptcha.sdk.HCaptchaHtml", isInAndroidSdk = false)
    class OfflineMarkup {
        @Implementation
        fun getHtml() = OFFLINE_PAGE
    }

    private companion object {
        const val OFFLINE_PAGE = "<html><body></body></html>"
    }
}
