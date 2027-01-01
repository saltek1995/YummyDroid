package me.yummydroid.app.ui

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class AnimeListStatisticsDialogTest : RobolectricComposeFixture() {
    @Test
    fun retryRendersExplicitZeroAndChangingTitlesReplacesTheBreakdown() {
        val paths = CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            paths += request.url.encodedPath
            when (paths.size) {
                1 -> "{}"
                2 -> """[{"list_id":0,"count":0}]"""
                else -> """[{"list_id":4,"count":18},{"list_id":6,"count":9}]"""
            }
        })
        val animeId = mutableLongStateOf(42L)
        setEnglishContent {
            AnimeListStatisticsDialog(repository, animeId.longValue) {}
        }
        awaitDisplayedText("Retry")
        compose.onNodeWithText("Retry").performClick()
        awaitDisplayedText("Watching")
        compose.onNodeWithText("0").assertIsDisplayed()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.runOnIdle { animeId.longValue = 43L }
        awaitDisplayedText("Favorites")
        compose.onNodeWithText("Watching").assertDoesNotExist()
        compose.onNodeWithText("Subscriptions").assertIsDisplayed()
        compose.onNodeWithText("18").assertIsDisplayed()
        compose.onNodeWithText("9").assertIsDisplayed()
        assertEquals(listOf("/anime/42/lists", "/anime/42/lists", "/anime/43/lists"), paths.toList())
    }
}
