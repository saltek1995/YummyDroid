package me.yummydroid.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.backNavigationTransition
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.downloadPlanTestVideo
import me.yummydroid.app.hostAnime
import me.yummydroid.app.hostAnimeDetails
import me.yummydroid.app.navigationEntry
import me.yummydroid.app.prepareSavedTitle
import me.yummydroid.app.screenPath
import me.yummydroid.app.withLoadedAnimeDetails
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = "w480dp-h900dp-mdpi")
class SavedTitleNavigationTest : RobolectricComposeFixture() {
    private val savedPage = PagingUiState(canLoadMore = false, savedTitles = true)
    private val catalog = YummyDroidUiState(
        settings = AppSettings(interfaceMode = InterfaceMode.Phone, contentLanguage = ContentLanguage.English),
        featured = LoadState.Ready(listOf(hostAnime(100))),
        featuredPaging = savedPage,
    )

    @Test
    fun guestOpensTheMatchingRecordingAndBackRestoresTheSavedSearch() {
        val selected = recording(42)
        val search = catalog.copy(
            featuredPaging = PagingUiState(canLoadMore = false),
            searchQuery = "Anime",
            searchResults = LoadState.Ready(listOf(selected.anime)),
            searchPaging = savedPage,
            offlineEntries = LoadState.Ready(listOf(recording(100), selected)),
        )
        val state = mutableStateOf(search)
        var handler: ((InputActionEvent) -> Boolean)? = null
        val actions = noOpActions(
            register = { handler = it },
            openAnime = { error("Saved search requested an online title") },
            refreshOfflineDownloads = { error("Recording is already available") },
            openAnimeTarget = { target ->
                assertEquals(selected.anime.id, target.animeId)
                val saved = assertNotNull(target.savedTitle)
                assertSame(selected.savedTitle, saved)
                val path = state.value.screenPath().openTitle(target.animeId)
                state.value = state.value.copy(
                    route = path.current.route,
                    titleVisit = path.current.titleVisit,
                    navigationBackStack = path.parents,
                ).withLoadedAnimeDetails(target.animeId, saved.prepareSavedTitle(selected.details))
            },
            back = { state.value = backNavigationTransition(state.value, { null }, { null }).state },
        )
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            YummyDroidApp(state.value, false, false, 0, actions)
        }
        val card = compose.onNodeWithText(selected.anime.title)
        card.assertIsDisplayed().performTouchInput { click() }
        awaitDisplayedText(selected.details.title)
        compose.runOnIdle {
            assertEquals(selected.anime.id, state.value.savedTitleId)
            assertTrue(state.value.offlineTitleMode)
            assertTrue(assertNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = true)))
        }
        card.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(search.navigationEntry(), state.value.navigationEntry())
            assertTrue(state.value.navigationBackStack.isEmpty())
            assertFalse(state.value.forcedOfflineMode)
            assertNull(state.value.savedTitleId)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun missingRecordingRequestsRefreshAndRetryUsesTheCurrentPageSource() {
        val other = recording(42)
        val selected = recording(100)
        val state = mutableStateOf(catalog.copy(
            settings = catalog.settings.copy(interfaceMode = InterfaceMode.Television),
            offlineEntries = LoadState.Ready(listOf(other)),
        ))
        val local = mutableListOf<AnimeOpenTarget>()
        val online = mutableListOf<Long>()
        var refreshes = 0
        val actions = noOpActions(
            openAnime = { online += it },
            openAnimeTarget = { local += it },
            refreshOfflineDownloads = { refreshes++ },
        )
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            YummyDroidApp(state.value, false, false, 0, actions)
        }
        val card = compose.onNodeWithText(selected.anime.title)
        card.assertIsDisplayed().performSemanticsAction(SemanticsActions.RequestFocus)
        card.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertTrue(local.isEmpty())
            assertTrue(online.isEmpty())
            state.value = state.value.copy(offlineEntries = LoadState.Ready(listOf(other, selected)))
        }
        card.assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle {
            assertSame(selected.savedTitle, local.single().savedTitle)
            assertTrue(online.isEmpty())
            state.value = state.value.copy(featuredPaging = savedPage.copy(savedTitles = false))
        }
        card.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(selected.anime.id), online)
            assertEquals(1, local.size)
            assertEquals(1, refreshes)
        }
    }

    private fun recording(id: Long): OfflineAnimeEntry {
        val video = downloadPlanTestVideo(id, "Player", "Voice", "1", 720).copy(
            animeId = id, url = "", localPlaybackUrl = "file:///offline/$id.mp4", localBytes = 1024,
        )
        return OfflineAnimeEntry(
            hostAnime(id), hostAnimeDetails(id).copy(title = "Local title $id"), listOf(video), updatedAtMs = 1,
        )
    }
}
