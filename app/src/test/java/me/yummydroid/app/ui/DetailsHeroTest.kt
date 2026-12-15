package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetailsHeroTest {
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
        assertEquals(geometry.posterWidth, geometry.markMaxWidth)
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
    fun phoneLayoutKeepsThumbnailBesideHeadingAndFullWidthMarks() {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = 480.dp,
            windowHeight = 900.dp,
        )

        assertFalse(geometry.expanded)
        assertTrue(geometry.compact)
        assertEquals(16.dp, geometry.horizontalPadding)
        assertEquals(16.dp, geometry.verticalPadding)
        assertEquals(480.dp * 0.26f, geometry.posterWidth)
        assertEquals(448.dp, geometry.markMaxWidth)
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
