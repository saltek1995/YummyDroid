package me.yummydroid.app.ui

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.PosterCardSize

class AdaptiveCatalogTest {
    @Test
    fun nestedHeadersFitOnlyTheVisibleCommandsAroundTheCamera() {
        fun layout(width: Int, left: Int, right: Int, buttons: Int, offline: Boolean = false) =
            ClientToolbarLayout(
                width.dp, 800.dp, Density(1f), if (offline) 0 else 4,
                actions = ClientToolbarActions(
                    null, {}, {}, if (offline) null else ({}), offline = offline, nestedPage = true,
                    pageTools = if (buttons == 0) null else ShelfPageTools(
                        ShelfPageAction({}), leading = if (buttons == 2) ShelfPageAction({}) else null,
                    ),
                ),
                preferTopTabs = width >= 600,
                obstacles = listOf(DpRect(left.dp, 0.dp, right.dp, 44.dp)),
            )
        for (buttons in 0..2) {
            val phone = layout(360, 160, 200, buttons)
            assertEquals(0.dp, phone.topInset)
            assertEquals(null, phone.scrollWidth)
            assertTrue(phone.showCaption && phone.hideSearch)
            assertFalse(phone.expandedSearch || phone.captionAfterFirst)
            // A fifth action requires reclaiming the outer margins for the third trailing slot.
            assertEquals(if (buttons == 0) 1 else 2, phone.split?.beforeCamera)
            assertEquals(0.dp, layout(411, 0, 40, buttons).topInset)
            assertEquals(0.dp, layout(411, 371, 411, buttons).topInset)
            assertEquals(0.dp, layout(360, 160, 200, buttons, offline = true).topInset)
        }
        val caption = layout(411, 187, 232, 0)
        assertEquals(187.dp - caption.start - 4.dp, caption.split?.captionWidth)
        val tight = layout(290, 117, 125, 1)
        assertEquals(1, tight.split?.beforeCamera)
        assertEquals(null, tight.scrollWidth)
        val wide = layout(840, 78, 118, 2)
        assertTrue(wide.topTabs)
        assertEquals(1, wide.split?.sectionGap?.before)
        assertEquals(0.dp, wide.topInset)
        assertEquals(44.dp, layout(320, 60, 250, 2).topInset)
    }

    @Test
    fun nestedHeadersUseTheFullCaptionAndScrollOnlyWhenRealCommandsOverflow() {
        val actions = ClientToolbarActions(
            null, {}, {}, {}, nestedPage = true, pageTools = ShelfPageTools(ShelfPageAction({})),
        )
        fun phone(width: Int) = ClientToolbarLayout(width.dp, 600.dp, Density(1f), 4, actions, preferTopTabs = false)
        assertEquals(null, phone(250).scrollWidth)
        assertEquals(ToolbarTarget * 4 + 40.dp, phone(240).scrollWidth)
        val camera = TopCutout(160.dp, 200.dp, 44.dp)
        assertEquals(ToolbarSplit(captionWidth = 144.dp),
            camera.splitToolbar(360.dp, 12.dp, tools = 0, withCaption = true))
        assertEquals(ToolbarSplit(captionWidth = 184.dp, captionAtEnd = true),
            camera.splitToolbar(400.dp, 12.dp, tools = 0, withCaption = true))
    }

    @Test
    fun windowControlsLeaveTheStartOfTheTitleFreeForDragging() {
        fun desktop(visible: Boolean) = ClientToolbarLayout(
            460.dp, 320.dp, Density(1f), 4,
            ClientToolbarActions(null, {}, {}, {}, nestedPage = true, visible = visible), controlCount = 3,
        )
        assertFalse(desktop(true).separateControls)
        val title = desktop(false)
        assertEquals(0.dp, title.start)
        assertEquals(0, title.sections)
        assertEquals(windowControlPitch(460.dp), title.controlPitch)
        assertTrue(title.showCaption && !title.separateControls)
    }

    @Test
    fun visibleToolbarPlatesLineUpWithTheResponsivePosterGrid() {
        for (width in listOf(320, 360, 600, 960, 1280, 1920)) {
            val gutter = calculateAdaptiveGrid(width.dp, PosterCardSize.Standard, 1f).padding
            for (pitch in listOf(ToolbarTarget, 50.dp, toolbarPitch(width.dp))) {
                val inset = toolbarEdgePadding(gutter, pitch)
                assertTrue(inset >= 0.dp)
                assertEquals(gutter, inset + (pitch - SectionButtonSize) / 2)
            }
        }
    }

    @Test
    fun retainedPagesKeepTheirOwnSearchInsetsDuringTabSwitches() {
        for (topTabs in listOf(true, false)) {
            val base = shelfInsets(topTabs, true, false, 12.dp, 8.dp, 17.dp)
            val search = shelfInsets(topTabs, true, true, 12.dp, 8.dp, 17.dp)
            for (section in BrowseSection.entries) {
                val catalog = pageShelfInsets(base, section, "Ветер", " ")
                val history = pageShelfInsets(base, section, "", "Маяк")
                assertEquals(if (section == BrowseSection.Catalog) search else base, catalog)
                assertEquals(if (section == BrowseSection.History) search else base, history)
            }
        }
    }

    @Test
    fun phoneToolbarAvoidsTheCameraWithoutReservingAnEntireStatusBar() {
        val center = TopCutout(187.dp, 232.dp, 49.dp)
        assertEquals(2, center.splitToolbar(411.dp, 16.dp, tools = 5)?.beforeCamera)
        assertEquals(1, center.splitToolbar(411.dp, 16.dp, tools = 4)?.beforeCamera)
        assertEquals(0, center.splitToolbar(411.dp, 16.dp, tools = 3)?.beforeCamera)
        assertEquals(0, center.splitToolbar(411.dp, 16.dp, tools = 2)?.beforeCamera)
        val narrow = TopCutout(140.dp, 180.dp, 40.dp)
        assertEquals(ToolbarSplit(2), narrow.splitToolbar(320.dp, 12.dp, tools = 4))
        assertEquals(null, narrow.splitToolbar(320.dp, 12.dp, tools = 5))
        assertEquals(ToolbarSplit(start = 48.dp), TopCutout(0.dp, 60.dp, 49.dp).splitToolbar(390.dp, 16.dp, tools = 5))
        assertEquals(ToolbarSplit(end = 48.dp), TopCutout(330.dp, 390.dp, 49.dp).splitToolbar(390.dp, 16.dp, tools = 5))
    }

    @Test
    fun wideToolbarUsesTheGapBetweenGroupsAndOnlyShortensTheCaptionWhenNeeded() {
        val centered = TopCutout(425.dp, 475.dp, 44.dp)
        val normal = centered.splitToolbar(900.dp, 16.dp, tools = 5, sections = 4)
        assertEquals(ToolbarSplit(captionWidth = 157.dp), normal)
        val tight = TopCutout(316.dp, 364.dp, 44.dp).splitToolbar(680.dp, 16.dp, tools = 5, sections = 4)
        assertEquals(ToolbarSplit(captionWidth = 88.dp), tight)
        val corner = TopCutout(8.dp, 48.dp, 44.dp)
        assertEquals(ToolbarSplit(start = 36.dp), corner.splitToolbar(900.dp, 16.dp, tools = 5, sections = 4))
        val inner = TopCutout(601.dp, 641.dp, 44.dp)
        assertEquals(2, inner.splitToolbar(840.dp, 16.dp, tools = 5, sections = 4)?.beforeCamera)
        assertEquals(1, inner.splitToolbar(840.dp, 16.dp, tools = 4, sections = 4)?.beforeCamera)
    }

    @Test
    fun offCentreCameraDoesNotCostAnExtraButtonSlotOrLowerTheRow() {
        val density = Density(2.625f)
        with(density) {
            val width = 1950.toDp()
            val camera = DpRect(431.toDp(), 0.dp, 534.toDp(), 112.toDp())
            val actions = ClientToolbarActions(null, {}, {}, {})
            fun layout(obstacle: DpRect) = ClientToolbarLayout(
                width, 2100.toDp(), density, 4, actions, obstacles = listOf(obstacle),
            )
            val toolbar = layout(camera)
            val gap = requireNotNull(toolbar.split?.sectionGap)
            assertTrue(toolbar.topTabs)
            assertEquals(0.dp, toolbar.topInset)
            assertEquals(3, gap.before)
            assertTrue(toolbar.pitch >= ToolbarTarget)
            assertTrue(gap.width <= camera.right - camera.left + 10.dp)
            val last = toolbar.start + toolbar.pitch * gap.before
            assertTrue(last - (toolbar.pitch - ToolbarTarget) / 2 <= camera.left)
            assertTrue(last + gap.width >= camera.right)
            val mirrored = layout(DpRect(width - camera.right, 0.dp, width - camera.left, camera.bottom))
            assertEquals(0.dp, mirrored.topInset)
            assertEquals(2, mirrored.split?.beforeCamera)
            assertEquals(toolbar.pitch, mirrored.pitch)
        }
    }

    @Test
    fun broadNotchMovesTheControlsAndTheListByTheSameInset() {
        val notch = TopCutout(60.dp, 250.dp, 42.dp)
        assertEquals(null, notch.splitToolbar(320.dp, 12.dp, tools = 5))
        assertEquals(98.dp, shelfInsets(false, true, false, notch.bottom).calculateTopPadding())
        assertEquals(146.dp, shelfInsets(false, true, true, notch.bottom).calculateTopPadding())
    }

    @Test
    fun floatingControlsReserveOnlyVisibleRowsAtTheEndsOfTheList() {
        val phone = shelfInsets(topTabs = false, showSections = true, hasQuery = false)
        assertEquals(56.dp, phone.calculateTopPadding())
        assertEquals(68.dp, phone.calculateBottomPadding())
        val search = shelfInsets(topTabs = true, showSections = true, hasQuery = true)
        assertEquals(108.dp, search.calculateTopPadding())
        assertEquals(BrowseGridVerticalGap, ToolbarPlateInset + ToolbarBottomPadding + BrowseGridTopContentPadding)
        assertEquals(0.dp, search.calculateBottomPadding())
        assertEquals(0.dp, shelfInsets(false, false, false).calculateBottomPadding())
    }

    @Test
    fun sectionCaptionsReserveSpaceOnlyWhenVisible() {
        assertTrue(shelfSectionCaptionsFit(320.dp, 568.dp, 4, 1f))
        assertTrue(shelfSectionCaptionsFit(412.dp, 900.dp, 4, 1.4f))
        assertFalse(shelfSectionCaptionsFit(320.dp, 640.dp, 4, 1.4f))
        assertFalse(shelfSectionCaptionsFit(640.dp, 280.dp, 4, 1f))
        assertFalse(shelfSectionCaptionsFit(360.dp, 800.dp, 1, 1f))
        val labeled = shelfInsets(false, true, false, bottomInset = 12.dp, captionHeight = 17.dp)
        assertEquals(97.dp, labeled.calculateBottomPadding())
        assertEquals(0.dp, shelfInsets(true, true, false, captionHeight = 17.dp).calculateBottomPadding())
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
    fun posterGeometryUsesTheAvailableWidthAtEveryTextScale() {
        for (font in listOf(1f, 1.2f, 1.5f, 2f)) {
            for (size in PosterCardSize.entries) {
                val grid = calculateAdaptiveGrid(640.dp, size, font, 240.dp)
                val width = (640.dp - grid.padding * 2 - CatalogGridGap * (grid.columns - 1)) / grid.columns
                assertEquals(width.value * 1.5f, grid.itemHeight.value, 0.001f)
                if (font == 1f) assertTrue(grid.itemHeight + CatalogGridGap * 2 <= 240.dp)
            }
        }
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
    fun everySizeStepChangesThePosterAndPreservesBothEdges() {
        for (height in listOf(160, 240, 460, 1200)) for (width in 240..4096) {
            for (font in listOf(0.85f, 1f, 1.15f, 1.3f, 1.65f, 2f)) {
                assertPosterSizes(width, height, font)
            }
        }
    }

    private fun assertPosterSizes(width: Int, height: Int, font: Float) {
        fun grid(size: PosterCardSize) = calculateAdaptiveGrid(width.dp, size, font, height.dp)
        val compact = grid(PosterCardSize.Compact)
        val normal = grid(PosterCardSize.Standard)
        val large = grid(PosterCardSize.Large)
        val info = "$width × $height dp at $font"
        assertTrue(compact.itemHeight < normal.itemHeight && normal.itemHeight < large.itemHeight, info)
        assertTrue(compact.columns > normal.columns && normal.columns > large.columns, info)
        for (layout in listOf(compact, normal, large)) {
            assertTrue(layout.columns >= 1, info)
            assertEquals(normal.padding, layout.padding, info)
            val poster = layout.itemHeight * AnimeCardPosterAspectRatio
            val row = poster * layout.columns + CatalogGridGap * (layout.columns - 1)
            assertEquals(width.toFloat(), (row + layout.padding * 2).value, 0.001f, info)
        }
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
