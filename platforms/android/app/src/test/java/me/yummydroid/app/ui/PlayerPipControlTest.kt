package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.MainActivityPictureInPictureController
import me.yummydroid.app.PipPlayerHandle
import me.yummydroid.app.PlayerPipController
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerPipControlTest {
    @Test
    @Config(sdk = [24, 25, 26], application = ComposeTestApplication::class)
    fun pipRequiresBothOreoAndThePlatformFeature() {
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = host.get()
        val features = shadowOf(activity.packageManager)
        val pip = MainActivityPictureInPictureController(activity) { true }
        try {
            features.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, false)
            assertFalse(pip.isSupported())
            features.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
            assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O, pip.isSupported())
            pip.start()
            pip.enter(showMessage = false)
        } finally {
            pip.stop()
            host.pause().stop().destroy()
        }
    }

    @Test
    fun pipCanPauseDuringBufferingWithoutTreatingEndedMediaAsPlaying() {
        var state = Player.STATE_BUFFERING
        var requested = true
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getPlayWhenReady" -> requested
                "getPlaybackState" -> state
                else -> error(method.name)
            }
        } as Player
        val handle = object : PipPlayerHandle {
            override val isPlaying = false
            override val showPause get() = player.hasActivePlaybackIntent()
            override fun play() { requested = true }
            override fun pause() { requested = false }
        }
        PlayerPipController.registerPlayer(handle)
        try {
            assertTrue(PlayerPipController.showPause)
            assertFalse(PlayerPipController.isPlaying)
            PlayerPipController.togglePlayPause()
            assertFalse(requested)
            state = Player.STATE_READY
            assertFalse(PlayerPipController.showPause)
            PlayerPipController.togglePlayPause()
            assertTrue(PlayerPipController.showPause)
            state = Player.STATE_ENDED
            assertFalse(PlayerPipController.showPause)
            state = Player.STATE_IDLE
            assertFalse(PlayerPipController.showPause)
        } finally {
            PlayerPipController.unregisterPlayer(handle)
        }
    }

    @Test
    fun returningFromPictureInPictureNeverActivatesASecondMedia3Controller() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val view = inflateYummyPlayerView(host.get())
            host.get().setContentView(view)
            assertFalse(view.useController)
            for (pip in listOf(false, true, false, true, false)) {
                view.applyPictureInPictureControllerMode(pip)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                assertFalse(view.useController)
                assertFalse(view.isControllerFullyVisible)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }
}
