package me.yummydroid.app

import android.app.Application
import android.view.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MainActivityInputRouterTest {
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
    fun outsidePlayerNativeBackIsLeftToTheSystemDispatcher() {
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
