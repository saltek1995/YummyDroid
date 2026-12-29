package me.yummydroid.app.ui

import androidx.compose.ui.test.*
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerPopupStyleTest : ClientPlayerFixture() {
    @Test fun selectingAnotherSourceRetainsPositionAndClosingThePickerDoesNotExit() {
        show()
        clickOption("Source")
        compose.onNodeWithText("Mirror").performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf(mirror to 32_000L), selections)
        assertEquals(0, back)
        assertEquals(1, engineCount)
    }

    @Test fun downloadedAndOnlineCopiesAreDistinguishableAndKeepThePosition() {
        videos.value = listOf(local, current)
        show()
        clickOption("Source")
        compose.onNodeWithText("Downloaded").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf(local to 32_000L), selections)
    }

    @Test fun longEpisodeListKeepsTheSelectedEpisodeVisibleAndOpensTheRequestedOne() {
        val series = (1..180).map { current.copy(id = it.toLong(), episode = it.toString(), index = it) }
        videos.value = series
        show(series[140])
        clickOption("Episodes")
        compose.onNodeWithText("Episode 141").assertIsDisplayed()
        compose.onNodeWithText("Episode 142").assertIsDisplayed().performClick()
        assertEquals(listOf(series[141] to 0L), selections)
        assertTrue(seeks.isEmpty())
    }
}
