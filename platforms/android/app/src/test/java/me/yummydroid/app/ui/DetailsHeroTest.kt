package me.yummydroid.app.ui

import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetailsHeroTest {
    @Test
    fun sideCameraReservesRoomAlongTheWholeDetailsColumn() {
        val camera = DpRect(852.dp, 184.dp, 900.dp, 229.dp)
        val normal = resolveDetailsHeroLayoutGeometry(900.dp, 540.dp)
        val belowPoster = camera.copy(top = 420.dp, bottom = 465.dp)
        for (cutout in listOf(camera, belowPoster)) {
            val safe = resolveDetailsHeroLayoutGeometry(900.dp, 540.dp, rightCutout = cutout)
            assertEquals(36.dp, safe.posterEndInset)
            assertEquals(normal.contentWidth - safe.posterEndInset, safe.contentWidth)
            assertEquals(cutout.left - 4.dp, safe.horizontalPadding + safe.contentWidth)
            assertEquals(safe.contentWidth * 0.31f, safe.posterWidth)
            assertTrue(safe.posterWidth <= normal.posterWidth)
        }
        val leftCamera = DpRect(0.dp, 200.dp, 32.dp, 244.dp)
        val both = resolveDetailsHeroLayoutGeometry(900.dp, 540.dp, leftCutout = leftCamera, rightCutout = belowPoster)
        assertEquals(leftCamera.right + 4.dp, both.horizontalPadding + both.posterStartInset)
        assertEquals(normal.contentWidth - both.posterStartInset - both.posterEndInset, both.contentWidth)
        assertEquals(camera.left - 4.dp, both.horizontalPadding + both.posterStartInset + both.contentWidth)
        val offscreen = camera.copy(top = 541.dp, bottom = 590.dp)
        assertEquals(normal, resolveDetailsHeroLayoutGeometry(900.dp, 540.dp, rightCutout = offscreen))
    }

    @Test
    fun topCameraMovesBothColumnsTogetherWithoutChangingTheirWidths() {
        val normal = resolveDetailsHeroLayoutGeometry(411.dp, 914.dp)
        for (camera in listOf(
            TopCutout(0.dp, 65.dp, 49.dp),
            TopCutout(187.dp, 232.dp, 49.dp),
            TopCutout(355.dp, 411.dp, 49.dp),
        )) {
            val layout = resolveDetailsHeroLayoutGeometry(411.dp, 914.dp, cutout = camera)
            assertEquals(normal.copy(topPadding = camera.bottom + 4.dp), layout)
        }
        val banner = resolveDetailsHeroLayoutGeometry(360.dp, 800.dp, hasArtwork = true)
        val withinBanner = TopCutout(152.dp, 208.dp, banner.topPadding - 8.dp)
        assertEquals(banner, resolveDetailsHeroLayoutGeometry(360.dp, 800.dp, cutout = withinBanner, hasArtwork = true))
        val notch = TopCutout(50.dp, 260.dp, 94.dp)
        val narrow = resolveDetailsHeroLayoutGeometry(320.dp, 680.dp, cutout = notch, hasArtwork = true, fontScale = 1.4f)
        assertEquals(98.dp, narrow.topPadding)
        assertTrue(narrow.contentWidth - narrow.posterWidth - narrow.gap >= 160.dp)
    }

    @Test
    fun shortLandscapeKeepsTheCoverCompactAtEveryFontScale() {
        for (scale in listOf(1f, 1.2f, 1.65f, 2f)) {
            val layout = resolveDetailsHeroLayoutGeometry(640.dp, 300.dp, fontScale = scale)
            assertTrue(layout.expanded && layout.compact)
            assertEquals(300.dp * 0.53f, layout.posterWidth)
            assertTrue(layout.topPadding + layout.posterWidth * 1.5f <= 300.dp - layout.verticalPadding)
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
        assertEquals(286.dp, geometry.posterWidth)
        assertEquals(568.dp * 0.31f, resolveDetailsHeroLayoutGeometry(600.dp, 540.dp).posterWidth)
        assertEquals(286.dp, resolveDetailsHeroLayoutGeometry(1920.dp, 1200.dp).posterWidth)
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
    fun portraitPhoneStillUsesMobileTitlesWhenBaseDensityReportsAWiderWindow() {
        fun geometry(television: Boolean) = resolveDetailsHeroLayoutGeometry(
            maxWidth = 476.dp,
            windowHeight = 900.dp,
            responsiveWidth = 1248.dp,
            responsiveHeight = 2363.dp,
            television = television,
        )

        assertTrue(geometry(television = false).mobilePortrait)
        assertFalse(geometry(television = true).mobilePortrait)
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
            DetailsHeroFocusIndex.EpisodesAction,
            DetailsHeroFocusIndex.MaterialsAction,
            DetailsHeroFocusIndex.Synopsis,
            DetailsHeroFocusIndex.Titles,
            DetailsHeroFocusIndex.GenresToggle,
            DetailsHeroFocusIndex.SynopsisBody,
            DetailsHeroFocusIndex.StudiosToggle,
            DetailsHeroFocusIndex.CreatorsToggle,
            DetailsHeroFocusIndex.ExtendedFacts,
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
