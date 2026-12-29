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
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RatingDetails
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
        val firstScreen = DetailsScreenUiState()
        val secondScreen = DetailsScreenUiState()
        val recommendations = (1..20).map { recommendation(it) }
        val related = if (watchOrder) listOf(
            RelatedAnime(11, "Season two", "", 2025, null, "TV", "", "Sequel", false),
            RelatedAnime(12, "Season three", "", 2026, null, "TV", "", "Sequel", false),
        ) else emptyList()
        val episode = VideoVariant(
            id = 1, animeId = 1, player = "Local", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = 1440, views = 0,
        )
        val ready = YummyDroidUiState(
            details = LoadState.Ready(details(1).copy(relatedAnime = related)),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(recommendations))),
            videos = LoadState.Ready(if (watchOrder) listOf(episode, episode.copy(id = 2, episode = "2", index = 2)) else emptyList()),
            selectedVideoGroup = episode.groupKey,
        )
        lateinit var orderTitle: String
        lateinit var episodeTitle: String
        lateinit var episodeAction: String
        lateinit var watchAction: String
        lateinit var retryLabel: String
        var retries = 0
        val current = mutableStateOf(if (retry) ready.copy(
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(failed = true))),
        ) else ready)
        val screen = mutableStateOf(firstScreen)
        val restoreNonce = mutableLongStateOf(0L)
        lateinit var scope: CoroutineScope
        var openedAnimeId: Long? = null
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
                    DetailsScreenModern(
                        state = current.value,
                        screenUiState = screen.value,
                        interactive = true,
                        activeFocusRequestNonce = 0L,
                        retainedFocusRequestNonce = restoreNonce.longValue,
                        onRefresh = { error("Unexpected full refresh") },
                        onRetrySimilar = { retries++; current.value = ready },
                        onOpenAnime = { id ->
                            openedAnimeId = id
                            screen.value = secondScreen
                            current.value = ready.copy(
                                details = LoadState.Ready(details(id)),
                                detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
                            )
                        },
                        onOpenLogin = {},
                        onTitleCatalog = { _, _ -> },
                        onSelectVideoGroup = {},
                        onPlayVideo = {},
                        onPlayVideoAt = { _, _ -> },
                        onSelectAnimeListMark = {},
                        onToggleFavorite = {},
                        onSetAnimeRating = {},
                        onAddAnimeComment = {},
                        onToggleVideoSubscription = {},
                        onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
                        onDownloadAllVideos = {},
                        onResetAnimeWatchProgress = {},
                        onRegisterModalInputActionHandler = {},
                    )
                }
            }
        }

        if (retry) {
            val action = compose.onNodeWithText(retryLabel).performScrollTo()
            action.performSemanticsAction(SemanticsActions.RequestFocus)
            action.assertIsFocused().performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            action.assertDoesNotExist()
            compose.runOnIdle { assertEquals(1, retries) }
        }
        if (watchOrder) {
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
        } else {
            compose.runOnIdle {
                firstScreen.recommendationsScrollState.requestScrollToItem(10, 31)
                scope.launch { firstScreen.scrollState.scrollTo(firstScreen.scrollState.maxValue) }
            }
        }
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

    private fun recommendation(id: Int) = Anime(
        id = id.toLong(), title = "Recommendation $id", description = "", posterUrl = "",
        animeUrl = "", year = null, rating = null, views = 0, status = "", type = "",
        genres = emptyList(), blockedIn = emptyList(),
    )

    private fun details(id: Long) = AnimeDetails(
        id = id, title = "Anime $id", otherTitles = emptyList(), description = "", posterUrl = "",
        backdropUrl = null, year = null, rating = null, views = 0, status = "", type = "", minAge = "",
        genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 0,
        episodeCount = 0, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
        studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
        translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
    )
}
