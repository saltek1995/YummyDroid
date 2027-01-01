package me.yummydroid.app.data

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Execute the production scripts in WebView on a blank document. No remote frames or media. */
@RunWith(AndroidJUnit4::class)
class PlayerPageScriptsTest {
    // Collect the script supplied to the platform, without ever loading the frame.
    private fun documentScript(quality: PreferredQuality): String = runBlocking {
        val page = ScriptPage()
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build()
        val runtime = BrowserStreamRuntime(page, client)
        withTimeout(5_000) {
            val discovery = launch {
                runtime.discover("https://alloha.example/embed/1", "https://site.example/", quality, false)
            }
            val script = page.script.await()
            discovery.cancelAndJoin()
            script
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun evaluate(body: String): JSONObject {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val finished = CountDownLatch(1)
        lateinit var web: WebView
        var result = ""
        instrumentation.runOnMainSync {
            web = WebView(instrumentation.targetContext)
            web.settings.blockNetworkLoads = true
            web.settings.javaScriptEnabled = true
            web.evaluateJavascript("""
                (function () {
                    var callbacks = [], stopped = [];
                    window.setInterval = function (cb) { return callbacks.push(cb) - 1; };
                    window.clearInterval = function (id) { stopped.push(id); };
                    $body
                })()
            """.trimIndent()) {
                result = it
                finished.countDown()
            }
        }
        try {
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            return JSONObject(result)
        } finally {
            instrumentation.runOnMainSync { web.destroy() }
        }
    }

    @Test fun changingQualityHandlesDelayedPlayerAndBothPlayerApis() {
        val script = documentScript(PreferredQuality.P720)
        for (api in listOf("{}", "{setQuality: function(value) { this.quality = value; }}")) {
            val result = evaluate("""
                $script
                callbacks.forEach(function (tick) { tick(); });
                window.player = $api;
                callbacks.forEach(function (tick) { tick(); });
                $script
                return {height: player.quality, timers: callbacks.length, stops: stopped.length};
            """)
            assertEquals(720, result.getInt("height"))
            // Discovery and quality use separate timers. Reinjection must not duplicate either.
            assertEquals(2, result.getInt("timers"))
            assertEquals(1, result.getInt("stops"))
        }
    }

    @Test fun discoveryCapturesChangingSourcesOnceAndLeavesThePageInControl() {
        val result = evaluate("""
            var payloads = [], actions = 0, fetch = window.fetch, xhr = XMLHttpRequest.prototype.open;
            window.YummyResolverBridge = {captureResponse: function (url, type, body) {
                payloads.push(JSON.parse(body));
            }};
            window.player = {
                currentSource: 'https://media.invalid/first.mp4?token=test',
                getSources: function () { return ['https://media.invalid/second.m3u8?x=1']; },
                getQualityOptions: function () { return [{height:720}]; },
                getTracks: function () { throw Error('not ready'); },
                click: function () { actions++; }, play: function () { actions++; }
            };
            ${documentScript(PreferredQuality.Auto)}
            callbacks[0]();
            callbacks[0]();
            player.captions = [{label:'Test', src:'https://media.invalid/sub.vtt'}];
            callbacks[0]();
            return {payloads: payloads, stops: stopped.length, actions: actions,
                unchanged: fetch === window.fetch && xhr === XMLHttpRequest.prototype.open};
        """)
        val payloads = result.getJSONArray("payloads")
        assertEquals(2, payloads.length())
        val sources = payloads.getJSONObject(0).getJSONArray("hlsSource")
        assertEquals("https://media.invalid/first.mp4?token=test", sources.getString(0))
        assertEquals("https://media.invalid/second.m3u8?x=1", sources.getString(1))
        assertEquals(720, sources.getJSONObject(2).getInt("height"))
        val captions = payloads.getJSONObject(1).getJSONArray("textTracks")
        assertEquals("Test", captions.getJSONObject(0).getString("label"))
        assertTrue(result.getBoolean("unchanged"))
        assertEquals(0, result.getInt("actions"))
        assertEquals(1, result.getInt("stops"))
    }
}

private class ScriptPage : PlaybackBrowserHost, PlaybackPage {
    val script = CompletableDeferred<String>()
    override val dispatcher = Dispatchers.Default.limitedParallelism(1)
    override val userAgent = "Test WebView"
    override val version = "1"
    override fun newPage() = this
    override fun load(config: PageConfig) {
        script.complete(requireNotNull(config.documentScript))
    }
    override fun cookie(url: String): String? = null
    override suspend fun setCookie(url: String, value: String) = Unit
    override fun evaluate(script: String) = Unit
    override fun close() = Unit
}
