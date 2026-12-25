package me.yummydroid.app.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import me.yummydroid.app.data.PlayerWebPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerWebPolicyTest {
    @Test
    @SuppressLint("SetJavaScriptEnabled")
    fun blockedAdCannotNavigateAwayOrPreventPlaybackRequest() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val navigated = AtomicBoolean()
        val episode = CountDownLatch(1)
        val redirect = CountDownLatch(1)
        lateinit var browser: WebView
        instrumentation.runOnMainSync {
            browser = WebView(instrumentation.targetContext)
            PlayerWebPolicy.configure(browser)
            browser.settings.javaScriptEnabled = true
            browser.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val blocked = PlayerWebPolicy.blockNavigation(request)
                    if (request.isForMainFrame && blocked) redirect.countDown()
                    return blocked
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    PlayerWebPolicy.blockedResponse(request.url.toString())?.let { return it }
                    when (request.url.path) {
                        "/episode.mp4" -> episode.countDown()
                        "/popup", "/redirect", "/ads/spot.mp4" -> navigated.set(true)
                    }
                    // Every request terminates locally, including unexpected ones.
                    return WebResourceResponse("text/plain", "UTF-8", "ok".byteInputStream())
                }
            }
            browser.loadDataWithBaseURL("https://player.test/", """
                <script>
                (async () => {
                  const ad = await fetch('/ads/spot.mp4');
                  if (ad.status !== 410) return;
                  window.open('/popup', '_blank');
                  await fetch('/episode.mp4?token=ads');
                  location.href = '/redirect';
                })();
                </script>
            """.trimIndent(), "text/html", "UTF-8", null)
        }
        try {
            assertTrue(episode.await(10, TimeUnit.SECONDS))
            assertTrue(redirect.await(10, TimeUnit.SECONDS))
            assertFalse(navigated.get())
        } finally {
            instrumentation.runOnMainSync { browser.destroy() }
        }
    }
}
