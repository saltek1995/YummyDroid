package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.isolatedAuthContext

@RunWith(AndroidJUnit4::class)
class CommunityPeopleDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun explicitSearchSkipsThePauseAndDoesNotRepeatOrReviveAnOlderQuery() {
        val requests = CopyOnWriteArrayList<String>()
        showPeople { route ->
            requests += route
            """{"items":[{"id":7,"nickname":"Alice"}]}"""
        }
        val field = compose.onNode(hasSetTextAction())
        compose.mainClock.autoAdvance = false
        try {
            field.performTextInput("Other")
            compose.mainClock.advanceTimeBy(100)
            field.performTextReplacement("Ali")
            compose.mainClock.advanceTimeBy(100)
            assertTrue(requests.isEmpty())
            field.performImeAction()
            compose.mainClock.advanceTimeBy(64)
            compose.waitUntil(timeoutMillis = 5_000) { requests.isNotEmpty() }
            field.performImeAction()
            compose.mainClock.advanceTimeBy(500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        waitFor("Alice")
        assertEquals(listOf("GET /users"), requests.toList())
    }

    @Test
    fun visitorSearchOpensPublicProfileAndRestoresResultsAfterBrowsingFriends() {
        val requests = CopyOnWriteArrayList<String>()
        showPeople { route ->
            requests += route
            when (route) {
                "GET /users" -> """{"items":[{"id":7,"nickname":"Alice"}]}"""
                "GET /users/id7" -> """{"id":7,"nickname":"Alice","about":"Hello"}"""
                "GET /users/7/friends/friends" -> """[{"id":9,"nickname":"Bob"}]"""
                else -> error("Unexpected request")
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("Ali")
        waitFor("Alice")
        compose.onNodeWithText("Alice").performClick()
        waitFor("Hello")
        compose.onNodeWithText("Message").assertDoesNotExist()
        compose.onNodeWithText("Add friend").assertDoesNotExist()
        compose.onNodeWithText("Save for offline reading").assertDoesNotExist()
        compose.onNodeWithText("Friends").performClick()
        waitFor("Bob")
        compose.onNodeWithText("Bob").pressDialogBack()
        waitFor("Hello")
        compose.onNodeWithText("Hello").pressDialogBack()
        waitFor("Alice")
        compose.onNodeWithText("Ali").assertExists()
        assertEquals(1, requests.count { it == "GET /users" })
    }

    @Test
    fun profileShowsWorkActionsAndFetchesOnlyTheRequestedStatistics() {
        val requests = CopyOnWriteArrayList<String>()
        showPeople(initialUserId = 7L) { route ->
            requests += route
            when (route) {
                "GET /users/id7" -> """{"id":7,"nickname":"Alice"}"""
                "GET /users/7/stats/genres" -> """[{"title":"Drama","count":32}]"""
                "GET /users/7/stats/ratings" -> """[{"rating":9,"count":26}]"""
                "GET /users/7/stats/types-v2" -> "[]"
                "GET /users/7/stats/lists" -> "null"
                else -> error("Unexpected request")
            }
        }
        waitFor("Alice")
        compose.onNodeWithText("Collections").assertExists()
        compose.onNodeWithText("Reviews").assertExists()
        assertEquals(listOf("GET /users/id7"), requests.toList())
        compose.onNodeWithText("Watch statistics").performScrollTo().performClick()
        waitFor("Drama")
        compose.onNodeWithText("32").assertExists()
        assertEquals(listOf("GET /users/id7", "GET /users/7/stats/genres"), requests.toList())
        compose.onNodeWithText("Ratings").performClick()
        waitFor("9/10")
        compose.onNodeWithText("26").assertExists()
        compose.onNodeWithText("Drama").assertDoesNotExist()
        compose.onNodeWithText("Formats").performClick()
        waitFor("No data in this section yet")
        compose.onNodeWithText("Time by list").performClick()
        waitFor("These statistics are unavailable")
        compose.onNodeWithText("Genres").performClick()
        compose.onNodeWithText("Drama").assertExists()
        assertEquals(5, requests.size)
    }

    @Test
    fun profileActionsUseTwoColumnsAndDecliningARequestNeedsConfirmation() {
        val requests = CopyOnWriteArrayList<String>()
        showPeople(viewerId = 1L, initialUserId = 7L) { route ->
            requests += route
            when (route) {
                "GET /users/id7" -> """{"id":7,"nickname":"Alice"}"""
                "GET /users/1/friends/7" -> """{"status":"requests"}"""
                else -> error("Unexpected request")
            }
        }
        waitFor("Accept request")
        compose.onNodeWithText("Save for offline reading").assertDoesNotExist()
        val rows = listOf(
            "Message", "Friends", "Watch statistics", "Collections", "Reviews", "Posts",
            "Accept request", "Decline request",
        ).map { compose.onNodeWithText(it).assertHasClickAction().getUnclippedBoundsInRoot() }
        rows.chunked(2).forEach { pair ->
            assertEquals(rows[0].left, pair.first().left)
            if (pair.size == 2) {
                assertTrue(pair[0].right <= pair[1].left)
                assertEquals(rows[1].left, pair[1].left)
                assertTrue(pair[0].top < pair[1].bottom && pair[1].top < pair[0].bottom)
            }
        }
        rows.drop(2).forEachIndexed { index, below -> assertTrue(rows[index].bottom <= below.top) }
        compose.onNodeWithText("Decline request").performScrollTo().performClick()
        waitFor("Cancel")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("You have a friend request").assertExists()
        assertEquals(listOf("GET /users/id7", "GET /users/1/friends/7"), requests.toList())
    }

    @Test
    fun requestAcceptanceRefreshesStatusAndInvalidatesThePreviousList() {
        val actions = CopyOnWriteArrayList<String>()
        showPeople(viewerId = 1L) { route ->
            when (route) {
                "GET /users/1/friends/friends" -> "[]"
                "GET /users/1/friends/requests" -> if (actions.isEmpty()) """[{"id":7,"nickname":"Alice"}]""" else "[]"
                "GET /users/id7" -> """{"id":7,"nickname":"Alice"}"""
                "GET /users/1/friends/7" -> if (actions.isEmpty()) """{"status":"requests"}""" else """{"status":"friends"}"""
                "PUT /users/1/friends/7" -> {
                    actions += route
                    "true"
                }
                else -> error("Unexpected request")
            }
        }
        compose.onNodeWithText("Friends").performClick()
        compose.onNodeWithText("Requests").performClick()
        waitFor("Alice")
        compose.onNodeWithText("Alice").performClick()
        waitFor("Accept request")
        compose.onNodeWithText("Accept request").performScrollTo().performClick()
        waitFor("You are friends")
        compose.onNodeWithText("You are friends").pressDialogBack()
        waitFor("This list is empty")
        compose.onNodeWithText("Alice").assertDoesNotExist()
        assertEquals(listOf("PUT /users/1/friends/7"), actions.toList())
    }

    private fun showPeople(viewerId: Long? = null, initialUserId: Long? = null, respond: (String) -> String) {
        val auth = viewerId?.let {
            AuthStorage(isolatedAuthContext("CommunityPeopleDialogTest")).apply { saveSession("token", UserProfile(it, "Me", "")) }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = respond("${request.method} ${request.url.encodedPath}")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalOpenCommunityAnime provides { _: Long -> error("Unexpected anime open") },
            ) {
                YummyDroidTheme {
                    CommunityPeople(repository, viewerId, initialUserId = initialUserId, friends = viewerId != null) {
                        error("Unexpected dismissal")
                    }
                }
            }
        }
    }

    private fun waitFor(label: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
