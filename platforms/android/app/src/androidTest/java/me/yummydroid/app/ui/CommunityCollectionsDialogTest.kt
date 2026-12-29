package me.yummydroid.app.ui

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityCollectionsDialogTest {
    @get:Rule val compose = createComposeRule()
    private val requests = CopyOnWriteArrayList<Request>()
    private lateinit var hostView: View

    @Test
    fun viewerCanVoteAndUndoOnTheirOwnPrivateCollection() {
        showCollections(ownerId = 42)
        awaitText("Evening films")
        compose.assertCatalogPage("My collections")
        compose.onNodeWithContentDescription("Create collection").assertExists()
        compose.onNodeWithText("Evening films").performClick()
        awaitText("Likes · 5")
        compose.assertCatalogPage("Evening films")
        compose.onNodeWithContentDescription("Edit collection").assertExists()
        compose.onNodeWithContentDescription("Delete collection").assertExists()
        compose.onNodeWithText("Likes · 5").assertIsNotSelected().performClick()
        awaitText("Likes · 6")
        compose.onNodeWithText("Likes · 6").assertIsSelected().performClick()
        awaitText("Likes · 5")
        compose.onNodeWithText("Likes · 5").assertIsNotSelected()
        assertEquals(
            listOf("GET /collection", "GET /collection/7", "PUT /collection/7/vote", "DELETE /collection/7/vote"),
            requests.map { it.route },
        )
        assertEquals("42", requests.first().url.queryParameter("owner_id"))
        assertTrue(requests.all { it.header("Authorization") == "Bearer fixture" })
    }

    @Test
    fun anotherUsersCollectionsAreScopedToTheirProfileAndHideOwnerControls() {
        showCollections(ownerId = 17)
        awaitText("Evening films")
        compose.onNodeWithContentDescription("Create collection").assertDoesNotExist()
        compose.onNodeWithText("Evening films").performClick()
        awaitText("Likes · 5")
        compose.assertCatalogPage("Evening films")
        compose.onNodeWithContentDescription("Edit collection").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete collection").assertDoesNotExist()
        assertEquals("17", requests.first().url.queryParameter("owner_id"))
        assertNull(requests.first().header("Authorization"))
        assertEquals("Bearer fixture", requests.last().header("Authorization"))
    }

    @Test
    fun incompleteCollectionDoesNotClaimToBeEmptyOrAllowReplacingTheList() {
        val collection = """{"id":7,"title":"Films","owner":{"id":42}}"""
        showCollections(ownerId = 42) { request ->
            when (request.route) {
                "GET /collection" -> "[$collection]"
                "GET /collection/7" -> collection
                else -> error("Unexpected request")
            }
        }
        awaitText("Films")
        compose.onNodeWithText("Films").performClick()
        awaitText("Some collection details are missing. Refresh to edit this collection.")
        compose.onNodeWithText("No anime in this collection yet").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit collection").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete collection").assertDoesNotExist()
    }

    @Test
    fun createRetainsRejectedInputAndEditingTheNewCollectionOnlyPatchesTheChangedField() {
        showCollections(ownerId = 42) { request ->
            val created = requests.count { it.method == "POST" } >= 2
            val edited = requests.any { it.method == "PATCH" }
            val title = if (edited) "Weekend" else "Films"
            val collection = """{"id":7,"title":"$title","description":"Two per week","owner":{"id":42},"animes":[]}"""
            when (request.route) {
                "GET /collection" -> if (created) "[$collection]" else "[]"
                "POST /collection" -> if (created) """{"id":7}""" else """{"id":0}"""
                "GET /collection/7" -> collection
                "PATCH /collection/7" -> "true"
                else -> error("Unexpected request")
            }
        }
        awaitText("No collections yet")
        compose.onNodeWithContentDescription("Create collection").performClick()
        compose.onNode(isDialog()).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextReplacement("Films")
        compose.onNode(hasSetTextAction() and hasText("Description")).performTextReplacement("Two per week")
        compose.onNodeWithText("Save").performClick()
        awaitText("Could not save your changes. Please try again.")
        compose.onNode(hasSetTextAction() and hasText("Films")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Two per week")).assertExists()
        compose.onNodeWithText("Save").performClick()
        awaitText("Likes")
        compose.onNodeWithText("Likes · 0").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasSetTextAction() and hasText("Films")).performTextReplacement("Weekend")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            requests.count { it.route == "GET /collection/7" } >= 2 &&
                compose.onAllNodes(hasDialogTitle("Weekend")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.assertCatalogPage("Weekend")
        compose.onNodeWithContentDescription("Edit collection").assertExists()
        val posts = requests.filter { it.method == "POST" }.map { it.payload() }
        assertEquals(2, posts.size)
        assertEquals(posts.first(), posts.last())
        assertTrue(posts.first().contains("\"description\":\"Two per week\""))
        assertEquals("""{"title":"Weekend"}""", requests.single { it.method == "PATCH" }.payload())
    }

    @Test
    fun movingATitleChangesOnlyTheOrderAndWaitsForSave() {
        val collection = """{"id":7,"title":"Films","owner":{"id":42},"animes":[
            {"anime_id":13,"title":"Winter"},{"anime_id":21,"title":"Summer"}]}"""
        showCollections(ownerId = 42) { request ->
            when (request.route) {
                "GET /collection" -> "[$collection]"
                "GET /collection/7" -> collection
                "PATCH /collection/7" -> "true"
                else -> error("Unexpected request")
            }
        }
        awaitText("Films")
        compose.onNodeWithText("Films").performClick()
        awaitText("Likes")
        compose.onNodeWithContentDescription("Edit collection").performClick()
        val move = hasContentDescription("Move “Summer” up")
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(move)
        compose.onNode(move).performClick()
        compose.waitForIdle()
        assertTrue(requests.none { it.method == "PATCH" })
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { requests.any { it.method == "PATCH" } }
        assertEquals("""{"anime_ids":[21,13]}""", requests.single { it.method == "PATCH" }.payload())
    }

    @Test
    fun addingTheCurrentAnimeRetriesOnlyTheMembershipChangeAndDeleteNeedsConfirmation() {
        showCollections(ownerId = 42, animeId = 21)
        awaitText("No collections feature this anime yet")
        compose.onNodeWithContentDescription("My collections").performClick()
        awaitText("Evening films")
        compose.onNodeWithText("Evening films").performClick()
        val add = "Add this anime to the collection"
        awaitText(add)
        compose.onNodeWithText(add).performClick()
        awaitText("Could not save your changes. Please try again.")
        compose.onNodeWithText(add).performClick()
        awaitText("Summer")
        compose.onNodeWithText(add).assertDoesNotExist()
        val changes = requests.filter { it.method == "PATCH" }.map { it.payload() }
        assertEquals(List(2) { """{"anime_ids":[13,21]}""" }, changes)
        compose.onNodeWithContentDescription("Delete collection").performClick()
        awaitText("Delete")
        compose.onNode(isDialog()).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                compose.runOnIdle { hostView.hasWindowFocus() }
        }
        assertTrue(requests.none { it.method == "DELETE" })
        compose.onNodeWithContentDescription("Delete collection").performClick()
        awaitText("Delete")
        compose.onNodeWithText("Delete").performClick()
        awaitText("No collections yet")
        assertEquals("DELETE /collection/7", requests.single { it.method == "DELETE" }.route)
        assertTrue(requests.filter { it.method != "GET" }.all { it.header("Authorization") == "Bearer fixture" })
    }

    private fun showCollections(ownerId: Long, animeId: Long? = null, reply: ((Request) -> String)? = null) {
        val viewer = UserProfile(42, "Me", "")
        val auth = AuthStorage(isolatedAuthContext("CommunityCollectionsDialogTest"))
        auth.saveSession("fixture", viewer)
        fun collection(): String {
            val entries = when {
                animeId == null -> "[]"
                requests.count { it.method == "PATCH" } < 2 -> """[{"anime_id":13,"title":"Winter"}]"""
                else -> """[{"anime_id":13,"title":"Winter"},{"anime_id":21,"title":"Summer"}]"""
            }
            return """{"id":7,"title":"Evening films","public":${ownerId != viewer.id},"animes":$entries,
                "owner":{"id":$ownerId,"nickname":"Creator"},"likes":{"likes":5,"dislikes":1,"vote":0}}"""
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val response = reply?.invoke(request) ?: when (request.route) {
                "GET /anime/21/collections" -> "[]"
                "GET /collection" -> if (requests.any { it.route == "DELETE /collection/7" }) "[]" else "[${collection()}]"
                "GET /collection/7" -> collection()
                "PATCH /collection/7" -> (requests.count { it.method == "PATCH" } > 1).toString()
                "DELETE /collection/7" -> "true"
                "PUT /collection/7/vote" -> """{"likes":6,"dislikes":1}"""
                "DELETE /collection/7/vote" -> """{"likes":5,"dislikes":1}"""
                else -> error("Unexpected request ${request.route}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        val community = CommunityContext(repository, viewer) { _, _ -> }
        compose.setContent {
            hostView = LocalView.current
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides community,
            ) {
                YummyDroidTheme {
                    if (animeId == null) {
                        UserCollections(repository, ownerId, { error("Unexpected navigation") }) {
                            error("Unexpected dismissal")
                        }
                    } else {
                        CommunityCollections(repository, animeId, { error("Unexpected navigation") }) {
                            error("Unexpected dismissal")
                        }
                    }
                }
            }
        }
    }

    private val Request.route: String get() = "$method ${url.encodedPath}"

    private fun Request.payload(): String {
        val buffer = Buffer()
        checkNotNull(body).writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
