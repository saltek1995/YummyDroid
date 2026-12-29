package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import me.yummydroid.app.HomeContinueStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h640dp-mdpi")
class SiteNavigationContractTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun menuHasOneRoutePerDestinationAndRespectsSelectionLimits() {
        val routes = SiteMenuAction.entries.map { it.path }
        assertEquals(
            listOf(
                "/", "/catalog/recommendations", "/catalog/ongoing", "/catalog/announces",
                "/catalog/top", "/catalog/random", "/pages/about-yummy", "/bloggers/videos",
                "/users", "/posts", "/reviews", "/catalog/collection",
            ),
            routes,
        )
        val areas = SiteMenuAction.entries.mapNotNull { it.publicArea }
        assertEquals(
            listOf(ProfileArea.Bloggers, ProfileArea.People, ProfileArea.News, ProfileArea.Reviews, ProfileArea.Collections),
            areas,
        )
        assertEquals(4, SiteMenuAction.Top.query(96, 24).limit)
        assertEquals(0, SiteMenuAction.Top.query(100, 24).limit)
        assertEquals(1, SiteMenuAction.Random.query(0, 24).limit)
        assertEquals(0, SiteMenuAction.Random.query(1, 24).limit)
    }

    @Test
    fun hidingAndRestoringTheBannerDoesNotStartPlaybackOrChangeAnotherViewer() {
        val storage = HomeContinueStorage(ApplicationProvider.getApplicationContext<android.content.Context>())
        val progress = watchHistoryProgress(1, 11, updatedAtMs = 123L)
        storage.hide(null, progress.copy(updatedAtMs = 99L))
        var played = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalViewerId provides 42L,
            ) {
                YummyDroidTheme {
                    Column {
                        HomeShelfHeader(progress, false, remember { FocusRequester() }, { false }, { true }) { played++ }
                        HiddenContinueSettings(storage)
                    }
                }
            }
        }
        val restore = "Restore last title to Continue"
        compose.onNodeWithText(restore).assertDoesNotExist()
        compose.onNodeWithContentDescription("Hide from Continue").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(restore).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(mapOf(1L to 123L), storage.read(42L))
        compose.onNodeWithText(restore).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(restore).fetchSemanticsNodes().isEmpty() }
        assertTrue(storage.read(42L).isEmpty())
        assertEquals(mapOf(1L to 99L), storage.read(null))
        assertEquals(0, played)
    }
}
