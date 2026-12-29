package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabMotionTest {
    @get:Rule val compose = createComposeRule()

    private var selected by mutableIntStateOf(0)
    private val steps = mutableListOf<Int>()
    private lateinit var motion: TabMotion
    private val page get() = compose.onNodeWithTag("page")

    @Before
    fun showTabs() {
        compose.setContent {
            motion = rememberTabMotion(index = selected, count = 2)
            Box(
                Modifier.size(240.dp, 96.dp).testTag("page")
                    .tabSwipe(motion = motion) { step ->
                        steps += step
                        val next = selected + step
                        if (next in 0..1) selected = next
                        next in 0..1
                    }
                    .tabPage(motion),
            ) {
                key(selected) {
                    Box(Modifier.fillMaxSize().background(if (selected == 0) Color.Red else Color.Blue))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun advanceSelection(millis: Long) {
        // First apply the new selection, then start the frame clock of the slide.
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
    }

    @Test
    fun reversingSelectionMidSlideSettlesOnTheLatestTab() {
        compose.runOnIdle { selected = 1 }
        advanceSelection(192)
        val halfway = compose.runOnIdle { motion.position }
        assertTrue("Position at 192 ms was $halfway", halfway in 0.25f..0.75f)
        compose.runOnIdle { selected = 0 }
        advanceSelection(96)
        compose.runOnIdle { assertTrue(motion.position > 0f && motion.position < halfway) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(0f, motion.position, 0.001f)
            assertTrue(steps.isEmpty())
        }
    }

    @Test
    fun takingOverASlideWithASwipeKeepsTheCurrentPosition() {
        compose.runOnIdle { selected = 1 }
        advanceSelection(192)
        compose.runOnIdle {
            val halfway = motion.position
            motion.drag(0.02f)
            assertEquals(halfway + 0.02f, motion.position, 0.001f)
            assertEquals(halfway + 0.02f, motion.frame.fraction, 0.001f)
            motion.release(accepted = false)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(TabFrame(1), motion.frame) }
    }

    @Test
    fun cancellingAnInProgressSwipeReturnsToTheOriginalTabWithoutStepping() {
        dragToMiddle()
        page.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { assertTrue(motion.position > 0f && motion.position < 0.4f) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(0, selected)
            assertEquals(0f, motion.position, 0.001f)
            assertTrue(steps.isEmpty())
        }
    }

    @Test
    fun releasingAfterDraggingCommitsOneStepAndFinishesTheSlide() {
        dragToMiddle()
        page.performTouchInput { up() }
        advanceSelection(80)
        compose.runOnIdle {
            assertEquals(1, selected)
            assertTrue("Position on release ${motion.position}, index ${motion.index}", motion.position > 0.4f && motion.position < 1f)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(1f, motion.position, 0.001f)
            assertEquals(listOf(1), steps)
        }
    }

    private fun dragToMiddle() {
        page.performTouchInput {
            down(percentOffset(0.9f, 0.5f))
            moveTo(percentOffset(0.7f, 0.5f))
            moveTo(percentOffset(0.5f, 0.5f))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(0, selected)
            assertTrue(steps.isEmpty())
            assertEquals(0.4f, motion.position, 0.05f)
        }
    }
}
