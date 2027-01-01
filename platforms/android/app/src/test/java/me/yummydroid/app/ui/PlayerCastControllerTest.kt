package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.R
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w240dp-h640dp-hdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerCastControllerTest {
    @Test
    fun narrowControllerSeeksPausedReceiverOnlyWhileAvailable() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = ContextThemeWrapper(activity.get(), R.style.Theme_YummyDroid_MediaRouteDialog)
        val player = Receiver(ExoPlayer.Builder(context).build())
        val group = CastSelectionGroup("Options", emptyList())
        val binding = PlayerCastControllerBinding(
            title = "Series", subtitle = "Episode 2", hasPrevious = true, hasNext = true,
            onPrevious = { error("Previous episode") }, onNext = { error("Next episode") },
            selectionState = CastSelectionState(voice = group, source = group, quality = group),
            onSelectVoice = {}, onSelectSource = {}, onSelectQuality = {},
        )
        val controller = PlayerCastController(context, player, "TV", binding, {}, {})
        try {
            controller.show()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog()
            val position = dialog.findViewById<TextView>(R.id.cast_controller_position)
            val controls = checkControlLayout(dialog, context.resources.displayMetrics.density)
            val back = controls[1]
            val forward = controls[3]
            forward.performClick()
            assertEquals("0:24", position.text.toString())
            back.performClick()
            back.performClick()
            back.performClick()
            assertEquals(listOf(24_000L, 14_000L, 4_000L, 0L), player.seeks)
            assertFalse(player.playWhenReady)
            assertTrue(dialog.isShowing)

            controller.updateBinding(binding.copy(selectionPending = true))
            assertFalse(back.isEnabled || forward.isEnabled)
            controller.updateBinding(binding)
            assertTrue(back.isEnabled && forward.isEnabled)
            player.seekable = false
            player.notifyChange(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
            assertFalse(back.isEnabled || forward.isEnabled)
            player.seekable = true
            player.notifyChange(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
            assertTrue(forward.isEnabled)
            player.remote = false
            forward.performClick()
            player.notifyChange(Player.EVENT_DEVICE_INFO_CHANGED)
            assertFalse(back.isEnabled || forward.isEnabled)
            assertEquals(4, player.seeks.size)
        } finally {
            controller.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            player.release()
            activity.pause().stop().destroy()
        }
    }

    private fun checkControlLayout(dialog: Dialog, density: Float): List<View> {
        val controls = listOf(
            R.id.cast_controller_previous, R.id.cast_controller_seek_back, R.id.cast_controller_play_pause,
            R.id.cast_controller_seek_forward, R.id.cast_controller_next,
        ).map { dialog.findViewById<View>(it) }
        val row = controls.first().parent as ViewGroup
        controls.forEach {
            assertTrue(it.isEnabled && it.visibility == View.VISIBLE)
            assertTrue(it.width >= 48 * density)
            assertTrue(it.left >= 0 && it.right <= row.width)
        }
        controls.zipWithNext().forEach { (left, right) -> assertTrue(left.right <= right.left) }
        return controls
    }

    private class Receiver(local: Player) : ForwardingPlayer(local) {
        private val device = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        private var listener: Player.Listener? = null
        val seeks = mutableListOf<Long>()
        var remote = true
        var seekable = true
        override fun getDeviceInfo() = if (remote) device else super.getDeviceInfo()
        override fun getDuration() = 25_000L
        override fun getCurrentPosition() = seeks.lastOrNull() ?: 14_000L
        override fun isCommandAvailable(command: Int) =
            if (command == Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) seekable else super.isCommandAvailable(command)
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        override fun addListener(listener: Player.Listener) { this.listener = listener }
        override fun removeListener(listener: Player.Listener) { this.listener = null }
        fun notifyChange(event: Int) {
            listener?.onEvents(this, Player.Events(FlagSet.Builder().add(event).build()))
        }
    }
}
