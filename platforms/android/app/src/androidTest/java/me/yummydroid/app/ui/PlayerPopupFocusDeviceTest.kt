package me.yummydroid.app.ui

import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.player.VideoPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// Returning focus to a toolbar button can also open its non-interactive hint popup.
internal val playerMenuPopup = isPopup() and hasAnyDescendant(hasClickAction())

@OptIn(ExperimentalTestApi::class)
internal fun ComposeTestRule.assertPlayerMenuAbove(opener: String) {
    onNode(isDialog()).assertDoesNotExist()
    val button = onNodeWithContentDescription(opener).assertIsDisplayed().fetchSemanticsNode()
    val popup = onNode(playerMenuPopup).assertIsDisplayed().fetchSemanticsNode()
    val root = popup.root as ViewRootForTest
    waitUntil(5_000) { runOnUiThread { root.view.hasWindowFocus() } }
    runOnIdle {
        val params = root.view.rootView.layoutParams as WindowManager.LayoutParams
        assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val anchor = button.boundsOnScreen()
        val menu = popup.boundsOnScreen()
        assertTrue("Expected menu $menu just above $opener $anchor",
            menu.bottom <= anchor.top + 1f && anchor.top - menu.bottom < anchor.height / 2 &&
                anchor.center.x in menu.left..menu.right)
    }
}

@OptIn(ExperimentalTestApi::class)
private fun SemanticsNode.boundsOnScreen(): Rect {
    // The popup and activity have independent Compose roots and Android window origins.
    val origin = IntArray(2)
    (root as ViewRootForTest).view.getLocationOnScreen(origin)
    return boundsInRoot.translate(origin[0].toFloat(), origin[1].toFloat())
}

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PlayerPopupFocusDeviceTest : ClientPlayerDeviceFixture() {
    private val engine = FakeEngine(VideoPhase.Paused)
    private lateinit var opener: String

    @Test fun removingTheFocusedTimelineWhileLoadingRestoresTheTransport() {
        showPlayer(engine)
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        timeline.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle {
            engine.state.value = engine.state.value.copy(phase = VideoPhase.Opening, durationMs = 0, seekable = false)
        }
        timeline.assertDoesNotExist()
        val play = compose.onNodeWithContentDescription(playPause)
        play.assertIsDisplayed().assertIsFocused()
        compose.runOnIdle {
            engine.state.value = engine.state.value.copy(phase = VideoPhase.Paused, durationMs = 120_000L, seekable = true)
        }
        play.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        timeline.assertIsFocused()
    }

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
            speedTool.assert(hasAnyAncestor(isPopup())).performScrollTo()
        }
        speedTool.assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.assertPlayerMenuAbove(opener)
        compose.onNode(isFocused() and hasAnyAncestor(isPopup())).assertIsDisplayed()
    }

    private fun assertSpeedFocus() {
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.onNodeWithContentDescription(opener).assertIsDisplayed().assertIsFocused()
    }

    @Test fun speedSelectionReturnsToTheSameButton() {
        openSpeedMenu()
        val focused = compose.onNode(isFocused() and hasAnyAncestor(isPopup()))
        focused.performKeyInput { pressKey(Key.DirectionDown) }
        focused.performKeyInput { pressKey(Key.DirectionCenter) }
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
