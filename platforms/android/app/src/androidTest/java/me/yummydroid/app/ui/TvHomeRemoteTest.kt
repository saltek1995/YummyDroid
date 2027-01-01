package me.yummydroid.app.ui

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadQueueSnapshot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.LoadState
import me.yummydroid.app.MainActivityInputRouter
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.localizedConfigurationContext
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TvHomeRemoteTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val router = MainActivityInputRouter()
    private val settings = AppSettings(interfaceMode = InterfaceMode.Television)
    private var exits = 0

    @Test
    fun offlineGuestReturnsFromSettingsToTheDownloadsRetryAction() {
        var retries = 0
        showDownloads(onRetry = { retries++ })
        val strings = compose.activity.localizedConfigurationContext(settings.uiLanguage)
        val retry = compose.onNodeWithText(strings.getString(R.string.ux_retry_network))
        val gear = compose.onNodeWithContentDescription(strings.getString(R.string.ui_settings))
        val language = compose.onNodeWithText(strings.getString(R.string.language_interface))
        compose.onNodeWithContentDescription(strings.getString(R.string.preview_catalog)).assertDoesNotExist()
        compose.onNodeWithContentDescription(strings.getString(R.string.ui_downloads)).assertDoesNotExist()
        retry.assertIsDisplayed().assertIsFocused()

        press(KeyEvent.KEYCODE_DPAD_UP)
        gear.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(strings.getString(R.string.ui_available_offline)).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        gear.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        language.assertIsDisplayed()
        compose.onNode(isFocused()).assertIsDisplayed()

        press(KeyEvent.KEYCODE_BACK)
        language.assertDoesNotExist()
        retry.assertIsDisplayed().assertIsFocused()
        assertEquals(0, exits)
        assertEquals(0, retries)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals(1, retries)
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, exits)
    }

    @Test
    fun backFromScrolledQueueFocusesTheFirstDownloadBeforeExiting() {
        val tasks = (1L..40L).map { id ->
            DownloadTaskUi(
                id = id, animeId = id, videoId = id, title = "Task $id", episodeTitle = "Episode 1",
                state = DownloadTaskState.Paused, createdAtMs = 0L, updatedAtMs = 0L,
            )
        }
        showDownloads(tasks)
        val first = compose.onNodeWithText(tasks.first().title)
        first.assertIsDisplayed().assertIsFocused()
        // The number of rows and columns varies with the TV's viewport.
        for (row in tasks.indices) {
            if (!first.isDisplayed()) break
            press(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        first.assertIsNotDisplayed()
        compose.onNode(isFocused()).assertIsDisplayed()

        press(KeyEvent.KEYCODE_BACK)
        first.assertIsDisplayed().assertIsFocused()
        assertEquals(0, exits)
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, exits)
    }

    private fun showDownloads(tasks: List<DownloadTaskUi> = emptyList(), onRetry: () -> Unit = {}) {
        val state = YummyDroidUiState(
            settings = settings, forcedOfflineMode = true, homeSection = BrowseSection.Downloads,
            offlineEntries = LoadState.Ready(emptyList()), downloadQueue = DownloadQueueSnapshot(tasks = tasks),
        )
        val actions = noOpActions(register = router::setHandler, refresh = onRetry, exit = { exits++ })
        compose.setContent {
            CompositionLocalProvider(LocalUiLanguage provides settings.uiLanguage) {
                YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) }
            }
        }
    }

    private fun press(code: Int) {
        compose.runOnIdle { router.dispatchTvKey(compose.activity.window, code) }
        compose.waitForIdle()
    }
}

// ComponentActivity hosts the real focus tree. Supply MainActivity's TV Back policy on any emulator.
internal fun MainActivityInputRouter.dispatchTvKey(window: Window, code: Int, playerActive: Boolean = false) {
    val now = SystemClock.uptimeMillis()
    val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0,
        KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD)
    for (event in listOf(down, KeyEvent.changeAction(down, KeyEvent.ACTION_UP))) {
        if (interceptKeyEvent(event, playerActive, tvNavigation = code == KeyEvent.KEYCODE_BACK) == null) {
            finishSystemDispatch(event, window.callback.dispatchKeyEvent(event))
        }
    }
}
