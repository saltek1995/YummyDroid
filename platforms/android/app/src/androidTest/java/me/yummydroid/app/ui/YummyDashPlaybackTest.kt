package me.yummydroid.app.ui

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.ResolvedVideoStream
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class YummyDashPlaybackTest {
    @Test
    fun media3PlaysOnlyTheChosenAudioGroupFromAClearManifest() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun asset(path: String) = instrumentation.context.assets.open("media/$path").use { it.readBytes() }
        val picture = asset("dash-video.mp4")
        val split = picture.toString(Charsets.ISO_8859_1).indexOf("moof") - 4
        require(split > 0)
        val mpd = """
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2S">
              <Period start="PT0S">
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate duration="2" initialization="init.mp4" media="video.m4s"/>
                  <Representation id="v" width="640" height="360" codecs="avc1.42c01e" bandwidth="100000"/>
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4">
                  <Role schemeIdUri="urn:mpeg:dash:role:2011" value="alias:other"/>
                  <SegmentTemplate duration="2" initialization="wrong.mp4" media="wrong.m4s"/>
                  <Representation id="a" codecs="mp4a.40.2" bandwidth="128000"/>
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4">
                  <Role schemeIdUri="urn:mpeg:dash:role:2011" value="alias:chosen"/>
                  <SegmentTemplate duration="2" initialization="chosen.mp4" media="chosen.m4s"/>
                  <Representation id="b" codecs="mp4a.40.2" bandwidth="96000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val files = mapOf(
            "test.mpd" to mpd.encodeToByteArray(),
            "init.mp4" to picture.copyOfRange(0, split),
            "video.m4s" to picture.copyOfRange(split, picture.size),
            "chosen.mp4" to asset("provider-hls/init.mp4"),
            "chosen.m4s" to asset("provider-hls/segment000.m4s"),
        )
        val calls = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val name = request.url.pathSegments.last()
            calls.add(name)
            val bytes = files[name]
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (bytes == null) 404 else 200).message("fixture")
                .body((bytes ?: byteArrayOf()).toResponseBody()).build()
        }.build()
        val stream = ResolvedVideoStream("https://media.test/test.mpd", "application/dash+xml", emptyMap(),
            provider = PlaybackProvider.Yummy, providerAudioId = "alias:chosen")
        val factory = StreamHttpDataSourceFactory(client, stream)
        val finished = CountDownLatch(1)
        var failure: PlaybackException? = null
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(instrumentation.targetContext)
                .setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
            player.volume = 0f
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    failure = error
                    finished.countDown()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) finished.countDown()
                }
            })
            player.setMediaItem(MediaItem.fromUri(stream.url))
            player.prepare()
            player.play()
        }
        try {
            assertTrue("Requests: $calls", finished.await(15, TimeUnit.SECONDS))
            failure?.let { throw it }
            assertEquals(files.keys, calls.toSet())
            instrumentation.runOnMainSync {
                assertEquals(1, player.currentTracks.groups.count { it.type == C.TRACK_TYPE_AUDIO && it.isSelected })
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
            factory.close()
        }
    }
}
