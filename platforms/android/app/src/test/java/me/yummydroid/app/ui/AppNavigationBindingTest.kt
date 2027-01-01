package me.yummydroid.app.ui

import android.app.Application
import android.view.KeyEvent
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.AppRoute
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.inputActionForKeyCode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AppNavigationBindingTest {
    @Test
    fun firstConfirmAfterPointerInputRestoresKeyboardFocusWithoutActivatingTheCard() = inputTest {
        bind()
        input.contentHasFocus = true
        input.markPointerInputAndClearFocus()
        assertTrue(input.activeLayerHadPointerInput)
        assertEquals(InputMode.Touch, inputMode)
        assertEquals(1, clears)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(InputMode.Keyboard, inputMode)
        assertFalse(input.activeLayerHadPointerInput)
        assertFalse(press(KeyEvent.KEYCODE_ENTER))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_LEFT))
    }

    @Test
    fun directionRecoversOnlyTheActiveScreenAndNeverStealsDialogFocus() = inputTest {
        bind()
        val before = input.activeLayerFocusNonce
        var restored = 0
        input.registerDpadFocusRecoveryHandler(AppScreenKey.Home) { restored++; true }
        val dialog = Any()
        input.enterDialog(dialog)
        assertFalse(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(0, restored)
        input.leaveDialog(dialog)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(1, restored)
        assertEquals(before, input.activeLayerFocusNonce)
        bind(YummyDroidUiState(route = AppRoute.Details(10)))
        val title = input.activeLayerFocusNonce
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(1, restored)
        assertEquals(title + 1, input.activeLayerFocusNonce)
    }

    @Test
    fun settingsOwnTheKeysEvenWhenTheirHandlerDeclinesAMediaAction() = inputTest {
        modal.openSettings()
        bind(player())
        val received = mutableListOf<InputAction>()
        input.registerModalInputActionHandler(AppModalInputOwner.SettingsDialog, { action ->
            received.add(action)
            action == InputAction.Confirm
        })
        input.bindPlayerInput(PlayerInputController({ false }, { false }) { error("Input leaked to player") })
        assertTrue(press(KeyEvent.KEYCODE_ENTER))
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(press(KeyEvent.KEYCODE_BACK, repeat = 1))
        assertTrue(modal.settingsDialogOpen)
        assertTrue(press(KeyEvent.KEYCODE_ESCAPE))
        assertFalse(modal.settingsDialogOpen)
        assertEquals(listOf(InputAction.Confirm, InputAction.PlayPause, InputAction.Back), received)
        assertTrue(navigation.isEmpty())
    }

    @Test
    fun loginBlocksScreenShortcutsUntilBackClosesOnlyTheDialog() = inputTest {
        modal.openLogin()
        bind()
        input.registerModalInputActionHandler(AppScreenKey.Home, { error("Login covers Home") })
        assertFalse(press(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertFalse(modal.loginDialogOpen)
        assertTrue(navigation.isEmpty())
        input.registerModalInputActionHandler(AppScreenKey.Home, null)
        bind()
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertEquals(listOf("exit"), navigation)
    }

    @Test
    fun playerReceivesMediaCommandsBeforeEpisodeFallbackWhichStopsAtGaps() = inputTest {
        bind(player())
        val received = mutableListOf<InputActionEvent>()
        val release = input.bindPlayerInput(PlayerInputController({ false }, { false }) { event ->
            received.add(event)
            event.action == InputAction.PlayPause
        })
        assertTrue(press(KeyEvent.KEYCODE_HEADSETHOOK))
        assertTrue(press(KeyEvent.KEYCODE_CHANNEL_UP))
        assertTrue(press(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertEquals(
            listOf(InputAction.PlayPause, InputAction.NextEpisode, InputAction.PreviousEpisode, InputAction.Pause),
            received.map { it.action },
        )
        release()
        bind(player(available = listOf(episode(2), episode(4))))
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertFalse(press(KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertTrue(navigation.isEmpty())
    }

    @Test
    fun backHidesControlsFirstButPictureInPictureNeverConsumesBackForHiddenUi() = inputTest {
        bind(player())
        var visible = true
        input.bindPlayerInput(PlayerInputController(
            controlsVisible = { visible },
            hideControls = { visible = false; true },
            handle = { error("Back belongs to navigation") },
        ))
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertFalse(visible)
        assertTrue(navigation.isEmpty())
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertEquals(listOf("back"), navigation)
        visible = true
        bind(player(), pictureInPicture = true)
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertTrue(visible)
        assertEquals(listOf("back", "back"), navigation)
    }

    @Test
    fun titleScrollRespectsPointerBackAndCannotInterceptAnotherTitlesExit() = inputTest {
        val focusRequests = mutableListOf<Boolean>()
        val title = AppScreenKey.Details(10)
        details[title] = DetailsScreenUiState().apply {
            onBackToTop = { withFocus -> focusRequests.add(withFocus); true }
        }
        bind(YummyDroidUiState(route = AppRoute.Details(10)))
        assertTrue(press(KeyEvent.KEYCODE_ESCAPE))
        assertTrue(press(KeyEvent.KEYCODE_BACK, pointer = true))
        assertEquals(listOf(true, false), focusRequests)
        assertEquals(InputMode.Touch, inputMode)
        assertTrue(navigation.isEmpty())
        bind(YummyDroidUiState(route = AppRoute.Details(11)), layer = title)
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertEquals(listOf("back"), navigation)
        assertEquals(2, focusRequests.size)
    }

    @Test
    fun backScrollsTheHomeListBeforeExitAndRepeatsDoNotScrollTwice() = inputTest {
        bind()
        val focusRequests = mutableListOf<Boolean>()
        val catalog = BrowseSection.Catalog
        input.registerHomeBackToTopHandler(catalog, HomeBackToTopHandler(catalog, { true }) {
            focusRequests.add(it)
            true
        })
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertTrue(press(KeyEvent.KEYCODE_BACK, repeat = 2))
        assertEquals(1, clears)
        assertTrue(press(KeyEvent.KEYCODE_BACK, pointer = true))
        assertEquals(listOf(true, false), focusRequests)
        assertTrue(navigation.isEmpty())
        input.registerHomeBackToTopHandler(catalog, null)
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertEquals(listOf("exit"), navigation)
    }

    @Test
    fun homeRejectsPlayerCommandsAndDownloadsClearsTheOpenPageAndDialog() = inputTest {
        bind()
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertFalse(press(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertTrue(catalog.open(CatalogTarget.Collection, id = 31))
        modal.openProfile()
        input.openDownloadsSection()
        assertTrue(catalog.stack.isEmpty())
        assertFalse(modal.profileDialogOpen)
        assertTrue(navigation.isEmpty())
    }

    private fun inputTest(check: Harness.() -> Unit) = runBlocking {
        Harness(this).check()
    }

    private class Harness(private val scope: CoroutineScope) : InputModeManager, FocusManager {
        val input = AppNavigationController()
        val modal = YummyDroidAppModalState()
        val catalog = CatalogNavigation(modal)
        val details = mutableMapOf<AppScreenKey.Details, DetailsScreenUiState>()
        val navigation = mutableListOf<String>()
        private val actions = noOpActions(back = { navigation.add("back") }, exit = { navigation.add("exit") })
        private val browse = BrowseRootUiCoordinator(LazyGridState(), LazyGridState(), LazyGridState(), BrowseFocusStore())

        override var inputMode = InputMode.Keyboard
        var clears = 0

        override fun requestInputMode(inputMode: InputMode): Boolean {
            this.inputMode = inputMode
            return true
        }

        override fun clearFocus(force: Boolean) {
            assertTrue(force)
            clears++
        }

        override fun moveFocus(focusDirection: FocusDirection): Boolean = error("Unexpected focus traversal")

        fun press(keyCode: Int, repeat: Int = 0, pointer: Boolean = false): Boolean {
            val action = checkNotNull(inputActionForKeyCode(keyCode))
            return input.handleInput(InputActionEvent(action, repeatCount = repeat, followsPointerInput = pointer))
        }

        fun bind(
            state: YummyDroidUiState = YummyDroidUiState(),
            pictureInPicture: Boolean = false,
            layer: AppScreenKey = when (val route = state.route) {
                AppRoute.Home -> AppScreenKey.Home
                is AppRoute.Player -> AppScreenKey.Player
                is AppRoute.Details -> AppScreenKey.Details(route.animeId)
            },
        ) {
            val dialogs = ClientDialogs(
                null, null, state.route is AppRoute.Player,
                settings = modal.settingsDialogOpen, login = modal.loginDialogOpen, profile = modal.profileDialogOpen,
            )
            catalog.owner = layer
            input.synchronizeInputContext(layer, state.homeSection, dialogs.top)
            input.bindInput(AppNavigationBinding(
                state, actions, modal, input, browse, this, this, scope, layer,
                details, dialogs, pictureInPicture, catalog,
            ))
        }

        fun player(available: List<VideoVariant> = (1..3).map(::episode)) = YummyDroidUiState(
            route = AppRoute.Player(episode(2), "Title"),
            videos = LoadState.Ready(available),
        )

        fun episode(number: Int) = VideoVariant(
            id = number.toLong(), animeId = 10, player = "CVH", dubbing = "Studio", episode = number.toString(),
            url = "https://video.test/$number", index = number, durationSeconds = 120, views = 0,
        )
    }
}
