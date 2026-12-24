package me.yummydroid.app.ui

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.BrowseSection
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

    @Test
    fun tvPagesWarmOnlyAfterSettlingAndAreReleasedBehindAnotherScreen() {
        val active = mutableStateOf(true)
        val settled = mutableStateOf(false)
        var neighbours = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val pager = rememberPagerState { 4 }
            neighbours = rememberTvPagerNeighbours(pager, active.value, settled.value)
            HorizontalPager(pager, Modifier.requiredSize(320.dp, 180.dp), beyondViewportPageCount = neighbours) {
                BasicText("Page $it")
            }
        }
        fun advance(ms: Int) {
            // Advance both the test frame clock and Android's delayed callbacks in lockstep.
            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            repeat(ms / 50) {
                compose.mainClock.advanceTimeBy(50)
                main.idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                compose.waitForIdle()
            }
        }
        advance(700)
        assertEquals(1, neighbours)
        compose.runOnIdle { settled.value = true }
        advance(600)
        assertEquals(3, neighbours)
        compose.runOnIdle { active.value = false }
        advance(2_000)
        assertEquals(3, neighbours)
        compose.runOnIdle { active.value = true }
        advance(800)
        assertEquals(3, neighbours)
        compose.runOnIdle { active.value = false }
        advance(5_100)
        assertEquals(1, neighbours)
    }

    @Test
    fun reversingMidScrollUpdatesBackWithoutSelectingAnIntermediatePage() {
        val sections = listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads)
        val back = mutableListOf<HomeBrowseBackState>()
        val selected = mutableListOf<BrowseSection>()
        lateinit var runtime: BrowsePagerRuntime
        lateinit var scope: CoroutineScope
        compose.setContent {
            runtime = rememberBrowsePagerRuntime(0, BrowseSection.Catalog) { sections.size }
            scope = rememberCoroutineScope()
            BrowseHomeBackStateEffect(true, BrowseSection.Catalog, sections, 0, true, runtime) { back += it }
            BrowsePagerSettlementEffect(true, BrowseSection.Catalog, sections, 0, true, runtime) { selected += it }
            HorizontalPager(state = runtime.pagerState, modifier = Modifier.requiredSize(320.dp, 180.dp)) {
                BasicText("Page $it")
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            runtime.wasAligned = true
            scope.launch { runtime.pagerState.animateBrowseSection(3) }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnUiThread {
            assertTrue(back.last().visualSection in listOf(BrowseSection.History, BrowseSection.Schedule))
            assertTrue(!back.last().settledAtStateSection)
            scope.launch { runtime.pagerState.animateBrowseSection(0) }
        }
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle {
            assertEquals(HomeBrowseBackState(BrowseSection.Catalog, true), back.last())
            assertTrue(selected.isEmpty())
        }
    }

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
