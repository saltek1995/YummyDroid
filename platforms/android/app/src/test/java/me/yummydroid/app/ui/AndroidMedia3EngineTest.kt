package me.yummydroid.app.ui

import android.app.Application
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class AndroidMedia3EngineTest {
    @Test
    fun androidLeavesVolumeToTheSystem() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            player.volume = 0.45f
            val engine = AndroidMedia3Engine(player)
            assertFalse(engine.state.value.canSetVolume)
            engine.refresh()
            assertFalse(engine.state.value.canSetVolume)
            engine.setVolume(0)
            assertEquals(0.45f, player.volume)
        } finally {
            player.release()
        }
    }
}
