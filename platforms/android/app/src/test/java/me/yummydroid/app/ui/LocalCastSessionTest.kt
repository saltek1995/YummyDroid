package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.CastEpisode
import me.yummydroid.app.YummyCastPlaybackPayload
import me.yummydroid.app.data.ResolvedVideoStream
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LocalCastSessionTest {
    @Test
    fun castConverterRejectsRestrictedItemsBeforeBuildingReceiverData() {
        val payload = YummyCastPlaybackPayload(
            animeTitle = "Series", video = CastEpisode(1, 2, "Direct", "Voice", "1", emptyList()),
        )
        val converter = LocalCastMediaItemConverter(RuntimeEnvironment.getApplication(), payload)
        val stream = ResolvedVideoStream("https://cdn.example/episode.mp4", "video/mp4", mapOf("Cookie" to "private"))
        val item = stream.toMediaItem().buildUpon().setTag(Any()).build()
        assertTrue(item.requiresLocalPlayback())
        val failure = assertFailsWith<IllegalArgumentException> { converter.toMediaQueueItem(item) }
        assertFalse(failure.message.orEmpty().contains("private"))
        val direct = stream.copy(headers = mapOf("User-Agent" to "sender-only")).toMediaItem()
        assertFalse(direct.requiresLocalPlayback())
        val media = checkNotNull(converter.toMediaQueueItem(direct).media)
        assertEquals(stream.url, media.contentUrl)
        assertFalse(media.customData.toString().contains("sender-only"))
    }

    @Test
    fun localMediaFollowsTheCurrentAddressAndRotatesPathsBetweenSessions() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("cast", ".mp4", context.cacheDir)
        try {
            file.writeText("abcdef")
            fun url(host: String) = URI(LocalCastMediaServer.publish(context, host, Uri.fromFile(file), "video/mp4").url)
            val first = url("192.0.2.1")
            val local = url("127.0.0.1")
            assertEquals(first.path, local.path)
            assertEquals("127.0.0.1", local.host)
            val request = Request.Builder().url(local.toString()).header("Range", "bytes=1-3").build()
            OkHttpClient().newCall(request).execute().use { response ->
                assertEquals(206, response.code)
                assertEquals("bcd", response.body.string())
            }
            LocalCastMediaServer.endSession()
            assertNotEquals(first.path, url("127.0.0.1").path)
        } finally {
            LocalCastMediaServer.endSession()
            file.delete()
        }
    }

    @Test
    fun receiverSubnetWinsOverDefaultNetworkAndLoopback() {
        fun ip(value: String) = InetAddress.getByName(value) as Inet4Address
        val addresses = listOf(
            CastLanAddress(ip("127.0.0.1"), 8, true),
            CastLanAddress(ip("192.168.10.2"), 24, true),
            CastLanAddress(ip("10.20.30.8"), 23, false),
        )
        assertEquals("10.20.30.8", selectCastLanAddress(addresses, ip("10.20.31.10")))
        assertEquals("192.168.10.2", selectCastLanAddress(addresses, null))
        assertEquals(null, selectCastLanAddress(addresses.take(1), null))
    }

    @Test
    fun castLocalMediaRoundTripAndReceiverHttpRequests() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("cast", ".ts", context.cacheDir)
        val client = OkHttpClient()
        try {
            file.writeText("abcdefgh")
            val payload = YummyCastPlaybackPayload(
                animeTitle = "Series", video = CastEpisode(1, 2, "Local", "Voice", "1", emptyList()),
            )
            val converter = LocalCastMediaItemConverter(context, payload) { "127.0.0.1" }
            val item = MediaItem.Builder().setUri(Uri.fromFile(file)).setMediaId("video:1").build()
            val queue = converter.toMediaQueueItem(item)
            val info = checkNotNull(queue.media)
            val url = checkNotNull(info.contentUrl)
            assertEquals(url, info.contentId)
            assertTrue(url.startsWith("http://127.0.0.1:"))
            assertEquals("video/mp2t", info.contentType)
            assertTrue(!info.customData.toString().contains(file.name))
            val restored = converter.toMediaItem(queue)
            assertEquals(item.localConfiguration?.uri, restored.localConfiguration?.uri)
            assertEquals(item.mediaId, restored.mediaId)
            fun request(method: String, range: String? = null, path: String = url): okhttp3.Response {
                val request = Request.Builder().url(path).method(method, null)
                    .header("Origin", "https://receiver.example")
                if (range != null) request.header("Range", range)
                return client.newCall(request.build()).execute().also {
                    assertEquals("*", it.header("Access-Control-Allow-Origin"))
                }
            }
            request("OPTIONS").use {
                assertEquals(204, it.code)
                assertTrue("Range" in it.header("Access-Control-Allow-Headers").orEmpty())
                assertEquals("true", it.header("Access-Control-Allow-Private-Network"))
            }
            request("HEAD").use {
                assertEquals(200, it.code)
                assertEquals("8", it.header("Content-Length"))
                assertEquals("", it.body.string())
            }
            request("GET").use {
                assertEquals(info.contentType, it.header("Content-Type"))
                assertEquals("abcdefgh", it.body.string())
            }
            request("GET", "bytes=-3").use {
                assertEquals(206, it.code)
                assertEquals("bytes 5-7/8", it.header("Content-Range"))
                assertEquals("fgh", it.body.string())
            }
            request("GET", "bytes=3-").use { assertEquals("defgh", it.body.string()) }
            request("GET", "bytes=8-").use {
                assertEquals(416, it.code)
                assertEquals("bytes */8", it.header("Content-Range"))
            }
            request("GET", path = "$url/extra").use { assertEquals(404, it.code) }
        } finally {
            LocalCastMediaServer.endSession()
            file.delete()
        }
    }

    @Test
    @Config(qualifiers = "w240dp-h640dp-hdpi")
    fun openControllerUsesTheLatestEpisodeAndCallbacks() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = ContextThemeWrapper(activity.get(), R.style.Theme_YummyDroid_MediaRouteDialog)
        val player = ExoPlayer.Builder(context).build()
        val group = CastSelectionGroup("Options", emptyList())
        var selected = 0
        val first = PlayerCastControllerBinding(
            title = "Series", subtitle = "Episode 1", hasPrevious = false, hasNext = true,
            onPrevious = {}, onNext = { selected = 2 },
            selectionState = CastSelectionState(voice = group, source = group, quality = group),
            onSelectVoice = {}, onSelectSource = {}, onSelectQuality = {},
        )
        val controller = PlayerCastController(context, player, "TV", first, {}, {})
        try {
            controller.show()
            val dialog = ShadowDialog.getLatestDialog()
            val quality = dialog.findViewById<TextView>(R.id.cast_controller_quality)
            assertEquals(View.GONE, quality.visibility)
            val options = listOf(CastSelectionOption("a", "480p"), CastSelectionOption("b", "720p"))
            val choices = CastSelectionGroup("Quality", options, "b")
            controller.updateBinding(first.copy(
                subtitle = "Episode 2", hasPrevious = true, onNext = { selected = 3 },
                selectionState = CastSelectionState(
                    quality = choices, voice = choices, source = choices, speed = choices, episodes = choices,
                ),
            ))
            shadowOf(Looper.getMainLooper()).idle()
            val row = dialog.findViewById<ViewGroup>(R.id.cast_controller_selectors)
            assertTrue(row.width > 0)
            for (index in 0 until row.childCount) {
                val control = row.getChildAt(index)
                assertEquals(control.layoutParams.width, control.width)
                assertTrue(control.left >= 0 && control.right <= row.width)
            }
            assertEquals(View.VISIBLE, quality.visibility)
            assertEquals("720p", quality.text.toString())
            assertTrue(dialog.findViewById<View>(R.id.cast_controller_episodes).performClick())
            assertEquals("Episode 2", dialog.findViewById<TextView>(R.id.cast_controller_subtitle).text.toString())
            assertTrue(dialog.findViewById<View>(R.id.cast_controller_previous).isEnabled)
            dialog.findViewById<View>(R.id.cast_controller_next).performClick()
            assertEquals(3, selected)
        } finally {
            controller.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            player.release()
            activity.pause().stop().destroy()
        }
    }
}
