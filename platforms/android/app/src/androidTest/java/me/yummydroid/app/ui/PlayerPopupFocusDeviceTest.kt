package me.yummydroid.app.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.player.VideoPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PlayerPopupFocusDeviceTest : ClientPlayerDeviceFixture() {
    private val engine = FakeEngine(VideoPhase.Paused)
    private lateinit var opener: String

    @Test fun remoteHintLeavesTheButtonFocusedAndTouchDismissesIt() {
        showPlayer(engine)
        val button = compose.onNodeWithContentDescription(playPause)
        button.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.waitUntil(3_000) { compose.onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(isPopup()).assertIsDisplayed()
        button.assertIsFocused().performTouchInput { click() }
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(VideoPhase.Playing, engine.state.value.phase) }
    }

    private fun openSpeedMenu() {
        showPlayer(engine)
        val speedTool = compose.onNodeWithContentDescription(speed)
        val inMore = compose.onAllNodesWithContentDescription(speed).fetchSemanticsNodes().isEmpty()
        opener = if (inMore) more else speed
        if (inMore) {
            compose.onNodeWithContentDescription(more).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            speedTool.performScrollTo()
        }
        speedTool.assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    private fun assertSpeedFocus() {
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onNodeWithContentDescription(opener).assertIsDisplayed().assertIsFocused()
    }

    @Test fun speedSelectionReturnsToTheSameButton() {
        openSpeedMenu()
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(Key.DirectionCenter) }
        assertSpeedFocus()
        compose.runOnIdle { assertTrue(engine.state.value.speed > 1f) }
    }

    @Test fun backClosesPickerWithoutChangingSpeedOrLosingFocus() {
        openSpeedMenu()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        assertSpeedFocus()
        compose.runOnIdle { assertEquals(1f, engine.state.value.speed) }
    }
}
