package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeShelfActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun siteMenuOpensEachCatalogAndCommunityActionWithoutDuplicatingContinue() {
        val clicks = mutableListOf<SiteMenuAction>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    HomeShelfMenu(onSelect = { clicks.add(it) }, dismiss = {})
                }
            }
        }
        for (label in listOf("Continue watching", "Hide from Continue", "New episodes", "Library", "Downloads", "Schedule")) {
            compose.onNodeWithText(label).assertDoesNotExist()
        }
        for (label in listOf(
            "Home", "Recommendations", "Ongoing", "Announcements", "Top 100", "Random",
            "About us", "Videos", "Users", "News", "Reviews", "Collections",
        )) {
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        compose.runOnIdle { assertEquals(SiteMenuAction.entries.toList(), clicks) }
    }

    @Test
    fun retryAndRefreshUpcomingTitlesBeforeOpeningAnAnnouncement() {
        val title = Anime(
            id = 19, title = "Coming soon", description = "", posterUrl = "", animeUrl = "", year = null,
            rating = null, views = 0, status = "announced", type = "", genres = emptyList(), blockedIn = emptyList(),
        )
        var loads = 0
        var opened: Long? = null
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SiteCatalogDialog(
                        action = SiteMenuAction.Announcements,
                        load = { _, _ ->
                            when (++loads) {
                                1 -> error("fixture")
                                2 -> emptyList()
                                else -> listOf(title)
                            }
                        },
                        open = { opened = it },
                        dismiss = {},
                    )
                }
            }
        }
        awaitText("Could not load upcoming titles.")
        compose.assertCatalogPage("Announcements")
        compose.onNodeWithText("Retry").performClick()
        awaitText("No upcoming releases yet")
        compose.onNodeWithContentDescription("Refresh").performClick()
        awaitText("Coming soon")
        compose.assertCatalogPage("Announcements")
        compose.onNodeWithText("Coming soon").performClick()
        compose.runOnIdle { assertEquals(19L, opened) }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
