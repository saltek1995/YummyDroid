package me.yummydroid.app

import android.view.KeyEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal fun KeyEvent.isTvBack(view: View): Boolean =
    keyCode == KeyEvent.KEYCODE_BACK && view.context.isTelevisionLayout() &&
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

    private fun KeyEvent.navigationAction(target: BackTarget?): InputAction? {
        val playbackShortcut = keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_K
        if (target == BackTarget.Player && playbackShortcut && hasNoModifiers()) return InputAction.PlayPause
        return inputActionForKeyCode(keyCode)
    }

    /** True consumes the event. Null leaves it to Android or the focused Compose control. */
    fun intercept(event: KeyEvent, backTarget: BackTarget?, dispatch: (InputAction) -> Boolean): Boolean? {
        val action = event.navigationAction(backTarget) ?: return null
        val key = Key(event.deviceId, event.keyCode)
        if (event.action == KeyEvent.ACTION_UP) return release(key, event, backTarget, dispatch)
        if (event.action != KeyEvent.ACTION_DOWN) return null
        if (event.repeatCount > 0) return repeatPress(key, backTarget, action, dispatch)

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

    private fun release(
        key: Key,
        event: KeyEvent,
        backTarget: BackTarget?,
        dispatch: (InputAction) -> Boolean,
    ): Boolean? {
        val press = presses.remove(key) ?: return null
        if (press.cancelled) return true
        if (press.back == null) return true.takeIf { press.handled }
        if (!event.isCanceled && press.back == backTarget) dispatch(InputAction.Back)
        return true
    }

    private fun repeatPress(
        key: Key,
        backTarget: BackTarget?,
        action: InputAction,
        dispatch: (InputAction) -> Boolean,
    ): Boolean? {
        // A new window can receive repeats without ever seeing the original down.
        val press = presses[key]
        if (press == null) return if (key.code == KeyEvent.KEYCODE_BACK && backTarget == null) null else true
        if (press.cancelled) return true
        if (!press.handled && key.code == KeyEvent.KEYCODE_SPACE) return null
        if (!action.allowsInputRepeat) return true
        return true.takeIf { dispatch(action) }
    }
}
