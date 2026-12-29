package me.yummydroid.app

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityTest {
    @Test
    fun castDoesNotPauseWhenThePhoneGoesToSleep() {
        withPlayer {
            isRemotePlayback = true
            PlayerPipController.pauseOnActivityStop(isPlayerRoute = true, isChangingConfigurations = false)
            assertTrue(isPlaying)
            isRemotePlayback = false
            PlayerPipController.pauseOnActivityStop(isPlayerRoute = true, isChangingConfigurations = false)
            assertFalse(isPlaying)
        }
    }

    @Test
    fun `motion axes preserve horizontal priority and dead zones`() {
        assertEquals(
            InputAction.Left,
            MainActivityInputPolicy.actionForAxes(hatX = -0.5f, hatY = 1f, x = 0f, y = 0f),
        )
        assertEquals(
            InputAction.Right,
            MainActivityInputPolicy.actionForAxes(hatX = 0f, hatY = 0f, x = 0.65f, y = 0f),
        )
        assertEquals(
            InputAction.Up,
            MainActivityInputPolicy.actionForAxes(hatX = 0f, hatY = -0.5f, x = 0f, y = 0f),
        )
        assertEquals(
            InputAction.Down,
            MainActivityInputPolicy.actionForAxes(hatX = 0f, hatY = 0f, x = 0f, y = 0.65f),
        )
        assertNull(
            MainActivityInputPolicy.actionForAxes(hatX = 0.49f, hatY = 0f, x = 0.64f, y = 0f),
        )
    }

    @Test
    fun `pointer input and directional edges use distinct action sets`() {
        assertTrue(MainActivityInputPolicy.resetsPointerInputNavigation(InputAction.Confirm))
        assertFalse(MainActivityInputPolicy.resetsPointerInputNavigation(InputAction.PlayPause))
        assertTrue(MainActivityInputPolicy.isDirectionalAction(InputAction.Left))
        assertFalse(MainActivityInputPolicy.isDirectionalAction(InputAction.Confirm))
        assertFalse(MainActivityInputPolicy.isDirectionalAction(null))
    }

    @Test
    fun `pip entry requires an active player route outside pip`() {
        assertTrue(
            MainActivityPipPolicy.canEnter(
                isPlayerRoute = true,
                isInPictureInPictureMode = false,
                hasPlayer = true,
            ),
        )
        assertFalse(
            MainActivityPipPolicy.canEnter(
                isPlayerRoute = true,
                isInPictureInPictureMode = true,
                hasPlayer = true,
            ),
        )
        assertFalse(MainActivityPipPolicy.shouldAutoEnter(isPlayerRoute = false, hasPlayer = true))
        assertFalse(MainActivityPipPolicy.shouldAutoEnter(isPlayerRoute = true, hasPlayer = true))
    }

    @Test
    fun `task switch never enters picture in picture automatically`() {
        assertFalse(
            MainActivityPipPolicy.shouldEnterOnUserLeaveHint(
                sdkInt = Build.VERSION_CODES.R,
                isPlayerRoute = true,
                hasPlayer = true,
            ),
        )
        assertFalse(
            MainActivityPipPolicy.shouldEnterOnUserLeaveHint(
                sdkInt = Build.VERSION_CODES.S,
                isPlayerRoute = true,
                hasPlayer = true,
            ),
        )
    }

    @Test
    fun `local playback continues in visible pip and pauses on stop while still pinned`() {
        withPlayer {
            PlayerPipController.setPictureInPictureMode(true)
            assertTrue(isPlaying)
            PlayerPipController.pauseOnActivityStop(isPlayerRoute = true, isChangingConfigurations = false)
            assertFalse(isPlaying)
        }
    }

    @Test
    fun `activity stop ignores configuration changes and non player routes`() {
        withPlayer {
            PlayerPipController.pauseOnActivityStop(isPlayerRoute = true, isChangingConfigurations = true)
            assertTrue(isPlaying)
            PlayerPipController.pauseOnActivityStop(isPlayerRoute = false, isChangingConfigurations = false)
            assertTrue(isPlaying)
        }
    }

    private fun withPlayer(test: TestPlayer.() -> Unit) {
        val handle = TestPlayer()
        PlayerPipController.registerPlayer(handle)
        try {
            handle.test()
        } finally {
            PlayerPipController.setPictureInPictureMode(false)
            PlayerPipController.unregisterPlayer(handle)
        }
    }

    private class TestPlayer : PipPlayerHandle {
        override var isPlaying = true
        override var isRemotePlayback = false
        override fun play() { isPlaying = true }
        override fun pause() { isPlaying = false }
    }
}
