package me.yummydroid.app

import android.view.KeyEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal fun KeyEvent.isTvBack(view: View): Boolean =
    keyCode == KeyEvent.KEYCODE_BACK && view.context.isTelevisionDevice() &&
        ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) != true

/** One policy for Activity and dialog windows. A press belongs to the window
 * and input context where it began, including repeats and the final release. */
internal class NavigationKeys {
    enum class BackTarget { Player, Television, Dialog }

    private data class Key(val device: Int, val code: Int)
    private class Press(val back: BackTarget? = null) {
        var handled = false
        var cancelled = false
    }

    private val presses = mutableMapOf<Key, Press>()

    fun cancelPending() {
        presses.values.forEach { it.cancelled = true }
    }

    /** True consumes the event. Null leaves it to Android or the focused Compose control. */
    fun intercept(event: KeyEvent, backTarget: BackTarget?, dispatch: (InputAction) -> Boolean): Boolean? {
        val action = inputActionForKeyCode(event.keyCode) ?: return null
        val key = Key(event.deviceId, event.keyCode)
        if (event.action == KeyEvent.ACTION_UP) {
            val press = presses.remove(key) ?: return null
            if (press.cancelled) return true
            if (press.back == null) return true.takeIf { press.handled }
            if (!event.isCanceled && press.back == backTarget) dispatch(InputAction.Back)
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return null
        if (event.repeatCount > 0) {
            // A new window can receive repeats without ever seeing the original down.
            if (event.keyCode == KeyEvent.KEYCODE_BACK && backTarget == null && key !in presses) return null
            val press = presses[key] ?: return true
            if (!press.cancelled && !press.handled && event.keyCode == KeyEvent.KEYCODE_SPACE) return null
            if (press.cancelled || !action.allowsInputRepeat) return true
            return true.takeIf { dispatch(action) }
        }

        // A missing up after a window change must never swallow the next press.
        presses.remove(key)
        // A held arrow must not move focus again after returning to the top.
        if (action == InputAction.Back) cancelPending()
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            // Compose can interpret Back down as focus exit before Android tracks
            // the pair. Keep focus intact until release, like system Back.
            if (backTarget == null) return null
            presses[key] = Press(backTarget)
            return true
        }
        val press = Press()
        presses[key] = press
        press.handled = dispatch(action)
        return true.takeIf { press.handled }
    }
}
