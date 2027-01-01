package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.ui.DetailsFocusBlock.Comments
import me.yummydroid.app.ui.DetailsFocusBlock.Recommendations
import me.yummydroid.app.ui.DetailsFocusBlock.RelatedAnime
import me.yummydroid.app.ui.DetailsFocusBlock.Screenshots

class TitleSectionsTest {
    @Test
    fun aFrameTriesItsOwnSmallRenditionOnceAndLeavesTheNextFrameAlone() {
        val first = ScreenshotSource("full", "small")
        val next = ScreenshotSource("full-2", "small-2")
        assertEquals("full", first.url)
        assertTrue(first.tryFallback())
        assertEquals("small", first.url)
        assertFalse(first.tryFallback())
        assertEquals("full-2", next.url)
    }

    @Test
    fun availabilityFiltersTheChosenOrderWithoutAddingActionsFromTheHeader() {
        assertEquals(listOf(Screenshots, RelatedAnime, Recommendations, Comments), defaultDetailsSectionOrder)
        val order = listOf(Comments, RelatedAnime, Recommendations, Screenshots)
        for (screenshots in listOf(false, true)) {
            for (related in listOf(false, true)) {
                for (online in listOf(false, true)) {
                    val availability = TitleSectionAvailability(screenshots, related, online, combinedFailure = false)
                    assertEquals(expectedSections(screenshots, related, online), availability.visibleIn(order))
                }
            }
        }
    }

    private fun expectedSections(screenshots: Boolean, related: Boolean, online: Boolean) = buildList {
        if (online) add(Comments)
        if (related) add(RelatedAnime)
        if (online) add(Recommendations)
        if (screenshots) add(Screenshots)
    }

    @Test
    fun aFailedCombinedRequestOffersOneRetryAtTheFirstOnlineSectionAndNoneOffline() {
        for (first in listOf(Comments, Recommendations)) {
            val last = if (first == Comments) Recommendations else Comments
            val order = listOf(Screenshots, first, RelatedAnime, last)
            val failed = TitleSectionAvailability(
                hasScreenshots = true, hasRelated = true, showOnline = true, combinedFailure = true,
            )
            assertEquals(
                listOf(Screenshots, first, RelatedAnime),
                failed.visibleIn(order),
            )
            assertEquals(
                listOf(Screenshots, RelatedAnime),
                failed.copy(showOnline = false).visibleIn(order),
            )
        }
    }
}
