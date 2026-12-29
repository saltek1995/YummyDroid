package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class PublicProfileDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun guestSeesPublicStatisticsAndFriendsWithoutALocalSaveAction() {
        val calls = CopyOnWriteArrayList<String>()
        val api = profileNavigationApi { request ->
            calls += "${request.method} ${request.url.encodedPath}"
            check(request.header("Authorization") == null)
            """{"id":7,"nickname":"Alice","about":"Public description","days_online":123,
                "register_date":1600000000,"last_online":1700000000,"ids":{"tg_nickname":"contact"},
                "watches":{"sum":[{"spent_time":2345},{"spent_time":1360}],
                           "history":[{"ep_count":3},{"ep_count":5}]}}"""
        }
        val repository = YummyAnimeRepository(api = api)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    CommunityPeople(repository, null, 7L, friends = false) { error("Unexpected dismissal") }
                }
            }
        }
        awaitText("Public description")
        compose.onNodeWithText("Save for offline reading").assertDoesNotExist()
        compose.onNodeWithText("Friends").assertExists()
        val joined = compose.onNodeWithText("Joined · ${formatNotificationTimestamp(1_600_000_000)}")
            .getUnclippedBoundsInRoot()
        val recent = compose.onNodeWithText("Episodes in the last 180 days · 8").getUnclippedBoundsInRoot()
        compose.onNodeWithText("Consecutive days online · 123").assertExists()
        compose.onNodeWithText("Watch time · 1 h 1 min").assertExists()
        val friends = compose.onNodeWithText("Friends").getUnclippedBoundsInRoot()
        assertTrue(joined.bottom <= recent.top && recent.bottom <= friends.top)
        compose.onNodeWithText("contact").assertDoesNotExist()
        assertEquals(listOf("GET /users/id7"), calls.toList())
    }

    @Test
    fun bannedPublicProfileShowsTheSiteWarning() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            check(request.header("Authorization") == null)
            """{"id":7,"nickname":"Alice","banned":true,"days_online":123}"""
        })
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    CommunityPeople(repository, null, 7L, friends = false) { error("Unexpected dismissal") }
                }
            }
        }
        awaitText("The account is blocked on the site.")
        compose.onNodeWithText("Save for offline reading").assertDoesNotExist()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
