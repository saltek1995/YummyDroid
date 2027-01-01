package me.yummydroid.app.ui

import me.yummydroid.app.data.SimilarTitlesResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailsRecommendationsFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun backThroughLoadingRestoresScrolledRecommendationAndDpadNavigation() = checkReturnToList(false)

    @Test
    fun watchOrderRemainsReachableAfterClosingEpisodesAndRestoresSelection() = checkReturnToList(true)

    @Test
    fun retryFromTheRemoteOnlyReloadsSimilarTitlesBeforeOpeningAndReturning() =
        checkReturnToList(watchOrder = false, retry = true)

    private fun checkReturnToList(watchOrder: Boolean, retry: Boolean = false) {
        val visit = ReturnVisit(watchOrder, retry)
        visit.show()
        if (retry) visit.retryRecommendations()
        if (watchOrder) visit.openWatchOrder() else visit.scrollToRecommendations()
        visit.checkSelectionAfterLoading()
    }

    private inner class ReturnVisit(private val watchOrder: Boolean, retry: Boolean) {
        private val firstScreen = DetailsScreenUiState()
        private val secondScreen = DetailsScreenUiState()
        private val recommendations = (1L..20L).map { focusTestAnime(it, "Recommendation $it") }
        private val related = if (watchOrder) listOf(
            RelatedAnime(11, "Season two", "", 2025, null, "TV", "", "Sequel", false),
            RelatedAnime(12, "Season three", "", 2026, null, "TV", "", "Sequel", false),
        ) else emptyList()
        private val episode = VideoVariant(
            id = 1, animeId = 1, player = "Local", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = 1440, views = 0,
        )
        private val ready = YummyDroidUiState(
            details = LoadState.Ready(focusTestDetails(1).copy(relatedAnime = related)),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(recommendations))),
            videos = LoadState.Ready(if (watchOrder) listOf(episode, episode.copy(id = 2, episode = "2", index = 2)) else emptyList()),
            selectedVideoGroup = episode.groupKey,
        )
        private lateinit var orderTitle: String
        private lateinit var episodeTitle: String
        private lateinit var episodeAction: String
        private lateinit var watchAction: String
        private lateinit var retryLabel: String
        private var retries = 0
        private val current = mutableStateOf(if (retry) ready.copy(
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(failed = true))),
        ) else ready)
        private val screen = mutableStateOf(firstScreen)
        private val restoreNonce = mutableLongStateOf(0L)
        private lateinit var scope: CoroutineScope
        private var openedAnimeId: Long? = null

        fun show() {
            compose.setContent {
                val inputMode = LocalInputModeManager.current
                LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
                scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                    YummyDroidTheme {
                        retryLabel = uiText(me.yummydroid.app.R.string.ui_retry)
                        orderTitle = uiText(UiStringKey.AnimeReleaseOrder)
                        episodeTitle = episode.localizedEpisodeTitle()
                        episodeAction = uiText(UiStringKey.Episodes)
                        watchAction = uiText(UiStringKey.Watch5af041)
                        TestDetailsScreen(
                            state = current.value,
                            screenUiState = screen.value,
                            retainedFocusRequestNonce = restoreNonce.longValue,
                            onRefresh = { error("Unexpected full refresh") },
                            onRetrySimilar = { retries++; current.value = ready },
                            onOpenAnime = { id ->
                                openedAnimeId = id
                                screen.value = secondScreen
                                current.value = ready.copy(
                                    details = LoadState.Ready(focusTestDetails(id)),
                                    detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
                                )
                            },
                        )
                    }
                }
            }
        }

        fun retryRecommendations() {
            val action = compose.onNodeWithText(retryLabel).performScrollTo()
            action.performSemanticsAction(SemanticsActions.RequestFocus)
            action.assertIsFocused().performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            action.assertDoesNotExist()
            compose.runOnIdle { assertEquals(1, retries) }
        }

        fun openWatchOrder() {
            val opener = compose.onNodeWithContentDescription(episodeAction).performScrollTo()
            compose.onNodeWithText(episodeTitle).assertDoesNotExist()
            opener.performSemanticsAction(SemanticsActions.RequestFocus)
            opener.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            compose.onNodeWithText(episodeTitle).assertIsDisplayed().pressDialogBack()
            compose.onNodeWithText(episodeTitle).assertDoesNotExist()
            opener.assertIsFocused()
            opener.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            compose.onNodeWithText(episodeTitle).assertIsDisplayed()
            compose.runOnIdle { current.value = ready.copy(videos = LoadState.Ready(listOf(episode))) }
            compose.onNodeWithText(episodeTitle).assertDoesNotExist()
            opener.assertDoesNotExist()
            compose.onNodeWithText(watchAction).assertIsFocused()
            val header = compose.onNodeWithText(orderTitle).performScrollTo()
            header.performSemanticsAction(SemanticsActions.RequestFocus)
            header.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            header.performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            compose.onNodeWithText("Season two").assertIsFocused()
        }

        fun scrollToRecommendations() {
            compose.runOnIdle {
                firstScreen.recommendationsScrollState.requestScrollToItem(10, 31)
                scope.launch { firstScreen.scrollState.scrollTo(firstScreen.scrollState.maxValue) }
            }
        }

        fun checkSelectionAfterLoading() {
            val selected = compose.onNodeWithText(if (watchOrder) "Season two" else "Recommendation 11")
            if (!watchOrder) selected.performSemanticsAction(SemanticsActions.RequestFocus)
            selected.assertIsDisplayed().assertIsFocused()
            var savedIndex = 0
            var savedOffset = 0
            compose.runOnIdle {
                savedIndex = firstScreen.recommendationsScrollState.firstVisibleItemIndex
                savedOffset = firstScreen.recommendationsScrollState.firstVisibleItemScrollOffset
                if (!watchOrder) assertTrue(savedIndex > 0)
            }
            selected.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            compose.runOnIdle {
                assertEquals(11L, openedAnimeId)
                assertEquals(0, secondScreen.recommendationsScrollState.firstVisibleItemIndex)
                val key = if (watchOrder) detailsRelatedAnimeFocusKey(DetailsFocusBlockKey.RelatedAnime, 11L)
                    else detailsAnimeRowFocusKey(DetailsFocusBlockKey.Recommendations, 11L)
                assertEquals(key, firstScreen.retainedFocusKey)
                screen.value = firstScreen
                current.value = ready.copy(details = LoadState.Loading, detailsExtras = LoadState.Loading)
            }
            // A complete Loading frame removes the row and its focus targets from composition.
            compose.waitForIdle()
            compose.runOnIdle {
                current.value = ready
                restoreNonce.longValue++
            }
            selected.assertIsDisplayed().assertIsFocused()
            if (watchOrder) {
                selected.performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
                compose.onNodeWithText("Season three").assertIsDisplayed().assertIsFocused()
                return
            }
            compose.runOnIdle {
                assertEquals(savedIndex, firstScreen.recommendationsScrollState.firstVisibleItemIndex)
                assertEquals(savedOffset, firstScreen.recommendationsScrollState.firstVisibleItemScrollOffset)
            }
            selected.performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
            compose.onNodeWithText("Recommendation 12").assertIsDisplayed().assertIsFocused()
            compose.onNodeWithText("Recommendation 12").performKeyInput {
                keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft)
            }
            selected.assertIsDisplayed().assertIsFocused()
        }
    }
}
