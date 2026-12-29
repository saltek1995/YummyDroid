package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlin.test.assertEquals
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.librarySectionCache
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class OfflineLibraryDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun disconnectKeepsVisitedRowsAndNeverRequestsOtherTabsOrHistoryFromTheNetwork() {
        val online = YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(842, "Viewer", "")),
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(88), watchHistoryAnime(89))),
            historyProgress = mapOf(88L to watchHistoryProgress(88, 1, updatedAtMs = 1)),
        )
        val state = mutableStateOf(online)
        val cache = RuntimeEnvironment.getApplication().librarySectionCache()
        val requests = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                YummyDroidTheme {
                    LibraryDialog(
                        state = state.value,
                        loadPage = { _, _, _ ->
                            requests += "page"
                            RepositoryContent(listOf(watchHistoryAnime(44)))
                        },
                        onOpenAnime = {},
                        onDismiss = {},
                    )
                }
            }
        }
        awaitText("Anime 44")
        compose.waitUntil(5_000) { cache.read(online.contentContext(), LibrarySection.All) != null }
        compose.runOnIdle { state.value = online.copy(networkUnavailable = true) }
        awaitText("Offline. Showing a saved copy of this section.")
        compose.onNodeWithText("History").assertDoesNotExist()
        compose.onNodeWithText("Anime 44").assertIsDisplayed()
        compose.onNodeWithText("Favorites").performScrollTo().performClick()
        val empty = "No titles in this section are saved for this profile."
        awaitText(empty)
        compose.onNodeWithText("Anime 44").assertDoesNotExist()
        compose.runOnIdle { state.value = online.copy(forcedOfflineMode = true) }
        compose.onNodeWithText("Continue watching").assertDoesNotExist()
        compose.onNodeWithText("History").performScrollTo().performClick()
        awaitText("Anime 88")
        compose.onNodeWithText("Anime 89").assertIsDisplayed()
        compose.onNodeWithContentDescription("Library actions").performClick()
        compose.onNodeWithText("Unfinished").performScrollTo().performClick()
        compose.runOnIdle { pressDialogBack() }
        awaitText("Anime 88")
        compose.onNodeWithText("Anime 89").assertDoesNotExist()
        compose.runOnIdle {
            state.value = YummyDroidUiState(
                auth = AuthUiState(profile = UserProfile(843, "Other viewer", "")),
                forcedOfflineMode = true,
            )
        }
        awaitText(empty)
        compose.onNodeWithText("Anime 44").assertDoesNotExist()
        compose.onNodeWithText("Anime 88").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("page"), requests) }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
