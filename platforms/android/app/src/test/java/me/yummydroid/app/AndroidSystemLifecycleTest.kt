package me.yummydroid.app

import android.app.ActivityManager
import android.app.Application
import android.app.Instrumentation
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Rational
import androidx.activity.ComponentActivity
import coil.Coil
import coil.memory.MemoryCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.animeContentCacheDirectory
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AndroidSystemLifecycleTest {
    @Test
    fun pinnedActionsFollowPlaybackAndIgnoreStaleEpisodeCommands() = withPlayer { activity, pip, player ->
        pip.enter()
        val params = assertNotNull(activity.entry)
        assertTrue(player.pinned)
        assertFalse(params.isAutoEnterEnabled)
        assertEquals(Rational(16, 9), params.aspectRatio)
        val actions = params.actions
        assertEquals(
            listOf(R.string.player_previous, R.string.pip_pause, R.string.player_next).map { activity.getString(it) },
            actions.map { it.title.toString() },
        )
        val (previous, pause, next) = actions
        activity.dispatch(previous)
        assertEquals(1, player.episode)
        activity.assertActions(R.string.pip_pause, R.string.player_next)
        activity.dispatch(previous)
        assertEquals(1, player.episode)
        assertEquals(1, player.hiddenControls)

        activity.dispatch(pause)
        assertFalse(player.isPlaying)
        activity.assertActions(R.string.pip_play, R.string.player_next)
        assertEquals(3, player.hiddenControls)
        activity.dispatch(next)
        assertEquals(2, player.episode)
        assertEquals(4, player.hiddenControls)
        activity.assertActions(R.string.player_previous, R.string.pip_play, R.string.player_next)

        PlayerPipController.setPictureInPictureMode(false)
        pip.stop()
        val lastUpdate = activity.update
        activity.dispatch(pause)
        assertTrue(player.isPlaying)
        assertEquals(4, player.hiddenControls)
        assertSame(lastUpdate, activity.update)
    }

    @Test
    fun unsupportedDeviceReportsOnlyExplicitRequests() = withPlayer(supported = false) { activity, pip, player ->
        pip.enter(showMessage = false)
        assertEquals(0, ShadowToast.shownToastCount())
        pip.enter()
        assertEquals(activity.getString(R.string.pip_not_supported_device), ShadowToast.getTextOfLatestToast())
        assertNull(activity.entry)
        assertNull(activity.update)
        assertFalse(player.pinned)
    }

    @Test
    fun rejectedAndFailedEntryRestoreNormalPlaybackAndAllowRetry() = withPlayer { activity, pip, player ->
        activity.onEntry = { false }
        pip.enter()
        assertFalse(player.pinned)
        assertEquals(activity.getString(R.string.pip_rejected), ShadowToast.getTextOfLatestToast())

        activity.onEntry = { error("Activity is no longer resumed") }
        pip.enter()
        assertFalse(player.pinned)
        assertTrue(player.isPlaying)
        assertEquals(activity.getString(R.string.pip_open_failed), ShadowToast.getTextOfLatestToast())

        activity.onEntry = { true }
        pip.enter()
        assertTrue(player.pinned)
        assertEquals(2, ShadowToast.shownToastCount())
    }

    @Test
    fun failedParameterUpdateDoesNotDetachTheReplacementPlayer() = withPlayer { activity, pip, player ->
        pip.enter()
        activity.rejectUpdates = true
        val replacement = LocalVideo()
        try {
            PlayerPipController.registerPlayer(replacement)
            PlayerPipController.unregisterPlayer(player)
            assertTrue(replacement.pinned)
            activity.rejectUpdates = false
            PlayerPipController.hideAppControls()
            PlayerPipController.togglePlayPause()
            assertEquals(0, player.hiddenControls)
            assertEquals(3, replacement.hiddenControls)
            assertFalse(replacement.isPlaying)
            activity.assertActions(R.string.pip_play)
        } finally {
            PlayerPipController.unregisterPlayer(replacement)
        }
    }

    @Test
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun lowRamImageCacheClearsWithoutDiscardingManagedTextOrPendingDownloads() {
        // Attach the app to Robolectric's storage without starting the notification scheduler.
        val app = Instrumentation.newApplication(
            YummyDroidApplication::class.java, RuntimeEnvironment.getApplication().baseContext,
        ) as YummyDroidApplication
        val manager = shadowOf(checkNotNull(app.getSystemService(ActivityManager::class.java)))
        manager.setMemoryClass(200)
        manager.setIsLowRamDevice(true)
        val task = DownloadTaskRequest(12, 42, "Anime", "Episode").createTask(1)
        DownloadQueueStorage(app, null).write(listOf(task.copy(state = DownloadTaskState.Paused)))
        val loader = app.newImageLoader()
        Coil.setImageLoader(loader)
        try {
            val memory = assertNotNull(loader.memoryCache)
            val disk = assertNotNull(loader.diskCache)
            assertEquals(30 * 1024 * 1024, memory.maxSize)
            assertEquals(256L * 1024 * 1024, disk.maxSize)
            assertEquals(app.cacheDir.resolve("image_cache").canonicalFile, disk.directory.toFile().canonicalFile)
            assertTrue(loader.components.interceptors.any { it is ImageRetryInterceptor })

            val key = MemoryCache.Key("poster")
            memory[key] = MemoryCache.Value(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888))
            val editor = assertNotNull(disk.openEditor("poster"))
            editor.data.toFile().writeText("cached poster")
            editor.commit()
            assertNotNull(memory[key])
            assertTrue(disk.size > 0)
            val text = app.animeContentCacheDirectory().apply { mkdirs() }.resolve("description")
            text.writeText("offline")
            val scratch = app.cacheDir.resolve("partial")
            scratch.writeText("temporary")

            app.clearRuntimeCacheDirectories()

            assertNull(memory[key])
            assertNull(disk.openSnapshot("poster"))
            assertFalse(scratch.exists())
            assertEquals("offline", text.readText())
            assertEquals(setOf(42L), app.unfinishedVideoIds(12L))
        } finally {
            Coil.reset()
            loader.shutdown()
        }
    }

    private fun withPlayer(
        supported: Boolean = true,
        test: (PipActivity, MainActivityPictureInPictureController, Episodes) -> Unit,
    ) {
        val host = Robolectric.buildActivity(PipActivity::class.java).setup()
        val activity = host.get()
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, supported)
        val player = Episodes()
        val pip = MainActivityPictureInPictureController(activity) { true }
        try {
            PlayerPipController.registerPlayer(player)
            pip.start()
            test(activity, pip, player)
        } finally {
            pip.stop()
            PlayerPipController.setPictureInPictureMode(false)
            PlayerPipController.unregisterPlayer(player)
            host.pause().stop().destroy()
        }
    }

    class PipActivity : ComponentActivity() {
        var entry: PictureInPictureParams? = null
        var update: PictureInPictureParams? = null
        var rejectUpdates = false
        var onEntry: () -> Boolean = { true }

        override fun enterPictureInPictureMode(params: PictureInPictureParams): Boolean {
            entry = params
            return onEntry()
        }

        override fun setPictureInPictureParams(params: PictureInPictureParams) {
            check(!rejectUpdates)
            update = params
        }

        fun dispatch(action: RemoteAction) {
            val intent = shadowOf(action.actionIntent).savedIntent
            assertEquals(ComponentName(this, PipActionReceiver::class.java), intent.component)
            PipActionReceiver().onReceive(this, intent)
        }

        fun assertActions(vararg expected: Int) {
            assertEquals(expected.map { getString(it) }, assertNotNull(update).actions.map { it.title.toString() })
        }
    }

    private open class LocalVideo : PipPlayerHandle {
        override var isPlaying = true
        var pinned = false
        var hiddenControls = 0
        override fun play() { isPlaying = true }
        override fun pause() { isPlaying = false }
        override fun hideAppControls() { hiddenControls++ }
        override fun setPictureInPictureMode(enabled: Boolean) { pinned = enabled }
    }

    private class Episodes : LocalVideo() {
        var episode = 2
        override val canPlayPreviousEpisode get() = episode > 1
        override val canPlayNextEpisode get() = episode < 3
        override fun playPreviousEpisode() { episode-- }
        override fun playNextEpisode() { episode++ }
    }
}
