package me.yummydroid.app.data

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Execute the production scripts in WebView on a blank document. No remote frames or media. */
@RunWith(AndroidJUnit4::class)
class PlayerPageScriptsTest {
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
        for (api in listOf("{}", "{setQuality: function(value) { this.quality = value; }}")) {
            val result = evaluate("""
                ${allohaPreferredQualityScript(720)}
                callbacks[0]();
                window.player = $api;
                callbacks[0]();
                ${allohaPreferredQualityScript(720)}
                return {height: player.quality, timers: callbacks.length, stops: stopped.length};
            """)
            assertEquals(720, result.getInt("height"))
            assertEquals(1, result.getInt("timers"))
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
            ${STREAM_PLAYER_DISCOVERY_BRIDGE_SCRIPT}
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
