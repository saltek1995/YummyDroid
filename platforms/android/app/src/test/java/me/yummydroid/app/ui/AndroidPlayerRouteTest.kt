package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent

class AndroidPlayerRouteTest {
    @Test fun mediaKeysTargetVisiblePlayerAndRespectBackAndPip() {
        val remote = RecordingRemote()
        var retries = 0
        fun input(pip: Boolean = false, failed: Boolean = false) =
            androidPlayerInput({ remote }, pip, failed) { retries++ }
        val controller = input()
        checkControlVisibility(controller)
        checkPlaybackKeys(controller, remote)
        assertFalse(input(pip = true).handleInput(InputActionEvent(InputAction.Play)))
        assertFalse(remote.requestedPlayback)
        assertTrue(input(failed = true).handleInput(InputActionEvent(InputAction.PlayPause)))
        assertEquals(1, retries)
        assertFalse(remote.requestedPlayback)
        assertFalse(controller.handleInput(InputActionEvent(InputAction.NextEpisode)))
    }

    private fun checkControlVisibility(controller: PlayerInputController) {
        assertTrue(controller.handleInput(InputActionEvent(InputAction.Confirm)))
        assertTrue(controller.hasVisibleControls())
        assertFalse(controller.handleInput(InputActionEvent(InputAction.Right)))
        assertTrue(controller.hideVisibleControls())
        assertFalse(controller.hideVisibleControls())
    }

    private fun checkPlaybackKeys(controller: PlayerInputController, remote: RecordingRemote) {
        assertTrue(controller.handleInput(InputActionEvent(InputAction.Play)))
        assertTrue(remote.requestedPlayback)
        assertTrue(controller.handleInput(InputActionEvent(InputAction.Pause)))
        assertFalse(remote.requestedPlayback)
    }

    private class RecordingRemote : PlayerRemote {
        override var visible = false
        override val intentPlaying get() = requestedPlayback
        var requestedPlayback = false
            private set
        override fun hide() { visible = false }
        override fun show() { visible = true }
        override fun toggle() { requestedPlayback = !requestedPlayback }
        override fun setPlaying(play: Boolean) { requestedPlayback = play }
        override fun seekBy(deltaMs: Long) = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun saveBeforeExit() = Unit
    }
}
