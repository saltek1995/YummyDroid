package me.yummydroid.app.ui

import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetailsHeroTest {
    @Test
    fun sideCameraOnlyInsetsThePosterGroupIfItCanReachIt() {
        val camera = DpRect(852.dp, 184.dp, 900.dp, 229.dp)
        val normal = resolveDetailsHeroLayoutGeometry(900.dp, 540.dp)
        val side = resolveDetailsHeroLayoutGeometry(900.dp, 540.dp, rightCutout = camera)
        assertEquals(normal.copy(posterEndInset = 36.dp), side)
        val below = camera.copy(top = 420.dp, bottom = 460.dp)
        assertEquals(normal, resolveDetailsHeroLayoutGeometry(900.dp, 540.dp, rightCutout = below))
    }

    @Test
    fun titleAndPosterShareTheFirstLineWithTheCameraWhenTheyFit() {
        val centered = TopCutout(187.dp, 232.dp, 49.dp)
        val layout = resolveDetailsHeroLayoutGeometry(411.dp, 914.dp, cutout = centered)
        assertEquals(layout.verticalPadding, layout.topPadding)
        assertTrue(layout.horizontalPadding + layout.titleWidth < centered.left)
        assertTrue(411.dp - layout.horizontalPadding - layout.posterWidth > centered.right)
        assertTrue(layout.topPadding + layout.titleMinHeight >= centered.bottom)

        val corner = TopCutout(0.dp, 65.dp, 49.dp)
        val shifted = resolveDetailsHeroLayoutGeometry(411.dp, 914.dp, cutout = corner)
        assertEquals(shifted.verticalPadding, shifted.topPadding)
        assertTrue(shifted.horizontalPadding + shifted.titleStart > corner.right)
        val right = resolveDetailsHeroLayoutGeometry(411.dp, 914.dp, cutout = TopCutout(355.dp, 411.dp, 49.dp))
        assertEquals(right.verticalPadding, right.topPadding)
        assertEquals(0.dp, right.titleStart)
        assertEquals(53.dp, right.topPadding + right.posterTopInset)
        val wideNotch = TopCutout(50.dp, 260.dp, 45.dp)
        val narrow = resolveDetailsHeroLayoutGeometry(320.dp, 680.dp, cutout = wideNotch)
        assertEquals(49.dp, narrow.topPadding)
        assertEquals(0.dp, narrow.titleStart)
    }

    @Test
    fun shortLandscapeReservesRoomBelowThePosterForBothActions() {
        for (scale in listOf(1f, 1.2f, 1.65f, 2f)) {
            val layout = resolveDetailsHeroLayoutGeometry(640.dp, 300.dp, fontScale = scale)
            assertTrue(layout.expanded && layout.compact)
            assertTrue(layout.posterWidth >= 104.dp)
            val posterAndActions = layout.posterWidth * 1.5f + 8.dp + 48.dp
            assertTrue(layout.verticalPadding + posterAndActions <= 300.dp - 48.dp)
        }
    }

    @Test
    fun wideLayoutKeepsDesktopSpacingAndCappedPoster() {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = 1200.dp,
            windowHeight = 800.dp,
        )

        assertTrue(geometry.expanded)
        assertFalse(geometry.compact)
        assertEquals(16.dp, geometry.horizontalPadding)
        assertEquals(16.dp, geometry.verticalPadding)
        assertEquals(216.dp, geometry.posterWidth)
        assertEquals(1168.dp, geometry.contentWidth)
    }

    @Test
    fun shallowWideLayoutUsesCompactVerticalSpacing() {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = 1200.dp,
            windowHeight = 400.dp,
        )

        assertTrue(geometry.expanded)
        assertTrue(geometry.compact)
        assertEquals(12.dp, geometry.verticalPadding)
    }

    @Test
    fun phoneLayoutKeepsThumbnailBesideHeading() {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = 480.dp,
            windowHeight = 900.dp,
        )

        assertFalse(geometry.expanded)
        assertTrue(geometry.compact)
        assertEquals(16.dp, geometry.horizontalPadding)
        assertEquals(16.dp, geometry.verticalPadding)
        assertEquals(480.dp * 0.26f, geometry.posterWidth)
        assertEquals(448.dp, geometry.contentWidth)
    }

    @Test
    fun reducedScaleDoesNotTurnPortraitPhoneIntoWideLayout() {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = 840.dp,
            windowHeight = 1800.dp,
            responsiveWidth = 420.dp,
            responsiveHeight = 900.dp,
        )

        assertFalse(geometry.expanded)
        assertTrue(geometry.compact)
        assertEquals(132.dp, geometry.posterWidth)
    }

    @Test
    fun focusIndicesFitInsideHeroGraphAndDoNotCollide() {
        val fixedIndices = listOf(
            DetailsHeroFocusIndex.PrimaryAction,
            DetailsHeroFocusIndex.DownloadAction,
            DetailsHeroFocusIndex.ResetAction,
            DetailsHeroFocusIndex.RatingBadge,
            DetailsHeroFocusIndex.Poster,
            DetailsHeroFocusIndex.ShareAction,
            DetailsHeroFocusIndex.MarkStart,
            DetailsHeroFocusIndex.FactGenreStart,
            DetailsHeroFocusIndex.FactYear,
            DetailsHeroFocusIndex.FactStudioStart,
            DetailsHeroFocusIndex.FactCreatorStart,
        )

        assertEquals(fixedIndices.size, fixedIndices.distinct().size)
        assertTrue(fixedIndices.all { index -> index in 0 until DETAILS_HERO_FOCUS_GRAPH_SIZE })
    }

    @Test
    fun linkedFactLimitsFitTheirReservedFocusBands() {
        val compact = detailsHeroFactLimits(compact = true)
        val expanded = detailsHeroFactLimits(compact = false)

        assertEquals(DetailsHeroFactLimits(genres = 4, linkedOptions = 3, plainFacts = 5), compact)
        assertEquals(DetailsHeroFactLimits(genres = 8, linkedOptions = 6, plainFacts = 8), expanded)
        assertEquals(
            DetailsHeroFocusIndex.FactYear,
            DetailsHeroFocusIndex.FactGenreStart + expanded.genres,
        )
        assertEquals(
            DetailsHeroFocusIndex.FactCreatorStart,
            DetailsHeroFocusIndex.FactStudioStart + expanded.linkedOptions,
        )
        assertTrue(
            DetailsHeroFocusIndex.FactCreatorStart + expanded.linkedOptions <= DETAILS_HERO_FOCUS_GRAPH_SIZE,
        )
    }
}
