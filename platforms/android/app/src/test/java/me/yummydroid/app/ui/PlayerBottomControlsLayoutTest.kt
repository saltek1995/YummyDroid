package me.yummydroid.app.ui

import androidx.compose.ui.test.*
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.withOfflineFile
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerBottomControlsLayoutTest : ClientPlayerFixture() {
    @Test fun toolsStayReachableAfterResizingWhilePaused() {
        show()
        for ((w, h) in listOf(320 to 640, 740 to 320, 380 to 700)) {
            compose.runOnIdle { dimensions.value = w to h }
            val play = button("Play or pause").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            if (w < 480) {
                button("More").assertIsDisplayed().assertIsEnabled()
                if (w == 320) {
                    button("Episodes").assertDoesNotExist()
                } else {
                    val episodes = button("Episodes").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    val next = button("Next episode").fetchSemanticsNode().boundsInRoot
                    assertTrue(next.right <= episodes.left + 1f)
                    assertTrue(play.center.x < compose.onRoot().fetchSemanticsNode().boundsInRoot.center.x)
                }
                for (label in listOf("Voice", "Source", "Speed", "Subtitles", "Player volume", "PiP")) {
                    button(label).assertDoesNotExist()
                }
            } else {
                val episodes = button("Episodes").assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
                val next = button("Next episode").fetchSemanticsNode().boundsInRoot
                button("More").assertDoesNotExist()
                val pip = button("PiP").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(next.right <= episodes.left + 1f && episodes.right <= pip.left + 1f)
            }
            clickOption("Subtitles")
            compose.onNode(isPopup()).assertDoesNotExist()
            assertEquals(play, button("Play or pause").assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        }
        assertEquals(3, subtitleOpens)
        assertEquals(1, engineCount)
    }

    @Test fun wideningAnOpenMenuMovesEachToolIntoTheRowOnlyOnce() {
        videos.value = listOf(first, current, next)
        show()
        button("More").performClick()
        compose.onNode(isPopup()).assertIsDisplayed()
        compose.runOnIdle { dimensions.value = 860 to 420 }
        compose.onNode(isPopup()).assertDoesNotExist()
        button("More").assertDoesNotExist()
        for (label in listOf("Episodes", "Subtitles", "Speed", "Player volume", "PiP")) {
            button(label).assertIsDisplayed().assertIsEnabled()
        }
        button("Subtitles").performClick()
        assertEquals(1, subtitleOpens)
        compose.runOnIdle { dimensions.value = 360 to 640 }
        button("More").assertIsDisplayed()
        compose.onNode(isPopup()).assertDoesNotExist()
        assertEquals(1, engineCount)
    }

    @Test fun noSourceOrVoiceSelectorWithoutAlternatives() {
        videos.value = listOf(current, next)
        show()
        button("More").performClick()
        button("Source").assertDoesNotExist()
        button("Voice").assertDoesNotExist()
        button("Episodes").assertIsDisplayed()
        compose.runOnIdle { videos.value = videos.value + listOf(voice, mirror) }
        button("Source").assertIsDisplayed()
        button("Voice").assertIsDisplayed()
        assertEquals(1, engineCount)
    }

    @Test fun downloadedEpisodeDoesNotOfferInternetSourcesWhenOffline() {
        val savedFirst = first.copy(localPlaybackUrl = "file:///first.mp4")
        videos.value = listOf(savedFirst, local, current, mirror, next)
        show(local, offlineOnly = true)
        button("More").performClick()
        button("Episodes").assertIsDisplayed().assertIsEnabled()
        button("Source").assertDoesNotExist()
        button("Voice").assertDoesNotExist()
        button("Play or pause").assertIsDisplayed()
    }

    @Test fun offlineQualityPopupOffersEverySavedHeightAndOpensTheChosenFile() {
        val low = current.withOfflineFile(OfflineVideoFile("file:///720.mp4", qualityTitle = "720p"))
        val high = current.withOfflineFile(OfflineVideoFile("file:///1080.mp4", qualityTitle = "1080p"))
        videos.value = listOf(high, low, mirror, next)
        show(low, offlineOnly = true)
        clickOption("Quality")
        compose.onNodeWithText("720p • Downloaded").assertIsDisplayed()
        compose.onNodeWithText("1080p • Downloaded").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(PreferredQuality.P1080), requestedQualities)
            assertEquals(listOf(high to 32_000L), selections)
        }
    }
}
