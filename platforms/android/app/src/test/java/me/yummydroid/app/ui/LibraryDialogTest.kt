package me.yummydroid.app.ui

import android.app.ActivityManager
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import me.yummydroid.app.AccountEditState
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class LibraryDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun tvRestoresVisitedTabsWithoutReloadingOrExposingHiddenPosters() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = checkNotNull(app.getSystemService(ActivityManager::class.java))
        shadowOf(manager).setMemoryClass(192)
        shadowOf(manager).setIsLowRamDevice(false)
        val requests = mutableListOf<Int>()
        val opened = mutableListOf<Long>()
        val state = YummyDroidUiState()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LibraryDialog(
                        state = state,
                        loadPage = { filters, offset, _ ->
                            requests.add(offset)
                            val id = if (filters.userMarks == setOf("4")) 2L else 1L
                            RepositoryContent(listOf(watchHistoryAnime(id)))
                        },
                        onOpenAnime = { opened.add(it) },
                        onDismiss = { error("Unexpected dismissal") },
                    )
                }
            }
        }

        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        repeat(2) {
            compose.onNodeWithText("Favorites").performClick()
            compose.onNodeWithText("Anime 2").assertIsDisplayed()
            compose.onNodeWithText("Anime 1").assertDoesNotExist()
            compose.onNodeWithText("All").performClick()
            compose.onNodeWithText("Anime 1").assertIsDisplayed()
            compose.onNodeWithText("Anime 2").assertDoesNotExist()
        }
        compose.onNodeWithText("Anime 1").performClick()
        compose.runOnIdle {
            assertEquals(listOf(0, 0), requests)
            assertEquals(listOf(1L), opened)
        }
    }

    @Test
    fun profileShortcutLoadsOnlyTheRequestedTabAndDoesNotLockTheLibraryToIt() {
        val requests = mutableListOf<Set<String>>()
        val state = YummyDroidUiState(auth = AuthUiState(profile = UserProfile(776, "Reader", "")))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LibraryDialog(
                        state = state, initialSection = LibrarySection.Favorites,
                        loadPage = { filters, _, _ ->
                            requests.add(filters.userMarks)
                            RepositoryContent(listOf(watchHistoryAnime(81)))
                        },
                        onOpenAnime = {}, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Favorites").assertIsSelected()
        compose.onNodeWithText("Anime 81").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(setOf("4")), requests) }
        compose.onNodeWithText("All").performScrollTo().performClick().assertIsSelected()
    }

    @Test
    fun openingDuringLoginWaitsForTheViewerAndTheLastSyncedEditReloadsTheOpenTab() {
        val edits = AccountEditState(listOf(OfflineAccountAction.Favorite(81, true)), loading = false)
        val ready = YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(776, "Reader", "")),
            accountEdits = edits,
        )
        val state = mutableStateOf(ready.copy(auth = ready.auth.copy(loading = true)))
        var requests = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAccountEdits provides state.value.accountEdits,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                YummyDroidTheme {
                    LibraryDialog(
                        state = state.value,
                        loadPage = { _, _, _ ->
                            requests++
                            RepositoryContent(if (requests == 1) emptyList() else listOf(watchHistoryAnime(81)))
                        },
                        onOpenAnime = {},
                        onDismiss = {},
                    )
                }
            }
        }
        compose.runOnIdle {
            assertEquals(0, requests)
            state.value = ready
        }
        compose.onNodeWithText("Add anime to a list or your favorites to see it here.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, requests)
            state.value = ready.copy(accountEdits = AccountEditState(loading = false))
        }
        // The empty page is visible while its disk write still delays the refresh.
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Anime 81").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Anime 81").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, requests) }
    }

    @Test
    fun returningFromDetailsRestoresFavoritesWithoutExposingHistoryTabs() {
        val state = YummyDroidUiState(
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(4), watchHistoryAnime(3))),
            historyProgress = mapOf(3L to watchHistoryProgress(3, 30, updatedAtMs = 1)),
        )
        val opened = mutableStateOf<Long?>(null)
        val requests = mutableListOf<Set<String>>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    val retained = rememberSaveableStateHolder()
                    if (opened.value == null) retained.SaveableStateProvider("profile") {
                        LibraryDialog(
                            state = state,
                            loadPage = { filters, _, _ ->
                                requests += filters.userMarks
                                val id = if (filters.userMarks == setOf("4")) 2L else 1L
                                RepositoryContent(listOf(watchHistoryAnime(id)))
                            },
                            onOpenAnime = { opened.value = it },
                            onDismiss = { error("Unexpected dismissal") },
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        compose.onNodeWithText("Favorites").performScrollTo().performClick()
        compose.onNodeWithText("Anime 2").performClick()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2L, opened.value)
            opened.value = null
        }
        compose.onNodeWithText("Favorites").assertIsSelected()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
        compose.onNodeWithText("Continue watching").assertDoesNotExist()
        compose.onNodeWithText("History").assertDoesNotExist()
        compose.onNodeWithContentDescription("Library actions").performClick()
        compose.onNodeWithText("All library tabs").performClick()
        compose.onNodeWithText("Continue watching").assertDoesNotExist()
        compose.onNodeWithText("History").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(setOf("0", "1", "2", "3", "4", "5"), setOf("4"), setOf("4")), requests)
        }
    }
}
