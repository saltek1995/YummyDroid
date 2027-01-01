package me.yummydroid.app.ui

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.formatNotificationTimestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicProfileDialogTest : RobolectricComposeFixture() {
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
        showGuestProfile(repository)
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
        showGuestProfile(repository)
        awaitText("The account is blocked on the site.")
        compose.onNodeWithText("Save for offline reading").assertDoesNotExist()
    }

    private fun showGuestProfile(repository: YummyAnimeRepository) {
        setEnglishContent {
            CommunityPeople(repository, null, 7L, friends = false) { error("Unexpected dismissal") }
        }
    }
}
