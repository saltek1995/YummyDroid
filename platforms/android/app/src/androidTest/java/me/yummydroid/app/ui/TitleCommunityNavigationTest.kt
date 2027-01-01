package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AppRoute
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TitleCommunityNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun remoteOpensOneDirectoryAndReturnsToEachSelectedRow() = navigate(phone = false)

    @Test
    fun phoneDirectoryOpensEachSectionOnDemandAndReturnsToTheMenu() = navigate(phone = true)

    private data class Section(val label: String, val path: String, val emptyText: String, val page: String? = null)

    private val comments = "/comments/anime/17"
    private val sections = listOf(
        Section("Trailers", "/anime/17/trailers", "No trailers available"),
        Section("Collections", "/anime/17/collections", "No collections feature this anime yet", "Collections featuring this anime"),
        Section("Reviews", "/anime/17/reviews", "No reviews for this anime yet", "Reviews"),
        Section("News", "/posts", "No news yet", "Anime news"),
        Section("All discussions", comments, "No comments yet"),
        Section("Viewer lists", "/anime/17/lists", "No list data yet"),
        Section("Videos about this anime", "/anime/17/bloggervideos", "No videos for this anime yet", "Videos about this anime"),
    )
    private val labels = sections.map { it.label }
    private val requested = CopyOnWriteArrayList<String>()
    private var handler: ((InputActionEvent) -> Boolean)? = null
    private lateinit var input: InputModeManager

    private fun navigate(phone: Boolean) {
        val state = titleState(phone)
        showTitle(phone, state)
        val directory = openDirectory(phone)
        val expected = visitSections(phone)
        dismissDirectory(phone, directory)
        compose.runOnIdle { state.value = state.value.copy(forcedOfflineMode = true) }
        directory.assertDoesNotExist()
        compose.onNodeWithText("Next episode in", substring = true).assertDoesNotExist()
        val saved = compose.onNodeWithText("Saved discussions")
        saved.performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(hasDialogTitle("Saved discussions")).assertIsDisplayed().pressDialogBack()
        saved.assertIsDisplayed()
        assertEquals(expected, requested.toList())
    }

    private fun titleApi() = profileNavigationApi { request ->
        val route = request.url.encodedPath
        requested += route
        check(request.method == "GET" && request.header("Authorization") == null)
        when (route) {
            "/anime/17/trailers", "/anime/17/collections", "/anime/17/lists", "/anime/17/bloggervideos" -> "[]"
            "/anime/17/reviews" -> """{"reviews":[]}"""
            "/posts" -> {
                check(request.url.queryParameter("anime_id") == "17")
                "[]"
            }
            "/comments/anime/17" -> """{"comments":[]}"""
            else -> error("Unexpected request")
        }
    }

    private fun titleState(phone: Boolean): androidx.compose.runtime.MutableState<YummyDroidUiState> {
        val details = AnimeDetails(
            id = 17, title = "Fixture", otherTitles = emptyList(), description = "", posterUrl = "",
            backdropUrl = null, year = 2025, rating = 8.2, views = 42, status = "ongoing", type = "TV", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "3 / 12", episodeAired = 3, episodeCount = 12,
            nextEpisodeAtSeconds = System.currentTimeMillis() / 1000L + 86_400L,
            nextEpisodeText = "", durationSeconds = 1400, ratingDetails = RatingDetails(), studios = emptyList(),
            creators = emptyList(), original = "", commentsCount = 0, listsCount = 0, translations = emptyList(),
            relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
        )
        return mutableStateOf(YummyDroidUiState(
            route = AppRoute.Details(details.id),
            settings = AppSettings(
                interfaceMode = if (phone) InterfaceMode.Phone else InterfaceMode.Television,
                contentLanguage = ContentLanguage.English,
            ),
            details = LoadState.Ready(details),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
            videos = LoadState.Ready(emptyList()),
        ))
    }

    private fun showTitle(phone: Boolean, state: androidx.compose.runtime.State<YummyDroidUiState>) {
        val actions = noOpActions(repository = YummyAnimeRepository(api = titleApi()), register = { handler = it })
        compose.setContent {
            input = LocalInputModeManager.current
            YummyDroidTheme {
                Box(Modifier.width(if (phone) 310.dp else 940.dp)) {
                    YummyDroidApp(state.value, false, false, 0, actions)
                }
            }
        }
    }

    private fun openDirectory(phone: Boolean): SemanticsNodeInteraction {
        val directory = compose.onNodeWithContentDescription("Extras and discussions")
        compose.onNodeWithText("Extras").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("Extras and discussions").assertDoesNotExist()
        compose.onNodeWithText("Next episode in", substring = true).assertIsDisplayed()
        labels.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        if (phone) {
            directory.performTouchInput { click() }
        } else {
            compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
            compose.onNodeWithContentDescription("Share")
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
            directory.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        }
        compose.onNode(hasDialogTitle("Extras and discussions")).assertIsDisplayed()
        labels.forEach { compose.onNodeWithText(it).assertHasClickAction() }
        return directory
    }

    private fun visitSections(phone: Boolean): List<String> {
        // The title can prefetch the inline feed when it is near the viewport. This is the
        // only request allowed before the first directory entry, even on a large display.
        val preview = requested.toList()
        assertTrue("Unexpected prefetch: $preview", preview.isEmpty() || preview == listOf(comments))
        var expected = preview
        sections.forEachIndexed { index, section ->
            val row = selectRow(index, phone)
            val label = emptyState(section)
            compose.waitUntil(5_000) { compose.onAllNodes(label).fetchSemanticsNodes().isNotEmpty() }
            val empty = compose.onNode(label).assertIsDisplayed()
            expected = expected + section.path
            assertEquals(expected, requested.toList())
            backToDirectory(section.page, empty, phone)
            compose.onNode(label).assertDoesNotExist()
            row.assertIsDisplayed()
            if (!phone) row.assertIsFocused()
            if (section.path == comments && preview.isNotEmpty()) {
                // Returning from All discussions refreshes the already visible preview exactly once.
                expected = expected + comments
                compose.waitUntil(5_000) { requested.size >= expected.size }
            }
            assertEquals(expected, requested.toList())
        }
        return expected
    }

    private fun selectRow(index: Int, phone: Boolean): SemanticsNodeInteraction {
        val row = compose.onNodeWithText(labels[index])
        if (phone) {
            row.performScrollTo().performClick()
        } else {
            if (index > 0) {
                compose.onNodeWithText(labels[index - 1]).assertIsFocused()
                    .performKeyInput { pressKey(Key.DirectionDown) }
            }
            row.assertIsFocused().assertIsDisplayed().performKeyInput { pressKey(Key.DirectionCenter) }
        }
        return row
    }

    private fun emptyState(section: Section): SemanticsMatcher {
        val text = hasText(section.emptyText)
        return if (section.path == comments) text and hasAnyAncestor(isDialog()) else text
    }

    private fun backToDirectory(pageTitle: String?, empty: SemanticsNodeInteraction, phone: Boolean) {
        if (pageTitle != null) {
            compose.assertCatalogPage(pageTitle)
            compose.onNodeWithContentDescription("Back").assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(checkNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = phone)))
            }
        } else {
            empty.pressDialogBack()
        }
    }

    private fun dismissDirectory(phone: Boolean, directory: SemanticsNodeInteraction) {
        if (phone) {
            compose.onNodeWithText(labels.last()).pressDialogBack()
        } else {
            // Dispatch through Android's window. Synthetic Compose key events skip system Back
            // dispatch on phones using gesture navigation, including in the television layout.
            compose.onNodeWithText(labels.last()).assertIsFocused()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        }
        // The launcher receives focus before the exiting dialog window leaves the semantics tree.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(labels.first())).fetchSemanticsNodes().isEmpty() }
        directory.assertIsDisplayed()
        if (!phone) directory.assertIsFocused()
        labels.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }
}
