package me.yummydroid.app

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.hasInternetConnection
import me.yummydroid.app.ui.ViewerSessionRestoreTest.SessionApplication
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SessionApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class MainInputLifecycleTest : OfflineGuestFixture() {
    @get:Rule val compose = createEmptyComposeRule()
    private val main get() = shadowOf(Looper.getMainLooper())

    @Before
    fun disconnectGuest() {
        shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java))).clearAllNetworks()
        check(!app.hasInternetConnection())
        AppSettingsStorage(app).save(defaults)
    }

    @Test
    fun touchCancelsPendingBackAndMarksOnlyTheFirstDirectionalMove() {
        val actions = mutableListOf<InputActionEvent>()
        val router = MainActivityInputRouter()
        router.setHandler { actions.add(it) }
        val back = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        assertEquals(true, router.interceptKeyEvent(back, playerActive = true))
        motion(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHSCREEN, router::recordTouchEvent)
        assertEquals(true, router.interceptKeyEvent(KeyEvent.changeAction(back, KeyEvent.ACTION_UP), playerActive = true))
        assertTrue(actions.isEmpty())
        val right = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(true, router.interceptKeyEvent(right))
        motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHSCREEN, router::recordTouchEvent)
        assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(right, 10, 1)))
        assertEquals(
            listOf(InputActionEvent(InputAction.Right, followsPointerInput = true), InputActionEvent(InputAction.Right, 1)),
            actions,
        )
        assertTrue(router.finishSystemDispatch(right, handledBySystem = false))
        assertFalse(router.finishSystemDispatch(KeyEvent.changeAction(right, KeyEvent.ACTION_UP), handledBySystem = false))
        assertFalse(router.finishSystemDispatch(back, handledBySystem = false))
        assertTrue(router.finishSystemDispatch(back, handledBySystem = true))
    }

    @Test
    fun joystickReachesAndroidOnceAndTouchOrLostFocusCancelsHeldArrows() {
        Robolectric.buildActivity(InputHost::class.java).create().use { host ->
            val activity = host.get()
            main.idleFor(200, TimeUnit.MILLISECONDS)
            motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_JOYSTICK) {
                assertTrue(activity.dispatchGenericMotionEvent(it))
            }
            assertEquals(listOf(KeyEvent.KEYCODE_DPAD_RIGHT), activity.arrows)
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
            val repeat = KeyEvent.changeTimeRepeat(down, 20, 1)
            val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
            assertTrue(activity.dispatchKeyEvent(down))
            motion(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHSCREEN) { activity.dispatchTouchEvent(it) }
            assertTrue(activity.dispatchKeyEvent(repeat))
            assertTrue(activity.dispatchKeyEvent(up))
            assertTrue(activity.dispatchKeyEvent(down))
            activity.onWindowFocusChanged(false)
            assertTrue(activity.dispatchKeyEvent(repeat))
            assertTrue(activity.dispatchKeyEvent(up))
            assertEquals(
                listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN),
                activity.arrows,
            )
        }
    }

    @Test
    fun phoneSearchWaitsForFocusAndCannotReopenAfterReplacementOrFinish() {
        Robolectric.buildActivity(InputHost::class.java, Intent(ACTION_OPEN_SEARCH)).create().use { host ->
            val activity = host.get()
            assertTrue(activity.globalSearches.isEmpty())
            activity.focus(true)
            activity.focus(false)
            activity.focus(true)
            assertEquals(listOf(false), activity.globalSearches)
            activity.focus(false)
            host.newIntent(Intent(ACTION_OPEN_SEARCH))
            host.newIntent(profileNotificationsIntent(app))
            assertTrue(activity.intent.requestsProfileNotifications())
            activity.focus(true)
            assertEquals(listOf(false), activity.globalSearches)
            activity.finish()
            host.newIntent(Intent(ACTION_OPEN_SEARCH))
            assertEquals(listOf(false), activity.globalSearches)
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "television")
    fun televisionUsesGlobalSearchAndAllowsVideoAtShortCutoutEdges() {
        Robolectric.buildActivity(InputHost::class.java).create().use { host ->
            val activity = host.get()
            activity.focus(true)
            host.newIntent(Intent(ACTION_OPEN_SEARCH))
            assertEquals(listOf(true), activity.globalSearches)
            assertEquals(
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
                activity.window.attributes.layoutInDisplayCutoutMode,
            )
        }
    }

    @Test
    fun offlineTitleIntentOpensOnceAndAnUnavailableSearchKeepsDownloads() {
        saveEpisode()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val model = guestModel(host.get())
            val id = model.uiState.value.offlineEntries.readyListOrEmpty().single().anime.id
            host.newIntent(Intent().putExtra("anime_id", id))
            frames()
            assertEquals(AppRoute.Details(id), model.uiState.value.route)
            model.navigateBack()
            frames()
            assertEquals(AppRoute.Home, model.uiState.value.route)
            assertEquals(BrowseSection.Downloads, model.uiState.value.homeSection)
            host.newIntent(Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, "  title  "))
            frames()
            val state = model.uiState.value
            assertEquals("", state.searchQuery)
            assertEquals(BrowseSection.Downloads, state.homeSection)
            assertEquals(host.get().getString(R.string.ui_offline_mode_unavailable), ShadowToast.getTextOfLatestToast())
            assertNull(state.playerNotice)
            assertNull(state.auth.profile)
        }
    }

    @Test
    fun pinnedLocalPlaybackSurvivesPauseAndRestoresTheWindowWhenUnpinned() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val activity = host.get()
            val model = guestModel(activity)
            // A missing offline episode selects the player route without starting a decoder.
            model.playVideo(episode())
            compose.waitUntil(timeoutMillis = 5_000) {
                main.idle()
                model.uiState.value.playerStream is LoadState.Error
            }
            frames()
            assertTrue(activity.isPlayerRoute)
            val player = LocalPlayer()
            PlayerPipController.registerPlayer(player)
            try {
                host.userLeaving()
                assertFalse(player.pinned)
                val config = Configuration(activity.resources.configuration)
                activity.onPictureInPictureModeChanged(true, config)
                assertTrue(player.pinned)
                host.pause()
                assertTrue(player.isPlaying)
                host.resume()
                val window = activity.window
                fun clearCutoutMode() {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    }
                }
                val fullscreen = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                frames()
                clearCutoutMode()
                activity.onPictureInPictureModeChanged(false, config)
                assertFalse(player.pinned)
                frames()
                assertEquals(fullscreen, window.attributes.layoutInDisplayCutoutMode)
                clearCutoutMode()
                activity.onConfigurationChanged(config)
                frames()
                assertEquals(fullscreen, window.attributes.layoutInDisplayCutoutMode)
                host.pause().stop()
                assertFalse(player.isPlaying)
            } finally {
                PlayerPipController.setPictureInPictureMode(false)
                PlayerPipController.unregisterPlayer(player)
            }
        }
    }

    @Test
    fun localCastPermissionDenialAllowsRetryAndOnlyResumesTheOriginalRequest() {
        // Exercise the AndroidX result contract with simulated results, independent of OS permission policy.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        Robolectric.buildActivity(MainActivity::class.java).create().start().use { host ->
            val activity = host.get()
            val resumed = mutableListOf<String>()
            activity.requestLocalCastPermission { resumed += "denied" }
            val request = assertNotNull(shadowOf(activity).lastRequestedPermission)
            assertEquals(listOf(Manifest.permission.ACCESS_LOCAL_NETWORK), request.requestedPermissions.toList())
            activity.onRequestPermissionsResult(
                request.requestCode, request.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            assertTrue(resumed.isEmpty())
            assertEquals(activity.getString(R.string.cast_local_permission_denied), ShadowToast.getTextOfLatestToast())
            // A grant in system settings makes AndroidX post the result without a second platform dialog.
            shadowOf(app).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
            activity.requestLocalCastPermission { resumed += "retry" }
            activity.requestLocalCastPermission { resumed += "duplicate" }
            main.idle()
            assertEquals(listOf("retry"), resumed)
        }
    }

    @Test
    fun onlyNotificationGrantClearsStaleGuestInboxItems() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Robolectric.buildActivity(MainActivity::class.java).create().use { host ->
            val activity = host.get()
            val request = assertNotNull(shadowOf(activity).lastRequestedPermission)
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions.toList())
            val inbox = SubscriptionNotificationStore(app)
            inbox.saveUnreadShadeItems(listOf(siteNotification(19)))
            fun answer(result: Int) {
                activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(result))
            }
            answer(PackageManager.PERMISSION_DENIED)
            assertEquals(1, inbox.unreadShadeItems().size)
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            answer(PackageManager.PERMISSION_GRANTED)
            assertTrue(inbox.unreadShadeItems().isEmpty())
        }
    }

    @Test
    fun interfaceScaleChangesAreObservedOnlyWhileTheActivityIsStarted() {
        Robolectric.buildActivity(InputHost::class.java).create().start().resume().use { host ->
            val activity = host.get()
            host.pause().stop()
            AppSettingsStorage(app).save(defaults.copy(interfaceScale = InterfaceScale.fromPercent(120)))
            main.idle()
            assertEquals(0, activity.recreations)
            host.restart().start().resume()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (activity.recreations == 0 && System.nanoTime() < deadline) {
                main.idle()
                Thread.sleep(5)
            }
            assertEquals(1, activity.recreations)
        }
    }

    private fun guestModel(activity: MainActivity): YummyDroidViewModel {
        val model = ViewModelProvider(activity)[YummyDroidViewModel::class.java]
        compose.waitUntil(timeoutMillis = 5_000) {
            // The repository returns on Android's paused looper, independently of the Compose clock.
            main.idle()
            val state = model.uiState.value
            !state.auth.loading && state.offlineEntries is LoadState.Ready
        }
        assertTrue(model.uiState.value.forcedOfflineMode)
        frames()
        return model
    }

    private fun frames() {
        main.idle()
        compose.waitForIdle()
    }

    private fun motion(action: Int, source: Int, send: (MotionEvent) -> Unit) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, 1f, 0f, 0)
        try {
            event.source = source
            send(event)
        } finally {
            event.recycle()
        }
    }

    class InputHost : MainActivityRuntime() {
        val arrows = mutableListOf<Int>()
        val globalSearches = mutableListOf<Boolean>()
        var recreations = 0
        private var focused = false

        fun focus(value: Boolean) {
            focused = value
            onWindowFocusChanged(value)
        }

        override fun hasWindowFocus() = focused
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            arrows += keyCode
            return false
        }

        override fun startSearch(
            initialQuery: String?,
            selectInitialQuery: Boolean,
            appSearchData: Bundle?,
            globalSearch: Boolean,
        ) {
            globalSearches += globalSearch
        }

        override fun recreate() {
            recreations++
        }
    }

    private class LocalPlayer : PipPlayerHandle {
        var pinned = false
        override var isPlaying = true
        override fun play() { isPlaying = true }
        override fun pause() { isPlaying = false }
        override fun setPictureInPictureMode(enabled: Boolean) { pinned = enabled }
    }
}
