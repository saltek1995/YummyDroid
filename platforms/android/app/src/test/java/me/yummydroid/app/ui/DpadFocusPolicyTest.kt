package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent

class DpadFocusPolicyTest {
    @Test
    fun keyboardDpadInputUsesExistingPlatformFocusBeforeRecovery() {
        val event = InputActionEvent(InputAction.Down)

        assertFalse(
            event.shouldInitializeFocusBeforePlatformDispatch(
                contentHasFocus = true,
                touchInputMode = false,
            ),
        )
    }

    @Test
    fun firstDpadInputAfterPointerInitializesFocus() {
        val event = InputActionEvent(InputAction.Down, followsPointerInput = true)

        assertTrue(
            event.shouldInitializeFocusBeforePlatformDispatch(
                contentHasFocus = true,
                touchInputMode = false,
            ),
        )
    }

    @Test
    fun playbackKeysNeverInitializeContentFocus() {
        val event = InputActionEvent(InputAction.PlayPause, followsPointerInput = true)

        assertFalse(
            event.shouldInitializeFocusBeforePlatformDispatch(
                contentHasFocus = false,
                touchInputMode = true,
            ),
        )
    }

    @Test
    fun pageArrowMovesImmediatelyWhenThePlatformAlreadyFocusedATabAfterTouch() {
        val controller = AppNavigationController()
        val arrow = InputActionEvent(InputAction.Right, followsPointerInput = true)
        val confirm = InputActionEvent(InputAction.Confirm, followsPointerInput = true)
        controller.recordPointerInput()
        assertTrue(controller.restoreScreenFocusBeforeDispatch(arrow, AppScreenKey.Home, true, catalogPage = true))
        controller.contentHasFocus = true
        assertFalse(controller.restoreScreenFocusBeforeDispatch(arrow, AppScreenKey.Home, false, catalogPage = true))
        assertTrue(controller.restoreScreenFocusBeforeDispatch(confirm, AppScreenKey.Home, false, catalogPage = true))
        assertTrue(controller.restoreScreenFocusBeforeDispatch(arrow, AppScreenKey.Home, true, catalogPage = true))
    }

    @Test
    fun keyboardRecoversTheUnfocusedScreenButNeverReplaysAnEdge() {
        val controller = AppNavigationController()
        val layer = AppScreenKey.Home
        var requests = 0
        controller.registerDpadFocusRecoveryHandler(layer) { requests++; true }
        val arrow = InputActionEvent(InputAction.Left)
        assertTrue(controller.restoreScreenFocusBeforeDispatch(arrow, layer, false))
        controller.contentHasFocus = true
        assertFalse(controller.restoreScreenFocusBeforeDispatch(arrow, layer, false))
        assertFalse(controller.restoreScreenFocusBeforeDispatch(InputActionEvent(InputAction.Confirm), layer, false))
        assertEquals(1, requests)
    }

    @Test
    fun returningToTitleWithOnlyRootFocusRecoversOnceAndKeepsTheNextKeyForTheButton() {
        val controller = AppNavigationController()
        val title = AppScreenKey.Details(7)
        val window = Any()
        val play = NavigationFocusTarget({ true }, { null }, { true })
        val stale = NavigationFocusTarget({ false }, { null }, { true }).also { it.focused = true }
        controller.registerFocusTarget(window, play)
        controller.registerFocusTarget(window, stale)
        controller.contentHasFocus = true
        var restored = 0
        controller.registerDpadFocusRecoveryHandler(title) {
            restored++
            play.focused = true
            true
        }
        val confirm = InputActionEvent(InputAction.Confirm)
        controller.enterDialog(window)
        assertFalse(controller.restoreScreenFocusBeforeDispatch(confirm, title, false))
        controller.leaveDialog(window)
        assertTrue(controller.restoreScreenFocusBeforeDispatch(confirm, title, false))
        assertFalse(controller.restoreScreenFocusBeforeDispatch(confirm, title, false))
        assertFalse(controller.restoreScreenFocusBeforeDispatch(InputActionEvent(InputAction.Left), title, false))
        assertEquals(1, restored)
    }

    @Test
    fun dialogAndPlayerNeverRecoverTheCoveredScreen() {
        val controller = AppNavigationController()
        val dialog = Any()
        val confirm = InputActionEvent(InputAction.Confirm)
        controller.registerDpadFocusRecoveryHandler(AppScreenKey.Home) { error("Covered home") }
        controller.enterDialog(dialog)
        assertFalse(controller.restoreScreenFocusBeforeDispatch(confirm, AppScreenKey.Home, true))
        controller.leaveDialog(dialog)
        assertFalse(controller.restoreScreenFocusBeforeDispatch(confirm, AppScreenKey.Player, false))
        assertFalse(controller.restoreScreenFocusBeforeDispatch(confirm, null, false))
        assertEquals(0L, controller.activeLayerFocusNonce)
        assertTrue(controller.restoreScreenFocusBeforeDispatch(confirm, AppScreenKey.Details(7), false))
        assertEquals(1L, controller.activeLayerFocusNonce)
    }

    @Test
    fun touchModeSwitchConsumesTheFirstConfirmWithoutRefocusingTheNewTarget() {
        val controller = AppNavigationController()
        controller.contentHasFocus = true
        val confirm = InputActionEvent(InputAction.Confirm, followsPointerInput = true)
        assertTrue(controller.restoreScreenFocusBeforeDispatch(confirm, AppScreenKey.Home, true))
        assertTrue(controller.restoreScreenFocusBeforeDispatch(confirm, AppScreenKey.Home, false))
        assertFalse(controller.restoreScreenFocusBeforeDispatch(InputActionEvent(InputAction.Confirm), AppScreenKey.Home, false))
        assertEquals(0L, controller.activeLayerFocusNonce)
    }

    @Test
    fun repeatedArrowCannotRestartAPendingRestoreAndPointerCanCancelIt() = runBlocking {
        val controller = AppNavigationController()
        val layer = AppScreenKey.Home
        val owner = Any()
        val arrow = InputActionEvent(InputAction.Down, repeatCount = 1)
        controller.launch(this, owner, UiControlOperation.RestoreFocus) { awaitCancellation() }
        try {
            assertTrue(controller.restoreScreenFocusBeforeDispatch(arrow, layer, false))
            assertTrue(controller.isActive(UiControlOperation.RestoreFocus, owner))
            assertEquals(0L, controller.activeLayerFocusNonce)
            controller.recordPointerInput()
            assertFalse(controller.isActive(UiControlOperation.RestoreFocus, owner))
            assertTrue(controller.restoreScreenFocusBeforeDispatch(arrow, layer, true))
            assertEquals(1L, controller.activeLayerFocusNonce)
        } finally {
            controller.cancelAll()
        }
    }
}
