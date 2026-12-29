package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class AnimeListStatisticsDialogTest {
    @get:Rule val compose = createComposeRule()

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
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme { AnimeListStatisticsDialog(repository, animeId.longValue) {} }
            }
        }
        awaitText("Retry")
        compose.onNodeWithText("Retry").performClick()
        awaitText("Watching")
        compose.onNodeWithText("0").assertIsDisplayed()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.runOnIdle { animeId.longValue = 43L }
        awaitText("Favorites")
        compose.onNodeWithText("Watching").assertDoesNotExist()
        compose.onNodeWithText("Subscriptions").assertIsDisplayed()
        compose.onNodeWithText("18").assertIsDisplayed()
        compose.onNodeWithText("9").assertIsDisplayed()
        assertEquals(listOf("/anime/42/lists", "/anime/42/lists", "/anime/43/lists"), paths.toList())
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
