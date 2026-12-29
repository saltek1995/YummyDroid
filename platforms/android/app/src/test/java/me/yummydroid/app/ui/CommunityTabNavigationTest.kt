package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlin.test.assertEquals
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
class CommunityTabNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun collectionsMoveAcrossTheGridBeforeSwitchingAtFullAndPartialRowEnds() {
        val columns = checkCollectionGrid(960.dp)
        focus("Films 1")
        for (index in 1..columns) {
            compose.onNodeWithText("All").assertIsSelected()
            compose.onNodeWithText("Films $index").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        }
        awaitText("Retry")
        compose.onNodeWithContentDescription("My collections").assertIsSelected()
        compose.onNodeWithText("Retry").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        awaitText("Films 1")
        compose.onNodeWithText("Films 1").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Films ${columns + 1}").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("My collections").assertIsSelected()
    }

    @Test
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun phoneCollectionsUseCatalogPosterDimensionsAndOnlyKnownCounts() {
        checkCollectionGrid(412.dp)
    }

    private fun checkCollectionGrid(width: Dp): Int {
        val layout = calculateAdaptiveGrid(width, PosterCardSize.Standard, compose.density.fontScale)
        openCollections(layout.columns + 1)
        val firstRow = (1..layout.columns).map { index ->
            compose.onNodeWithText("Films $index").assertHasClickAction().assertIsDisplayed().getUnclippedBoundsInRoot()
        }
        assertEquals(layout.padding, firstRow.first().left)
        assertEquals(width - layout.padding, firstRow.last().right)
        for ((index, card) in firstRow.withIndex()) {
            assertEquals(firstRow.first().top, card.top)
            assertEquals((layout.itemHeight * AnimeCardPosterAspectRatio).value, (card.right - card.left).value, 1f)
            assertEquals(layout.itemHeight.value, (card.bottom - card.top).value, 2f)
            if (index > 0) assertEquals(firstRow[index - 1].right + CatalogGridGap, card.left)
        }
        val nextRow = compose.onNodeWithText("Films ${layout.columns + 1}").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals(firstRow.first().left, nextRow.left)
        assertEquals(firstRow.maxOf { it.bottom } + BrowseGridVerticalGap, nextRow.top)
        compose.onNode(hasText("Films 1") and hasText("Anime (", substring = true)).assertDoesNotExist()
        compose.onNode(hasText("Films 2") and hasText("Anime (7)")).assertIsDisplayed()
        compose.onNode(hasText("Films 3") and hasText("Anime (0)")).assertIsDisplayed()
        return layout.columns
    }

    @Test
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun collectionTabArrowsKeepFocusOnTheStripThroughErrorsAndLeaveCreateReachable() {
        openCollections()
        focus("All")
        val all = compose.onNodeWithText("All")
        val mine = compose.onNodeWithContentDescription("My collections")
        all.performKeyInput { pressKey(Key.DirectionRight) }
        awaitText("Retry")
        mine.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("Create collection").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        mine.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        awaitText("Films 1")
        all.assertIsSelected().assertIsFocused()
    }

    @Test
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun collectionSearchKeepsItsTextAndDisablesTabGesturesUntilClosed() {
        openCollections()
        compose.onNodeWithContentDescription("Search loaded collections").performClick()
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput("Films")
        search.performTouchInput { swipeLeft() }
        focus("Films 2")
        compose.onNodeWithText("Films 2").performKeyInput { pressKey(Key.DirectionRight) }.assertIsFocused()
        compose.onNodeWithText("Films").assertExists()
        compose.onNodeWithText("All").assertIsSelected()
        compose.onNodeWithContentDescription("Clear collection search").performClick()
        compose.onNodeWithText("Films 1").performTouchInput { swipeLeft() }
        awaitText("Could not load collections")
        compose.onNodeWithContentDescription("My collections").assertIsSelected()
        compose.onNodeWithText("Could not load collections").performTouchInput { swipeRight() }
        awaitText("Films 1")
        compose.onNodeWithText("All").assertIsSelected()
    }

    @Test
    fun formatAndListStatisticsUseDurationUnitsWhileGenresAndRatingsKeepCounts() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            when (request.url.encodedPath) {
                "/users/id7" -> """{"id":7,"nickname":"Reader"}"""
                "/users/7/stats/genres" -> """[{"title":"Drama","count":3600}]"""
                "/users/7/stats/ratings" -> """[{"rating":9,"count":7300}]"""
                "/users/7/stats/types-v2" -> """[{"type":{"name":"TV"},"count":8203297},{"type":{"name":"OVA"},"count":35700}]"""
                "/users/7/stats/lists" -> """[{"list":{"title":"Completed"},"seconds":7265}]"""
                else -> error("Unexpected request")
            }
        })
        show(repository) { CommunityPeople(repository, null, 7, friends = false, onDismiss = {}) }
        awaitText("Watch statistics")
        compose.onNodeWithText("Watch statistics").performClick()
        awaitText("3600")
        compose.onNodeWithText("Ratings").performClick()
        awaitText("7300")
        compose.onNodeWithText("Formats").performClick()
        awaitText("2278 h 41 min")
        compose.onNodeWithText("9 h 55 min").assertExists()
        compose.onNodeWithText("8203297").assertDoesNotExist()
        compose.onNodeWithText("Time by list").performClick()
        awaitText("2 h 1 min")
    }

    @Test
    fun publicStatsCarryFocusAcrossRowsAndKeepEmptyAndUnavailableGroupsNavigable() {
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            when (request.url.encodedPath) {
                "/users/id7" -> """{"id":7,"nickname":"Reader"}"""
                "/users/7/stats/genres" -> """[{"title":"Drama","count":32}]"""
                "/users/7/stats/ratings" -> """[{"rating":9,"count":26}]"""
                "/users/7/stats/types-v2" -> "[]"
                "/users/7/stats/lists" -> "null"
                else -> error("Unexpected request")
            }
        })
        show(repository) { CommunityPeople(repository, null, 7, friends = false, onDismiss = {}) }
        awaitText("Watch statistics")
        compose.onNodeWithText("Watch statistics").performClick()
        awaitText("Drama")
        focus("Drama", inDialog = true)
        compose.onNodeWithText("Drama").performKeyInput { pressKey(Key.DirectionRight) }
        awaitText("9/10")
        compose.onNodeWithText("Ratings").assertIsSelected()
        compose.onNodeWithText("9/10").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        awaitText("No data in this section yet")
        compose.onNodeWithText("Formats").assertIsSelected().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        awaitText("These statistics are unavailable")
        compose.onNodeWithText("Time by list").assertIsSelected().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        awaitText("No data in this section yet")
        compose.onNodeWithText("Formats").assertIsSelected().assertIsFocused()
        compose.onNodeWithText("No data in this section yet").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Time by list").assertIsSelected()
        awaitText("These statistics are unavailable")
        compose.onNodeWithText("These statistics are unavailable").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Time by list").assertIsSelected()
        compose.onNodeWithText("These statistics are unavailable").performTouchInput { swipeRight() }
        awaitText("No data in this section yet")
        compose.onNodeWithText("Formats").assertIsSelected()
    }

    private fun openCollections(count: Int = 3) {
        val viewer = UserProfile(42, "Me", "")
        val auth = GuiAuditSession.create(compose.activity).apply { saveSession("fixture", viewer) }
        val repository = YummyAnimeRepository(authStorage = auth, api = profileNavigationApi { request ->
            assertEquals("/collection", request.url.encodedPath)
            val owner = request.url.queryParameter("owner_id")
            if (owner != null) {
                assertEquals("42", owner)
                assertEquals("Bearer fixture", request.header("Authorization"))
                throw IOException("Private collections unavailable")
            }
            assertEquals(null, request.header("Authorization"))
            (1..count).joinToString(prefix = "[", postfix = "]") {
                when (it) {
                    2 -> """{"id":2,"title":"Films 2","count":7}"""
                    3 -> """{"id":3,"title":"Films 3","count":0}"""
                    else -> """{"id":$it,"title":"Films $it","animes":[]}"""
                }
            }
        })
        show(repository, viewer) {
            CommunityCollections(repository, null, onOpenAnime = {}, onDismiss = {})
        }
        awaitText("Films 1")
        compose.assertCatalogPage("Collections")
    }

    private fun show(repository: YummyAnimeRepository, viewer: UserProfile? = null, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalCommunity provides remember { CommunityContext(repository, viewer) { _, _ -> } },
            ) {
                YummyDroidTheme { content() }
            }
        }
    }

    private fun focus(text: String, inDialog: Boolean = false) {
        compose.runOnIdle {
            val decor = if (inDialog) checkNotNull(frontDialog().window).decorView else compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
