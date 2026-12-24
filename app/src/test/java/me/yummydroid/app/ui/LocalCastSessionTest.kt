package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import me.yummydroid.app.R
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
    fun localMediaFollowsTheCurrentAddressAndRotatesPathsBetweenSessions() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("cast", ".mp4", context.cacheDir)
        try {
            file.writeText("abcdef")
            fun url(host: String) = URI(LocalCastMediaServer.castUrl(context, host, Uri.fromFile(file), "video/mp4"))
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
                selectionState = CastSelectionState(quality = choices, voice = choices, source = choices, speed = choices),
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
