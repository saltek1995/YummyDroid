package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.PosterCardSize

class AdaptiveCatalogTest {
    @Test
    fun phoneToolbarAvoidsTheCameraWithoutReservingAnEntireStatusBar() {
        val center = TopCutout(187.dp, 232.dp, 49.dp)
        val split = checkNotNull(center.splitToolbar(411.dp, 16.dp, offline = false))
        assertEquals(1, split.beforeCamera)
        assertTrue(checkNotNull(split.logoWidth) >= 76.dp)
        assertEquals(0, center.splitToolbar(411.dp, 16.dp, offline = true)?.beforeCamera)
        val narrow = TopCutout(140.dp, 180.dp, 40.dp)
        assertEquals(ToolbarSplit(2, 0.dp), narrow.splitToolbar(320.dp, 12.dp, offline = false))
        assertEquals(ToolbarSplit(start = 48.dp), TopCutout(0.dp, 60.dp, 49.dp).splitToolbar(390.dp, 16.dp, false))
        assertEquals(ToolbarSplit(end = 48.dp), TopCutout(330.dp, 390.dp, 49.dp).splitToolbar(390.dp, 16.dp, false))
    }

    @Test
    fun wideToolbarUsesTheGapBetweenGroupsAndOnlyShortensTheLogoWhenNeeded() {
        val centered = TopCutout(425.dp, 475.dp, 44.dp)
        val normal = centered.splitToolbar(900.dp, 16.dp, offline = false, sections = 4)
        assertEquals(ToolbarSplit(logoWidth = toolbarLogoWidth(868.dp)), normal)
        val tight = TopCutout(316.dp, 364.dp, 44.dp).splitToolbar(680.dp, 16.dp, false, 4)
        assertEquals(ToolbarSplit(logoWidth = 88.dp), tight)
        val corner = TopCutout(8.dp, 48.dp, 44.dp)
        assertEquals(ToolbarSplit(start = 36.dp), corner.splitToolbar(900.dp, 16.dp, false, 4))
    }

    @Test
    fun broadNotchMovesTheControlsAndTheListByTheSameInset() {
        val notch = TopCutout(60.dp, 250.dp, 42.dp)
        assertEquals(null, notch.splitToolbar(320.dp, 12.dp, offline = false))
        assertEquals(98.dp, shelfInsets(false, true, false, notch.bottom).calculateTopPadding())
        assertEquals(146.dp, shelfInsets(false, true, true, notch.bottom).calculateTopPadding())
    }

    @Test
    fun floatingControlsReserveOnlyVisibleRowsAtTheEndsOfTheList() {
        val phone = shelfInsets(topTabs = false, showSections = true, hasQuery = false)
        assertEquals(56.dp, phone.calculateTopPadding())
        assertEquals(68.dp, phone.calculateBottomPadding())
        val search = shelfInsets(topTabs = true, showSections = true, hasQuery = true)
        assertEquals(112.dp, search.calculateTopPadding())
        assertEquals(0.dp, search.calculateBottomPadding())
        assertEquals(0.dp, shelfInsets(false, false, false).calculateBottomPadding())
    }

    @Test
    fun liquidSplitsSymmetricallyAndMergesAtEveryTab() {
        for (page in 0..3) {
            val settled = sectionLiquid(page.toFloat(), 4)
            assertEquals(page.toFloat(), settled.left)
            assertEquals(settled.left, settled.right)
            assertEquals(1f, settled.leftRadius)
            assertEquals(0f, settled.rightRadius)
            assertEquals(0f, settled.roundness)
        }
        val mid = sectionLiquid(1.5f, 4)
        assertEquals(1f, mid.roundness)
        assertTrue(mid.left < 1.1f && mid.right > 1.9f)
        assertEquals(mid.leftRadius, mid.rightRadius)
        val forward = sectionLiquid(1.25f, 4)
        val reverse = sectionLiquid(1.75f, 4)
        assertEquals(forward.leftRadius, reverse.rightRadius)
        assertEquals(forward.roundness, reverse.roundness)
        assertEquals(3f - forward.left, reverse.right)
        assertEquals(sectionLiquid(0f, 4), sectionLiquid(-0.02f, 4))
        assertEquals(sectionLiquid(3f, 4), sectionLiquid(3.02f, 4))
    }

    @Test
    fun shallowWindowsShareOneMeasuredRowHeightAcrossBrowseSections() {
        val standard = PosterCardSize.Standard
        val landscape = calculateAdaptiveGrid(640.dp, standard, 1.2f, 252.dp)
        assertEquals(2, landscape.columns)
        assertEquals(landscape.itemHeight, landscape.horizontalHeight)
        assertTrue(landscape.itemHeight < 110.dp)
        val larger = calculateAdaptiveGrid(640.dp, standard, 2f, 252.dp)
        assertTrue(larger.itemHeight > landscape.itemHeight)
        assertTrue(larger.columns < landscape.columns)
        assertEquals(null, calculateAdaptiveGrid(360.dp, standard, 1f, 720.dp).horizontalHeight)
        assertEquals(null, calculateAdaptiveGrid(900.dp, standard, 1f, 490.dp).horizontalHeight)
    }

    @Test
    fun foldAndRotationKeepTheRequestedEpisodeVisible() {
        for (anchor in listOf(0, 7, 8, 39, 130, 1180)) {
            for (width in listOf(384, 784, 584, 384, 1888)) {
                val page = episodeLayoutAtAnchor(width.dp, 1181, anchor, 1f)
                assertTrue(anchor in page.pageStart until page.pageEnd)
            }
        }
        assertTrue(useShelfTopTabs(616.dp, 816.dp))
        assertTrue(useShelfTopTabs(816.dp, 616.dp))
        assertTrue(!useShelfTopTabs(416.dp, 657.dp))
    }

    @Test
    fun fullWidthCatalogUsesBothPhoneColumnsAndAllSixTvColumns() {
        fun columns(width: Int) = calculateAdaptiveGrid(width.dp, PosterCardSize.Standard, 1f).columns
        assertEquals(2, columns(320))
        assertEquals(2, columns(410))
        assertEquals(6, columns(960))
    }

    @Test
    fun widerTextNeverAddsColumnsOrCutsOffTheLastEpisode() {
        for (width in listOf(240, 280, 320, 360, 412, 480, 600, 800, 960, 1280, 1920)) {
            for (size in PosterCardSize.entries) {
                var previous = Int.MAX_VALUE
                for (font in listOf(1f, 1.3f, 1.5f, 2f)) {
                    val layout = calculateAdaptiveGrid(width.dp, size, font)
                    assertTrue(layout.columns in 1..previous)
                    assertTrue(layout.itemHeight > 0.dp)
                    assertTrue(width.dp > layout.padding * 2f + 12.dp * (layout.columns - 1).toFloat())
                    previous = layout.columns
                }
            }
            for (font in listOf(1f, 1.3f, 1.5f, 2f)) {
                val last = episodeGridLayout(width.dp, 1181, Int.MAX_VALUE, font)
                assertEquals(1181, last.pageEnd)
                assertEquals(episodeCardHeight(last.compactCards, font), last.cardHeight)
                assertTrue(last.pageStart < last.pageEnd)
            }
        }
    }
}
