package me.yummydroid.app.ui

import android.graphics.Color
import android.util.Base64
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class YummyFrameJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun frameStaysVisibleDuringPauseAndRebufferAndRestoresQualityAfterSeek() {
        val player = compose.runOnUiThread {
            YummyPlayer(EPISODE, 1, 0, 600, true, PreferredQuality.P720, 1f, resourceResponse = ::localResponse)
        }
        val view = compose.runOnUiThread { inflateYummyPlayerView(compose.activity) }
        try {
            compose.runOnUiThread {
                view.useController = false
                view.isFocusable = false
                view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                compose.activity.setContentView(view)
                player.attach(view)
                view.player = player
            }
            fun awaitFrame(stage: String, condition: YummyPlayer.() -> Boolean) {
                compose.waitUntil("Expected blue frame during $stage", 15_000) {
                    compose.runOnUiThread {
                        player.playerError?.let { throw it }
                        player.condition()
                    } && blueFrameVisible()
                }
            }

            awaitFrame("initial playback") { isPlaying && currentHeight == 720 }
            compose.runOnUiThread { player.pause() }
            // Wait for the iframe to acknowledge pause and resume, beyond the immediate Media3 intent.
            awaitFrame("pause") { !playWhenReady && currentPosition == 11_000L }
            val previousView = compose.runOnUiThread { player.videoView }
            val voice = VideoVariant(2, 1, "Yummy", 12, "B", "1", "$EPISODE?default_audio=48", 0, 600, 0)
            compose.runOnUiThread { player.selectAudio(voice, "48") }
            awaitFrame("paused audio change") {
                videoView === previousView && currentMediaItem?.mediaId == "video:2" &&
                    !playWhenReady && currentPosition == 11_000L && currentHeight == 720 && audioLabel == "B"
            }
            compose.runOnUiThread { player.play() }
            awaitFrame("rebuffering") {
                playWhenReady && playbackState == Player.STATE_BUFFERING && bufferedPosition == 11_000L
            }
            // Hold the fixture in buffering until the screenshot has actually been taken.
            compose.runOnUiThread {
                (player.videoView as WebView).evaluateJavascript("sendToPlayer({type:'fixture.buffered'})", null)
            }
            awaitFrame("resumed playback") { isPlaying && currentHeight == 720 }

            compose.runOnUiThread { player.seekTo(60_000L) }
            // The fixture only reaches 60.25 s after an incomplete list and an out-of-order reply.
            awaitFrame("post-seek playback") { isPlaying && currentPosition == 60_250L && currentHeight == 720 }
        } finally {
            compose.runOnUiThread {
                view.player = null
                player.release()
            }
        }
    }

    private fun blueFrameVisible(): Boolean {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return false
        try {
            return listOf(1, 3).all { x ->
                listOf(1, 3).all { y ->
                    val pixel = bitmap.getPixel(bitmap.width * x / 4, bitmap.height * y / 4)
                    Color.blue(pixel) > 200 && Color.red(pixel) < 50 && Color.green(pixel) < 50
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun localResponse(url: String): WebResourceResponse {
        // A non-null response for every request keeps even incidental resources offline.
        val html = if (url.startsWith("$EPISODE?")) {
            val video = instrumentation.context.assets.open("media/realtime-buffer/stereo-60s.mp4").use { it.readBytes() }
            FRAME.replace("FIXTURE", Base64.encodeToString(video, Base64.NO_WRAP))
        } else ""
        return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
    }

    private companion object {
        const val EPISODE = "https://yummyplayer.me/player/1/1"
        val FRAME = """
            <!doctype html>
            <style>html { background: black } video { position:fixed; inset:0; width:100%; height:100%; object-fit:cover }</style>
            <video muted autoplay playsinline loop src="data:video/mp4;base64,FIXTURE"></video>
            <script>
            const originUrl = new URLSearchParams(location.search).get('parent_origin');
            const video = document.querySelector('video');
            let paused = false, buffering = false, time = 10, height = 720, audio = 'A';
            let seekPoll = 0, corrections = 0, previousId;
            function report(id, available, position = time, actual = height) {
              parent.postMessage({type:'state', id, data:{
                ready:true, paused, buffering, time:position, duration:600, buffered:buffering ? time : time + 10,
                quality:{height:actual, available}, audio:{label:audio}
              }}, originUrl);
            }
            addEventListener('message', event => {
              if (event.source !== parent || event.origin !== originUrl) return;
              const {type, id, data} = event.data;
              switch (type) {
                case 'playback.pause': video.pause(); paused = true; time = 11; break;
                case 'playback.play': if (paused) buffering = true; paused = false; break;
                case 'fixture.buffered': video.play(); buffering = false; break;
                case 'playback.seek':
                  video.currentTime = data.to % video.duration;
                  time = data.to; seekPoll = 1; break;
                case 'source.setAudio':
                  if (data.audio !== '48' || !paused) { parent.postMessage({type:'error'}, originUrl); break; }
                  audio = 'B';
                  parent.postMessage({type:'dub', data:{studio:48, subtitles:false}}, originUrl);
                  break;
                case 'source.setQuality':
                  height = data.height;
                  if (seekPoll && (++corrections > 1 || height !== 720)) {
                    parent.postMessage({type:'error'}, originUrl);
                  }
                  break;
                case 'state.get':
                  if (!seekPoll) { report(id, [360, 720]); break; }
                  if (seekPoll === 1) {
                    report(id, [360, 720]);
                    height = 360; time += 0.125; seekPoll++;
                  } else if (!corrections) {
                    report(id, [360, 720]);
                    previousId = id;
                  } else if (seekPoll === 2) {
                    report(id, [360]);
                    // A late response with a larger list must not affect the current selection.
                    report(previousId, [360, 720, 1080], 12, 360);
                    time += 0.125; seekPoll++;
                  } else {
                    report(id, [360, 720]);
                  }
              }
            });
            const ready = () => parent.postMessage({type:'ready'}, originUrl);
            if (video.readyState >= 3 && !video.paused) ready();
            else video.addEventListener('playing', ready, {once:true});
            </script>
        """.trimIndent()
    }
}
