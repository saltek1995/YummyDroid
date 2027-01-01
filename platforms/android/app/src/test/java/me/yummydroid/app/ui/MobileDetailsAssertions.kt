package me.yummydroid.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal data class DetailsTestWindow(val width: Int, val height: Int, val tv: Boolean = false, val scale: Float = 1f)

internal class MobileDetailsAssertions(private val compose: ComposeTestRule) {
    fun control(label: String) = compose.onNodeWithContentDescription(label).assertHasClickAction()

    fun assertTitleBesidePoster(title: String, poster: DpRect): DpRect {
        val heading = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        assertEquals(poster.top, heading.top)
        assertTrue(heading.left >= poster.right + 8.dp, "Poster $poster, heading $heading")
        return heading
    }

    fun assertPlaybackRow(play: DpRect, episodes: DpRect, contentWidth: Int) {
        assertEquals(contentWidth.dp, episodes.right - play.left)
        assertEquals(8.dp, episodes.left - play.right)
        assertTrue(play.right - play.left > 120.dp)
        assertTrue(episodes.right - episodes.left >= 48.dp)
        assertTrue(play.bottom - play.top >= 48.dp && episodes.bottom - episodes.top >= 48.dp)
        assertTrue(abs((play.top + play.bottom - episodes.top - episodes.bottom).value) <= 1f)
    }

    fun assertStripBelowPlayback(
        play: DpRect,
        strip: List<DpRect>,
        episodes: DpRect? = null,
        rows: Int = 1,
    ) {
        val playbackEnd = episodes ?: play
        val gap = strip.minOf { it.top } - maxOf(play.bottom, playbackEnd.bottom)
        assertEquals(8.dp, gap, "Tools $strip")
        val columns = strip.size / rows
        val groups = strip.chunked(columns)
        assertEquals(rows, groups.size)
        for (row in groups) {
            assertEquals(play.left, row.first().left)
            assertEquals(playbackEnd.right, row.last().right)
            row.forEach { assertTrue(it.right - it.left >= 48.dp && it.bottom - it.top >= 48.dp) }
            row.zipWithNext { left, right ->
                assertTrue(abs((left.top + left.bottom - right.top - right.bottom).value) <= 1f)
                assertEquals(1.dp, right.left - left.right)
                // A one-pixel divider can leave an odd number of pixels for equally weighted cells.
                assertTrue(abs((left.right - left.left - right.right + right.left).value) <= 1f)
            }
        }
        groups.zipWithNext { first, second ->
            assertEquals(1.dp, second.minOf { it.top } - first.maxOf { it.bottom })
        }
    }

    private fun assertFullLabel(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val result = layouts.single()
        assertEquals(1, result.lineCount, label)
        assertTrue(!result.isLineEllipsized(0) && !result.hasVisualOverflow, "Clipped label: $label")
    }

    fun checkNarrowTitle(
        title: String, resume: String, poster: DpRect, heading: DpRect, play: DpRect, shortcut: DpRect,
    ) {
        compose.onNodeWithText(title).assertHasClickAction().performClick()
        val expanded = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        val moved = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        assertEquals(heading.top, expanded.top)
        assertEquals(poster.left, expanded.left)
        assertEquals(shortcut.right, expanded.right)
        assertEquals(poster.left, moved.left)
        assertTrue(moved.top >= expanded.bottom && moved.right == poster.right)
        val shiftedMetadata = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val shiftedPlay = compose.onNodeWithText(resume).getUnclippedBoundsInRoot()
        assertTrue(shiftedMetadata.top >= expanded.bottom && shiftedMetadata.left > moved.right)
        assertTrue(shiftedPlay.top >= maxOf(shiftedMetadata.bottom, moved.bottom) + 8.dp)
        compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(poster, compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot())
        assertEquals(play, compose.onNodeWithText(resume).getUnclippedBoundsInRoot())
    }

    fun checkWindow(window: DetailsTestWindow, card: DetailsHeroModel) {
        val poster = compose.onNodeWithContentDescription(card.details.title).getUnclippedBoundsInRoot()
        val heading = compose.onNodeWithText(card.details.title).getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText("Смотреть").assertHasClickAction().getUnclippedBoundsInRoot()
        val episodes = control("Серии").getUnclippedBoundsInRoot()
        val strip = listOf("Статус просмотра", "Добавить в любимые на сайте", "Скачать", "Поделиться").map {
            control(it).getUnclippedBoundsInRoot()
        }
        if (window.scale > 1f) {
            assertEquals(poster.left, year.left)
            assertTrue(year.top >= maxOf(heading.bottom, poster.bottom))
        } else {
            assertEquals(heading.left, year.left)
            assertTrue(year.top >= heading.bottom)
        }
        if (window.width == 360) {
            assertTitleBesidePoster(card.details.title, poster)
            assertPlaybackRow(play, episodes, 328)
            assertTrue(play.top - maxOf(poster.bottom, year.bottom) in 8.dp..18.dp)
            assertEquals(poster.left, play.left)
        } else {
            assertEquals(16.dp, heading.left)
            assertEquals(heading.left, year.left)
            assertEquals(heading.left, play.left)
            assertEquals(heading.top, poster.top)
            assertTrue(poster.left > maxOf(heading.right, year.right, play.right, episodes.right))
            assertTrue(abs((poster.bottom - poster.top - (poster.right - poster.left) * 1.5f).value) <= 1f)
            assertTrue(poster.right - poster.left <= 160.dp)
            assertPlaybackRow(play, episodes, minOf(352, window.width - 32))
            assertTrue(play.top - year.bottom in 8.dp..18.dp)
        }
        assertStripBelowPlayback(play, strip, episodes, rows = if (window.scale > 1f) 2 else 1)
        listOf("Статус", "Любимые", "Скачать", "Поделиться").forEach(::assertFullLabel)
        val overview = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
        if (window.width == 360) {
            assertEquals(poster.left, overview.left)
            assertTrue(overview.top >= maxOf(poster.bottom, strip.maxOf { it.bottom }))
        } else {
            assertEquals(play.left, overview.left)
            assertEquals(strip.maxOf { it.bottom }, poster.bottom)
            assertTrue(overview.top >= poster.bottom)
        }
        val body = compose.onNodeWithText(card.details.description).getUnclippedBoundsInRoot()
        assertEquals(overview.left, body.left)
        assertTrue(body.top >= overview.bottom)
    }

    fun checkSynopsisExpansion(
        long: String, more: String, less: String, watch: String, play: DpRect, last: DpRect,
    ): DpRect {
        val paragraph = compose.onNodeWithText(long, useUnmergedTree = true)
        fun body() = paragraph.getUnclippedBoundsInRoot()
        val collapsed = body()
        val disclosure = compose.onNodeWithText(more, useUnmergedTree = true)
        val preview = compose.onNodeWithText(long).assertHasClickAction().getUnclippedBoundsInRoot()
        assertEquals(preview, compose.onNodeWithText(more).assertHasClickAction().getUnclippedBoundsInRoot())
        assertTrue(compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot().bottom <= collapsed.top)
        assertEquals(play.left, preview.left)
        assertTrue(preview.right <= play.right && preview.bottom - collapsed.bottom >= 48.dp)
        assertEquals(play.left, collapsed.left)
        assertEquals(play.right, collapsed.right)
        assertTrue(collapsed.top >= last.bottom && disclosure.getUnclippedBoundsInRoot().top >= collapsed.bottom)
        paragraph.performTouchInput { click(percentOffset(0.95f, 0.2f)) }
        assertTrue(body().bottom > collapsed.bottom)
        compose.onNodeWithText(long).assertHasNoClickAction()
        paragraph.performTouchInput { click() }
        val collapse = compose.onNodeWithText(less).assertHasClickAction()
        assertTrue(collapse.getUnclippedBoundsInRoot().top >= body().bottom)
        assertEquals(play, compose.onNodeWithText(watch).getUnclippedBoundsInRoot())
        collapse.performClick()
        assertEquals(collapsed, body())
        disclosure.performTouchInput { click() }
        collapse.assertExists()
        return collapsed
    }
}
