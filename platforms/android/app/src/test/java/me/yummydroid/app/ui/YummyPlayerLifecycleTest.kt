package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.PreferredQuality
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWebView

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = Application::class,
    shadows = [
        YummyPlayerLifecycleTest.Features::class,
        YummyPlayerLifecycleTest.Messages::class,
        YummyPlayerLifecycleTest.Browser::class,
    ],
)
@androidx.annotation.OptIn(UnstableApi::class)
class YummyPlayerLifecycleTest {
    @Test
    fun pauseAndResumeKeepTheSameFrameVisibleThroughBuffering() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val host = inflateYummyPlayerView(activity.get())
            activity.get().setContentView(host)
            withFrame(host) { player, web, browser ->
                host.player = player
                fun assertVisibleFrame() {
                    shadowOf(Looper.getMainLooper()).idle()
                    assertSame(web, player.videoView)
                    assertSame(host.overlayFrameLayout, web.parent)
                    assertTrue(web.isShown)
                    assertEquals(1f, web.alpha)
                    assertEquals(1f, host.overlayFrameLayout?.alpha)
                    assertEquals(1f, host.alpha)
                    assertEquals(0, browser.stops)
                    assertEquals(0, browser.destroys)
                }

                assertVisibleFrame()
                player.pause()
                assertFalse(player.playWhenReady)
                assertVisibleFrame()
                browser.message(web, """{"type":"state","ready":true,"paused":true,"time":12}""")
                assertEquals(Player.STATE_READY, player.playbackState)
                assertFalse(player.isPlaying)
                assertVisibleFrame()

                player.play()
                assertTrue(player.playWhenReady)
                assertVisibleFrame()
                browser.message(web, """{"type":"state","ready":true,"buffering":true,"time":12}""")
                assertEquals(Player.STATE_BUFFERING, player.playbackState)
                assertVisibleFrame()
                browser.message(web, """{"type":"state","ready":true,"paused":false,"time":13}""")
                assertTrue(player.isPlaying)
                assertEquals(13_000L, player.currentPosition)
                assertVisibleFrame()
            }
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test
    fun rendererLossDestroysTheFrameBeforeReleaseAndIgnoresLateCallbacks() = withFrame { player, web, browser ->
        val client = browser.webViewClient
        assertTrue(client.onRenderProcessGone(web, null))
        assertNull(player.videoView)
        assertNull(web.parent)
        assertEquals(0, browser.stops)
        assertEquals(1, browser.destroys)
        val failure = player.playerError
        assertEquals(PlaybackException.ERROR_CODE_UNSPECIFIED, failure?.errorCode)
        assertEquals(Player.STATE_IDLE, player.playbackState)

        assertTrue(client.onRenderProcessGone(web, null))
        browser.message(web, """{"type":"state","ready":true,"audio":"Late"}""")
        assertSame(failure, player.playerError)
        assertEquals("Studio", player.audioLabel)
        player.release()
        assertEquals(1, browser.destroys)
    }

    @Test
    fun releaseStopsAndDestroysOnlyTheCurrentFrameOnce() = withFrame { player, web, browser ->
        val client = browser.webViewClient
        val otherHost = FrameLayout(web.context)
        val other = WebView(web.context)
        otherHost.addView(other)
        try {
            browser.message(other, """{"type":"error"}""")
            assertTrue(client.onRenderProcessGone(other, null))
            assertSame(otherHost, other.parent)
            assertEquals(0, Shadow.extract<Browser>(other).destroys)
            assertSame(web, player.videoView)
            assertTrue(player.isPlaying)
        } finally {
            otherHost.removeView(other)
            other.destroy()
        }

        player.release()
        assertNull(player.videoView)
        assertNull(web.parent)
        assertTrue(client.onRenderProcessGone(web, null))
        browser.message(web, """{"type":"error"}""")
        assertNull(player.playerError)
        assertEquals(1, browser.stops)
        assertEquals(1, browser.destroys)
    }

    @Test
    @Config(shadows = [UnavailableBridge::class])
    fun failureDuringListenerRegistrationDisposesTheUnattachedBrowser() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val host = inflateYummyPlayerView(activity.get())
        activity.get().setContentView(host)
        val player = YummyPlayer("https://yummyplayer.me/player/1/1", 1, 0, 60, true, PreferredQuality.Auto, 1f)
        try {
            player.attach(host)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(player.videoView)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertEquals(1, checkNotNull(UnavailableBridge.browser).destroys)
        } finally {
            player.release()
            UnavailableBridge.browser = null
            activity.pause().stop().destroy()
        }
    }

    @Implements(value = WebViewCompat::class, isInAndroidSdk = false)
    class UnavailableBridge {
        companion object {
            var browser: Browser? = null

            @JvmStatic @Implementation
            fun addWebMessageListener(
                view: WebView, name: String, origins: Set<String>, listener: WebViewCompat.WebMessageListener,
            ) {
                browser = Shadow.extract<Browser>(view)
                throw IllegalStateException("Renderer unavailable")
            }
        }
    }

    private fun withFrame(
        host: YummyPlayerView = inflateYummyPlayerView(RuntimeEnvironment.getApplication()),
        block: (YummyPlayer, WebView, Browser) -> Unit,
    ) {
        val player = YummyPlayer("https://yummyplayer.me/player/1/1", 1, 0, 60, true, PreferredQuality.Auto, 1f)
        try {
            player.attach(host)
            val web = assertIs<WebView>(player.videoView)
            assertSame(host.overlayFrameLayout, web.parent)
            val browser = Shadow.extract<Browser>(web)
            browser.message(web, """{"type":"state","ready":true,"audio":"Studio"}""")
            assertTrue(player.isPlaying)
            block(player, web, browser)
        } finally {
            host.player = null
            player.release()
        }
    }

    @Implements(WebView::class)
    class Browser : ShadowWebView() {
        lateinit var message: (WebView, String) -> Unit
        var stops = 0
        var destroys = 0

        @Implementation fun stopLoading() { stops++ }

        @Implementation
        override fun destroy() {
            destroys++
            super.destroy()
        }
    }

    // Robolectric has no Chromium provider. Capture the listener at the AndroidX boundary.
    @Implements(value = WebViewFeature::class, isInAndroidSdk = false)
    class Features {
        companion object {
            @JvmStatic @Implementation
            fun isFeatureSupported(feature: String) = feature == WebViewFeature.WEB_MESSAGE_LISTENER
        }
    }

    @Implements(value = WebViewCompat::class, isInAndroidSdk = false)
    class Messages {
        companion object {
            @JvmStatic @Implementation
            fun addWebMessageListener(
                view: WebView, name: String, origins: Set<String>, listener: WebViewCompat.WebMessageListener,
            ) {
                assertEquals("YummyEvents", name)
                val origin = Uri.parse(origins.single())
                Shadow.extract<Browser>(view).message = { source, data ->
                    listener.onPostMessage(source, WebMessageCompat(data), origin, true, NoReply)
                }
            }
        }
    }

    private object NoReply : JavaScriptReplyProxy() {
        override fun postMessage(message: String) = error("Unexpected reply")
        override fun postMessage(arrayBuffer: ByteArray) = error("Unexpected reply")
        override fun executeJavaScript(
            script: String, callback: WebViewOutcomeReceiver<String, JavaScriptExecutionException>?,
        ) = error("Unexpected script")
    }
}
