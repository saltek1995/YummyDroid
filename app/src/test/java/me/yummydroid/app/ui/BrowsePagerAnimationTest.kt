package me.yummydroid.app.ui

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class BrowsePagerAnimationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun catalogToDownloadsPassesThroughEverySection() = checkTransition(0, 3)

    @Test fun downloadsToCatalogPassesThroughEverySection() = checkTransition(3, 0)

    @Test fun adjacentSectionsStillScrollSmoothly() = checkTransition(0, 1)

    @Test fun skippingOneSectionStillScrollsSmoothly() = checkTransition(2, 0)

    private fun checkTransition(start: Int, target: Int) {
        lateinit var pager: PagerState
        lateinit var scope: CoroutineScope
        compose.setContent {
            pager = rememberPagerState(initialPage = start) { 4 }
            scope = rememberCoroutineScope()
            HorizontalPager(
                state = pager,
                modifier = Modifier.requiredSize(320.dp, 180.dp),
                beyondViewportPageCount = 1,
            ) { BasicText("Page $it") }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { pager.animateBrowseSection(target) } }
        var previous = start.toFloat()
        repeat(50) {
            compose.mainClock.advanceTimeByFrame()
            val position = compose.runOnUiThread { pager.currentPage + pager.currentPageOffsetFraction }
            val step = position - previous
            assertTrue("Unexpected jump from $previous to $position", abs(step) < 0.25f)
            assertTrue("Reversed direction at $position", step * (target - start) >= 0f)
            previous = position
        }
        assertEquals(target.toFloat(), previous, 0.001f)
        compose.runOnIdle { assertEquals(target, pager.settledPage) }
    }
}
