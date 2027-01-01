package me.yummydroid.app

import android.app.Application
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MainActivityInputRouterTest {
    @Test
    fun joystickDispatchesAPairedDirectionAndThrottlesOnlyRecognizedMotion() {
        var now = 1_000L
        val router = MainActivityInputRouter(uptimeMillis = { now })
        val keys = mutableListOf<Pair<Int, Int>>()
        fun dispatch(key: KeyEvent): Boolean {
            keys += key.action to key.keyCode
            return key.action == KeyEvent.ACTION_DOWN
        }
        val move = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, 1f, 0f, 0)
        try {
            move.source = InputDevice.SOURCE_TOUCHSCREEN
            assertFalse(router.consumeGenericMotionEvent(move, ::dispatch))
            move.source = InputDevice.SOURCE_JOYSTICK
            assertTrue(router.consumeGenericMotionEvent(move, ::dispatch))
            now += 179L
            assertFalse(router.consumeGenericMotionEvent(move, ::dispatch))
            now++
            assertTrue(router.consumeGenericMotionEvent(move, ::dispatch))
            val right = listOf(
                KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.ACTION_UP to KeyEvent.KEYCODE_DPAD_RIGHT,
            )
            assertEquals(right + right, keys)
        } finally {
            move.recycle()
        }
    }

    @Test
    fun heldDirectionRepeatsUntilBackAndCannotUndoIt() {
        val events = mutableListOf<InputAction>()
        val router = MainActivityInputRouter().apply { setHandler { events += it.action; false } }
        val arrow = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        val back = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        assertNull(router.interceptKeyEvent(arrow))
        assertNull(router.interceptKeyEvent(KeyEvent.changeTimeRepeat(arrow, 10L, 1)))
        assertEquals(true, router.interceptKeyEvent(back, tvNavigation = true))
        assertEquals(true, router.interceptKeyEvent(KeyEvent.changeAction(back, KeyEvent.ACTION_UP), tvNavigation = true))
        assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(arrow, 20L, 2)))
        assertEquals(true, router.interceptKeyEvent(KeyEvent.changeAction(arrow, KeyEvent.ACTION_UP)))
        assertNull(router.interceptKeyEvent(arrow))
        assertEquals(listOf(InputAction.Down, InputAction.Down, InputAction.Back, InputAction.Down), events)
    }

    @Test
    fun newHandlerCannotInheritConfirmOrBackFromPreviousScreen() {
        for (code in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK)) {
            val down = KeyEvent(KeyEvent.ACTION_DOWN, code)
            val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
            val router = MainActivityInputRouter()
            router.setHandler { false }
            router.interceptKeyEvent(down, tvNavigation = true)
            var actions = 0
            router.setHandler { actions++; true }
            assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(down, 10L, 1), tvNavigation = true))
            assertEquals(true, router.interceptKeyEvent(up, tvNavigation = true))
            assertEquals(0, actions)
            repeat(2) { count ->
                assertEquals(true, router.interceptKeyEvent(down, tvNavigation = true))
                assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(down, 20L, 1), tvNavigation = true))
                assertEquals(true, router.interceptKeyEvent(up, tvNavigation = true))
                assertEquals(count + 1, actions)
            }
        }
    }

    @Test
    fun spaceTogglesOnlyOnceInThePlayerAndRemainsConfirmOutsideIt() {
        val actions = mutableListOf<InputAction>()
        val router = MainActivityInputRouter()
        router.setHandler { actions.add(it.action) }
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        assertEquals(true, router.interceptKeyEvent(down, playerActive = true))
        assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(down, 20L, 1), playerActive = true))
        assertEquals(true, router.interceptKeyEvent(up, playerActive = true))
        assertEquals(true, router.interceptKeyEvent(down))
        assertEquals(true, router.interceptKeyEvent(up))
        assertEquals(listOf(InputAction.PlayPause, InputAction.Confirm), actions)
    }

    @Test
    fun dialogIgnoresInheritedRepeatsButLetsTheEditorTypeSpaces() {
        val keys = NavigationKeys()
        val confirm = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        val space = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)
        assertEquals(true, keys.intercept(KeyEvent.changeTimeRepeat(confirm, 10L, 1), null) { error("orphan") })
        assertNull(keys.intercept(space, null) { false })
        assertNull(keys.intercept(KeyEvent.changeTimeRepeat(space, 20L, 1), null) { error("typing") })
        assertNull(keys.intercept(KeyEvent.changeAction(space, KeyEvent.ACTION_UP), null) { error("typing") })
    }

    @Test
    fun lostPhysicalKeyUpCannotBlockTheNextSystemBack() {
        for (key in listOf(KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_NAVIGATE_OUT,
            KeyEvent.KEYCODE_BUTTON_B)) {
            val events = mutableListOf<InputActionEvent>()
            val router = MainActivityInputRouter().apply { setHandler { events += it; true } }
            assertEquals(true, router.interceptKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            router.handleBackPressed()
            assertEquals(listOf(InputAction.Back, InputAction.Back), events.map { it.action })
            assertEquals(true, router.interceptKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
            assertEquals(2, events.size)
        }
    }

    @Test
    fun nativeBackOutsideTvNavigationAndPlayerIsLeftToTheSystemDispatcher() {
        val events = mutableListOf<InputActionEvent>()
        val router = MainActivityInputRouter().apply { setHandler { events += it; true } }
        repeat(2) {
            assertTrue(router.interceptKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)) == null)
            router.handleBackPressed()
            assertTrue(router.interceptKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)) == null)
            assertEquals(it + 1, events.size)
        }
        assertEquals(2, events.size)
    }

    @Test
    fun tvBackKeepsBothKeyEventsOutOfFocusTraversalAndIgnoresRepeats() {
        val events = mutableListOf<InputActionEvent>()
        val router = MainActivityInputRouter().apply { setHandler { events += it; true } }
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        repeat(2) { count ->
            assertEquals(true, router.interceptKeyEvent(down, tvNavigation = true))
            assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(down, 10L, 1), tvNavigation = true))
            assertEquals(count, events.size)
            assertEquals(true, router.interceptKeyEvent(up, tvNavigation = true))
            assertEquals(count + 1, events.size)
            assertEquals(InputAction.Back, events.last().action)
        }
    }

    @Test
    fun tvBackCannotEscapeToAnotherScreenOrFireTwiceWithSystemCallback() {
        var actions = 0
        val router = MainActivityInputRouter().apply { setHandler { actions++; true } }
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        router.interceptKeyEvent(down, tvNavigation = true)
        router.interceptKeyEvent(KeyEvent.changeFlags(up, KeyEvent.FLAG_CANCELED), tvNavigation = true)
        router.interceptKeyEvent(down, tvNavigation = true)
        router.interceptKeyEvent(up, playerActive = true, tvNavigation = true)
        assertEquals(0, actions)
        router.interceptKeyEvent(down, tvNavigation = true)
        router.handleBackPressed()
        router.interceptKeyEvent(up, tvNavigation = true)
        assertEquals(1, actions)
    }

    @Test
    fun onlyAHandledPlayerBackReleaseRequestsFullscreenRestoration() {
        var restores = 0
        val router = MainActivityInputRouter(onKeyBackHandled = { restores++ })
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        router.setHandler { true }
        assertNull(router.interceptKeyEvent(down))
        router.handleBackPressed()
        assertNull(router.interceptKeyEvent(up))
        router.interceptKeyEvent(down, playerActive = true)
        router.interceptKeyEvent(KeyEvent.changeFlags(up, KeyEvent.FLAG_CANCELED), playerActive = true)
        router.interceptKeyEvent(down, playerActive = true)
        router.interceptKeyEvent(KeyEvent.changeTimeRepeat(down, 20L, 1), playerActive = true)
        assertEquals(0, restores)
        router.interceptKeyEvent(up, playerActive = true)
        assertEquals(1, restores)
        router.setHandler { false }
        router.interceptKeyEvent(down, playerActive = true)
        router.interceptKeyEvent(up, playerActive = true)
        assertEquals(1, restores)
    }

    @Test
    fun playerConsumesBackBeforeComposeCanExitFocusAndDispatchesOncePerRelease() {
        val events = mutableListOf<InputActionEvent>()
        val router = MainActivityInputRouter().apply { setHandler { events += it; true } }
        repeat(2) { count ->
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
            assertEquals(true, router.interceptKeyEvent(down, playerActive = true))
            assertEquals(true, router.interceptKeyEvent(KeyEvent.changeTimeRepeat(down, 10L, 1), playerActive = true))
            assertEquals(count, events.size)
            assertEquals(true, router.interceptKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), playerActive = true))
            assertEquals(count + 1, events.size)
            assertEquals(InputAction.Back, events.last().action)
        }
    }

    @Test
    fun cancelledPlayerBackOrLeavingPlayerBeforeReleaseDoesNotNavigate() {
        val router = MainActivityInputRouter().apply { setHandler { error("Unexpected Back") } }
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        val cancelled = KeyEvent.changeFlags(up, KeyEvent.FLAG_CANCELED)
        assertEquals(true, router.interceptKeyEvent(down, playerActive = true))
        assertEquals(true, router.interceptKeyEvent(cancelled, playerActive = true))
        assertEquals(true, router.interceptKeyEvent(down, playerActive = true))
        assertEquals(true, router.interceptKeyEvent(up, playerActive = false))
        assertNull(router.interceptKeyEvent(down, playerActive = false))
    }

    @Test
    fun systemBackDuringPlayerKeyPressDoesNotTriggerAnotherActionOnRelease() {
        var actions = 0
        val router = MainActivityInputRouter().apply { setHandler { actions++; true } }
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        assertEquals(true, router.interceptKeyEvent(down, playerActive = true))
        router.handleBackPressed()
        router.interceptKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), playerActive = true)
        assertEquals(1, actions)
        router.handleBackPressed()
        assertEquals(2, actions)
    }
}
