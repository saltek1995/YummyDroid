package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class HistoryCardTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun sourceKeysNeverReplaceTheVoiceAndSubtitleLabelsKeepTheirMeaning() {
        assertEquals(HistoryVoice("Луна", false), historyVoice("Player|Озвучка Луна"))
        assertEquals(HistoryVoice("Луна", false), historyVoice("Луна"))
        assertEquals(HistoryVoice("Субтитры Луна", true), historyVoice("Player|Субтитры Луна"))
        for (key in listOf("", "CVH", "CVH|", "CVH|Voice", "CVH|Kodik", "https://example.test/clip")) {
            assertNull(historyVoice(key), key)
        }
    }

    @Test
    fun compactAndWidePostersKeepProgressAndVoiceSeparateFromRatingsAndMarks() {
        val wide = mutableStateOf(false)
        val anime = watchHistoryAnime(1).copy(rating = 8.3, userRating = 9, views = 12_500_000)
        val progress = watchHistoryProgress(1, 2, "1234", 720_000, 1_440_000, 1).copy(groupKey = "CVH|Луна")
        lateinit var favorites: String
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Classic) {
                favorites = cardFavoritesLabel()
                CompositionLocalProvider(
                    LocalAnimeCardMarks provides mapOf(1L to UserAnimeMark(UserAnimeListMark.Watching, true)),
                    LocalHistoryProgress provides mapOf(1L to progress),
                ) {
                    Box(Modifier.width(if (wide.value) 276.dp else 112.dp).testTag("card")) {
                        AdaptiveAnimeCard(anime, anime.meta, null, focused = true, expanded = true)
                    }
                }
            }
        }
        fun textBounds(value: String) = compose.onNodeWithText(value, substring = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun badgeBounds(value: String) = compose.onNodeWithContentDescription(value)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for (larger in listOf(false, true)) {
            compose.runOnIdle { wide.value = larger }
            val card = compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
            val title = textBounds(anime.title)
            val episode = textBounds("Серия 1234")
            val time = textBounds("12:00")
            val duration = textBounds("24:00")
            val voice = textBounds("Луна")
            val track = badgeBounds("Просмотрено 50%")
            val rating = badgeBounds(ratingAccessibilityDescription("8.3", 9))
            val favorite = badgeBounds(favorites)
            assertTrue(maxOf(rating.bottom, favorite.bottom) <= title.top)
            assertTrue(title.bottom <= episode.top && episode.top <= time.top)
            assertTrue(time.top == duration.top && duration.right <= card.right)
            assertTrue(duration.bottom <= voice.top && voice.bottom < track.top)
            assertEquals(10f, track.left - card.left)
            assertEquals(10f, card.right - track.right)
            assertEquals(7f, card.bottom - track.bottom)
            assertEquals(4f, track.height)
            compose.onNodeWithText(anime.meta).assertDoesNotExist()
        }
    }

    @Test
    fun aFilmWithoutDurationShowsJustItsElapsedTimeAndNoInventedProgress() {
        val anime = watchHistoryAnime(1)
        val progress = watchHistoryProgress(1, 2, "", 3_670_000, 0, 1).copy(groupKey = "CVH|")
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Light) {
                CompositionLocalProvider(LocalHistoryProgress provides mapOf(1L to progress)) {
                    Box(Modifier.width(136.dp)) {
                        AdaptiveAnimeCard(anime, anime.meta, null, focused = false, expanded = false)
                    }
                }
            }
        }
        compose.onNodeWithText("1:01:10").assertIsDisplayed()
        compose.onNodeWithText("Серия", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Просмотрено", substring = true).assertDoesNotExist()
    }
}
