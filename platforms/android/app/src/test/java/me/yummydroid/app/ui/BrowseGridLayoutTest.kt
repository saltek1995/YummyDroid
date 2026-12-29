package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.PagingUiState

class BrowseGridLayoutTest {
    @Test
    fun posterSizeFollowsVisibleHeightAndBoundsSpeculativeDecodesOnSmallHeaps() {
        assertEquals(192, gridPosterWidthPx(288f))
        assertEquals(320, gridPosterWidthPx(480f))
        assertEquals(640, gridPosterWidthPx(900f))
        assertEquals(1152, gridPosterWidthPx(2700f))
        val cache = 16 * 1024 * 1024
        assertEquals(13, posterPrefetchLimit(320, cache))
        assertEquals(3, posterPrefetchLimit(640, cache))
        assertEquals(1, posterPrefetchLimit(1152, cache))
    }

    @Test
    fun posterPrefetchKeepsOneScreenAheadForPhoneAndTvGeometry() {
        assertEquals(6..11, browsePosterPrefetchRange(5, 2, 640, 244))
        assertEquals(12..23, browsePosterPrefetchRange(11, 4, 960, 350))
        assertEquals(4..7, browsePosterPrefetchRange(3, 1, 960, 280))
    }

    @Test
    fun posterPrefetchSignalsTheMissingNextPageAndHandlesIncompleteLayout() {
        // The range extends past loaded data so the catalog can request its next API page.
        assertEquals(30..41, browsePosterPrefetchRange(29, 4, 960, 350))
        assertEquals(IntRange.EMPTY, browsePosterPrefetchRange(-1, 4, 960, 350))
        assertEquals(IntRange.EMPTY, browsePosterPrefetchRange(0, 0, 960, 350))
        assertEquals(IntRange.EMPTY, browsePosterPrefetchRange(0, 4, 0, 350))
        assertEquals(IntRange.EMPTY, browsePosterPrefetchRange(0, 4, 960, 0))
    }

    @Test
    fun pagingErrorRoutesDownToRetryWithoutStartingAnotherRequest() {
        assertEquals(
            BrowsePagingEdgeAction.FocusRetry,
            browsePagingEdgeAction(
                direction = VisualGridDirection.Down,
                paging = PagingUiState(canLoadMore = false, error = "failed"),
            ),
        )
        assertEquals(
            BrowsePagingEdgeAction.Consume,
            browsePagingEdgeAction(
                direction = VisualGridDirection.Down,
                paging = PagingUiState(canLoadMore = true, isLoadingMore = true),
            ),
        )
        assertEquals(
            BrowsePagingEdgeAction.RequestMore,
            browsePagingEdgeAction(
                direction = VisualGridDirection.Down,
                paging = PagingUiState(canLoadMore = true),
            ),
        )
    }

    @Test
    fun catalogKeepsTheSameInsetsAndFitsMorePostersOnWideScreens() {
        fun padding(width: Int) = calculateAdaptiveGrid(width.dp, me.yummydroid.app.data.PosterCardSize.Standard, 1f).padding
        assertEquals(12.dp, padding(320))
        assertEquals(16.dp, padding(720))
        assertEquals(16.dp, padding(1920))
        for (width in listOf(1280, 1440, 1536, 1920, 2560, 3840)) {
            val grid = calculateAdaptiveGrid(width.dp, me.yummydroid.app.data.PosterCardSize.Standard, 1f)
            assertEquals(16.dp, grid.padding)
            val poster = grid.itemHeight * AnimeCardPosterAspectRatio
            assertTrue(poster in 136.dp..192.dp)
            assertEquals(width.toFloat(), (grid.padding * 2 + poster * grid.columns +
                CatalogGridGap * (grid.columns - 1)).value, absoluteTolerance = 0.001f)
        }
    }

    @Test
    fun itemHeightUsesAvailableWidthAndPosterAspectRatio() {
        assertEquals(
            237.dp,
            browseGridItemHeight(
                maxWidth = 360.dp,
                columns = 2,
                horizontalPadding = 16.dp,
            ),
        )
        assertEquals(
            547.2f,
            browseGridItemHeight(
                maxWidth = 1920.dp,
                columns = 5,
                horizontalPadding = 24.dp,
            ).value,
            absoluteTolerance = 0.001f,
        )
    }

    @Test
    fun invalidGridGeometryHasZeroItemHeight() {
        assertEquals(0.dp, browseGridItemHeight(360.dp, columns = 0, horizontalPadding = 16.dp))
        assertEquals(0.dp, browseGridItemHeight(0.dp, columns = 2, horizontalPadding = 16.dp))
    }

    @Test
    fun focusedCardTopInsetPreservesPhonePaddingAndTvChromeProtection() {
        assertEquals(0.dp, browseGridFocusedCardTopInset(contentTopPadding = 0.dp, maxWidth = 1920.dp))
        assertEquals(100.dp, browseGridFocusedCardTopInset(contentTopPadding = 100.dp, maxWidth = 360.dp))
        assertEquals(76.dp, browseGridFocusedCardTopInset(contentTopPadding = 64.dp, maxWidth = 1920.dp))
        assertEquals(112.dp, browseGridFocusedCardTopInset(contentTopPadding = 112.dp, maxWidth = 1920.dp))
    }

    @Test
    fun lastRowOnlyGetsCenteringSpaceWithDirectionalNavigation() {
        fun bottomPadding(touch: Boolean) = browseGridFocusedCardBottomPadding(
            touch = touch,
            maxHeight = 800.dp,
            itemHeight = 237.dp,
            topInset = 56.dp,
            bottomInset = 88.dp,
            basePadding = 88.dp,
        )
        assertEquals(88.dp, bottomPadding(touch = true))
        assertEquals(297.5.dp, bottomPadding(touch = false))
    }

    @Test
    fun bottomPaddingCentersLastCardInsideProtectedViewport() {
        assertEquals(
            211.5.dp,
            browseGridFocusedCardBottomPadding(
                touch = false,
                maxHeight = 640.dp,
                itemHeight = 237.dp,
                topInset = 0.dp,
                bottomInset = 20.dp,
                basePadding = 44.dp,
            ),
        )
    }

    @Test
    fun invalidViewportKeepsExistingBottomPadding() {
        assertEquals(
            44.dp,
            browseGridFocusedCardBottomPadding(
                touch = false,
                maxHeight = 0.dp,
                itemHeight = 237.dp,
                topInset = 0.dp,
                bottomInset = 20.dp,
                basePadding = 44.dp,
            ),
        )
    }
}
