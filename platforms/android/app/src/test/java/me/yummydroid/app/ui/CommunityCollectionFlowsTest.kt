package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
class CommunityCollectionFlowsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val requests = CopyOnWriteArrayList<Request>()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w300dp-h640dp-port-mdpi")
    fun searchingACollectionCanLoadAnotherPageAndOpenItsAnimeAsAGuest() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/collection" -> if (request.url.queryParameter("offset") == "0") {
                    (1..24).joinToString(prefix = "[", postfix = "]") { """{"id":$it,"title":"Films $it"}""" }
                } else """[{"id":25,"title":"Summer","owner":{"nickname":"Anya"},"animes":[]}]"""
                "/collection/25" -> """{"id":25,"title":"Summer","animes":[{"anime_id":71,"title":"Festival"}]}"""
                else -> error("Unexpected request")
            }
        }
        var opened: Long? = null
        compose.setContent {
            Fixture(repository) {
                CommunityCollections(repository, null, onOpenAnime = { opened = it }, onDismiss = {})
            }
        }
        awaitText("Films 1")
        compose.assertCatalogPage("Collections")
        compose.onNodeWithContentDescription("Create collection").assertDoesNotExist()
        compose.captureCatalogPage("phone-collections-guest")
        compose.onNodeWithContentDescription("Search loaded collections").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("anya")
        compose.onNodeWithText("Nothing found").assertExists()
        compose.captureCatalogPage("phone-collections-search-empty")
        compose.onNodeWithText("Load more collections").performClick()
        awaitText("Summer")
        compose.onNodeWithText("Anime (0)").assertDoesNotExist()
        compose.onNode(hasText("Summer") and hasText("Anya")).assertHasClickAction().performClick()
        awaitText("Festival")
        compose.assertCatalogPage("Summer")
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.captureCatalogPage("phone-collection-content")
        pickPoster("Festival")
        compose.runOnIdle { assertEquals(71L, opened) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.assertCatalogPage("Collections")
        compose.onNodeWithText("Festival").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("anya")).assertIsDisplayed()
        compose.onNode(hasText("Summer") and hasText("Anime (1) • Anya")).assertIsDisplayed()
        compose.captureCatalogPage("phone-collections-search-restored")
        assertEquals(listOf("0", "24", "0"), requests.map { it.url.queryParameter("offset") })
        assertTrue(requests.all { it.header("Authorization") == null && it.url.queryParameter("q") == null })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun returningToACollectionTabKeepsTheGridAndToolbarUntilTheViewerChanges() {
        var viewer by mutableStateOf(UserProfile(42, "Me", ""))
        val auth = GuiAuditSession.create(compose.activity).apply { saveSession("fixture", viewer) }
        val repository = repository(auth) { request ->
            check(request.url.encodedPath == "/collection")
            if (request.url.queryParameter("owner_id") != null) return@repository null
            (1..18).joinToString(prefix = "[", postfix = "]") {
                if (it == 10) """{"id":10,"title":"Films 10","animes":[],"count":0}"""
                else """{"id":$it,"title":"Films $it","animes":[]}"""
            }
        }
        compose.setContent {
            Fixture(repository, viewer) {
                CommunityCollections(repository, null, onOpenAnime = {}, onDismiss = {})
            }
        }
        awaitText("Films 1")
        compose.captureCatalogPage("phone-collections-signed-in")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
        compose.onNode(hasText("Films 10") and hasText("Anime (0)")).assertIsDisplayed()
        val mine = compose.onNodeWithContentDescription("My collections")
        val bounds = mine.getUnclippedBoundsInRoot()
        mine.performClick()
        // A server rejection on the private tab must not discard the public grid.
        awaitText("Retry")
        assertEquals(bounds, mine.getUnclippedBoundsInRoot())
        compose.captureCatalogPage("phone-collections-session-error")
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Films 10").assertIsDisplayed()
        assertEquals(listOf(null, "42"), requests.map { it.url.queryParameter("owner_id") })
        assertEquals(listOf(null, "Bearer fixture"), requests.map { it.header("Authorization") })
        compose.runOnIdle { viewer = UserProfile(43, "Other", "") }
        awaitText("Films 1")
        compose.onNodeWithContentDescription("My collections").assertDoesNotExist()
        compose.onNodeWithContentDescription("Create collection").assertDoesNotExist()
        assertEquals(listOf(null, "42", null), requests.map { it.url.queryParameter("owner_id") })
        assertEquals(null, requests.last().header("Authorization"))
    }

    @Test
    fun cachedProfileAloneHasGuestAccessAndCannotCreateCollections() {
        val repository = repository { """[{"id":7,"title":"Public films"}]""" }
        compose.setContent {
            Fixture(repository, UserProfile(42, "Me", "")) {
                CommunityCollections(repository, null, onOpenAnime = {}, onDismiss = {})
            }
        }
        awaitText("Public films")
        compose.onNodeWithContentDescription("My collections").assertDoesNotExist()
        compose.onNodeWithContentDescription("Create collection").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search loaded collections").assertIsDisplayed()
        assertEquals(null, requests.single().header("Authorization"))
    }

    @Test
    fun animePickerContinuesPastAFullPageOfAlreadySelectedTitles() {
        val repository = repository { request ->
            val ids = if (request.url.queryParameter("offset") == "0") 1..24 else 24..26
            ids.joinToString(prefix = "[", postfix = "]") { """{"anime_id":$it,"title":"Spring $it"}""" }
        }
        val original = (1L..24L).toSet()
        var selected by mutableStateOf(original)
        var dismissed = false
        compose.setContent {
            Fixture(repository) {
                CollectionLookupDialog(
                    collectionLookup(repository), selected, onDismiss = { dismissed = true },
                    onPick = { selected = selected + it.id }, onRemove = { selected = selected - it },
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput(" Spring ")
        compose.mainClock.advanceTimeBy(350)
        awaitText("Spring 25")
        compose.onNode(isDialog()).assertExists()
        compose.onNodeWithText("Spring 24").assertDoesNotExist()
        pickPoster("Spring 25")
        compose.onNodeWithText("Spring 25").assertIsSelected()
        pickPoster("Spring 26")
        compose.runOnIdle { assertEquals(original + 25L + 26L, selected) }
        pickPoster("Spring 25")
        compose.onNodeWithText("Spring 25").assertIsNotSelected()
        compose.runOnIdle {
            assertEquals(original + 26L, selected)
            assertTrue(!dismissed)
        }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
        assertEquals(listOf("0", "24"), requests.map { it.url.queryParameter("offset") })
        assertTrue(requests.all { it.url.encodedPath == "/anime" && it.url.queryParameter("q") == "Spring" })
    }

    @Test
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun createDraftSurvivesAnExpiredSessionAndRestorationWithoutSubmittingTwice() {
        val viewer = UserProfile(42, "Me", "")
        val auth = GuiAuditSession.create(compose.activity).apply { saveSession("fixture", viewer) }
        val repository = repository(auth) { "[]" }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Fixture(repository, viewer) {
                CommunityCollections(repository, null, onOpenAnime = {}, onDismiss = {})
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Create collection").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Create collection").performClick()
        compose.onNode(isDialog()).assertExists()
        compose.onNodeWithText("Save").assertHasNoClickAction()
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Films to watch")
        compose.onNode(hasSetTextAction() and hasText("Description")).performTextInput("One per weekend")
        auth.clear()
        compose.onNodeWithText("Save").performClick()
        awaitText("Could not save your changes. Please try again.")
        auth.saveSession("renewed", viewer)
        restoration.emulateSavedInstanceStateRestore()
        awaitText("Films to watch")
        compose.onNode(hasSetTextAction() and hasText("Films to watch")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("One per weekend")).assertExists()
        compose.onNodeWithText("Save").assertHasClickAction()
        compose.onNodeWithText("Could not save your changes. Please try again.").assertDoesNotExist()
        assertTrue(requests.all { it.method == "GET" && it.url.encodedPath == "/collection" })
    }

    @Composable
    private fun Fixture(repository: YummyAnimeRepository, viewer: UserProfile? = null, content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalAppNavigationController provides remember { AppNavigationController() },
            LocalUiLanguage provides ContentLanguage.English,
            LocalCommunity provides remember(repository, viewer) { CommunityContext(repository, viewer) { _, _ -> } },
        ) {
            CatalogTestSurface(content = content)
        }
    }

    private fun repository(auth: AuthStorage? = null, response: (Request) -> String?): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val payload = response(request)
            val body = if (payload == null) """{"error":"expired"}""" else """{"response":$payload}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (payload == null) 401 else 200)
                .message("Fixture").body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
    }

    private fun pickPoster(title: String) {
        val card = compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction()
        val bounds = card.getUnclippedBoundsInRoot()
        assertEquals((bounds.right - bounds.left).value * 1.5f, (bounds.bottom - bounds.top).value, 1f)
        card.performClick()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
