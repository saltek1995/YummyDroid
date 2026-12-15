package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.PosterCardSize

class AdaptiveCatalogTest {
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