package me.yummydroid.app.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
@OptIn(ExperimentalTestApi::class)
class TabSlideDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun outgoingAndIncomingListRowsStayVisibleWhileSlidingInBothDirections() {
        var selected by mutableIntStateOf(0)
        lateinit var motion: TabMotion
        lateinit var host: View
        compose.setContent {
            host = LocalView.current
            val page = selected
            motion = rememberTabMotion(index = page, count = 3)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(240.dp, 96.dp).testTag("page").tabPage(motion)) {
                        key(page) {
                            val color = when (page) {
                                0 -> Color.Red
                                1 -> Color.Blue
                                else -> Color.Green
                            }
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(count = 12, key = { it }) {
                                    // Exercise nested drawing layers as the outgoing list leaves composition.
                                    Box(Modifier.fillMaxWidth().height(32.dp).graphicsLayer().background(color))
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { assertTrue("The tab host needs hardware acceleration", host.isHardwareAccelerated) }
        assertPageColors(Color.Red, Color.Red)
        compose.mainClock.autoAdvance = false
        try {
            for (target in listOf(1, 0)) {
                compose.runOnIdle { selected = target }
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(180)
                val position = compose.runOnIdle { motion.position }
                assertTrue("Position heading to $target was $position", position in 0.25f..0.75f)
                assertPageColors(Color.Red, Color.Blue)

                compose.mainClock.advanceTimeBy(500)
                compose.runOnIdle { assertEquals(target.toFloat(), motion.position, 0.001f) }
                val settled = if (target == 1) Color.Blue else Color.Red
                assertPageColors(settled, settled)
            }
            // Recompose a third list before the first two have finished sliding.
            compose.runOnIdle { selected = 1 }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            assertPageColors(Color.Red, Color.Red)
            compose.mainClock.advanceTimeBy(176)
            assertPageColors(Color.Red, Color.Blue)
            compose.runOnIdle { selected = 2 }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            assertPageColors(Color.Red, Color.Blue)
            compose.mainClock.advanceTimeBy(600)
            assertPageColors(Color.Green, Color.Green)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun assertPageColors(left: Color, right: Color) {
        val pixels = compose.onNodeWithTag("page").captureToImage().toPixelMap()
        fun checkPixel(x: Int, y: Int, expected: Color) {
            val actual = pixels[x, y]
            val message = "At ($x, $y) expected $expected but saw $actual"
            // Some device compositors round the color channels during capture.
            assertEquals(message, expected.red, actual.red, 0.02f)
            assertEquals(message, expected.green, actual.green, 0.02f)
            assertEquals(message, expected.blue, actual.blue, 0.02f)
        }
        for (row in 0..2) {
            val y = pixels.height * (2 * row + 1) / 6
            checkPixel(pixels.width / 4, y, left)
            checkPixel(3 * pixels.width / 4, y, right)
        }
    }
}
