package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w390dp-h844dp-mdpi")
class DetailsVoiceSubscriptionsTest {
    @get:Rule val compose = createComposeRule()

    private val details = AnimeDetails(
        id = 7, title = "Fixture", otherTitles = emptyList(), description = "", posterUrl = "",
        backdropUrl = null, year = 2025, rating = null, views = 0, status = "ongoing", type = "TV", minAge = "",
        genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 2,
        episodeCount = 12, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
        studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
        translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
    )
    private val video = VideoVariant(
        id = 1, animeId = 7, player = "Kodik", dubbing = "Studio", episode = "1",
        url = "", index = 1, durationSeconds = null, views = 0,
    )
    private val signedIn = YummyDroidUiState(
        details = LoadState.Ready(details),
        auth = AuthUiState(profile = UserProfile(1, "Local", "")),
        videos = LoadState.Ready(listOf(video, video.copy(id = 2, episode = "2", index = 2, subscribed = true))),
    )
    private val current = mutableStateOf(signedIn)
    private val action = "New episode subscriptions"

    private fun show(toggle: (VideoVariant) -> Unit = {}) {
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ShelfTheme {
                    DetailsScreenModern(
                        current.value, remember { DetailsScreenUiState() }, interactive = true, activeFocusRequestNonce = 0L,
                        onRefresh = {}, onOpenAnime = {}, onOpenLogin = {},
                        onTitleCatalog = { _, _ -> },
                        onSelectVideoGroup = {}, onPlayVideo = {}, onPlayVideoAt = { _, _ -> },
                        onSelectAnimeListMark = {},
                        onToggleFavorite = {}, onSetAnimeRating = {}, onAddAnimeComment = {},
                        onToggleVideoSubscription = toggle,
                        onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
                        onDownloadAllVideos = {}, onResetAnimeWatchProgress = {}, onRegisterModalInputActionHandler = {},
                    )
                }
            }
        }
    }

    @Test fun oneActionOpensCurrentSourcesAndBackRestoresTheTrigger() {
        val requests = mutableListOf<VideoVariant>()
        show { requests += it }
        val opener = compose.onNodeWithContentDescription(action)
        compose.onNodeWithText("Subscriptions").assertIsDisplayed()
        opener.performSemanticsAction(SemanticsActions.RequestFocus)
        opener.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNode(hasDialogTitle(action)).assertIsDisplayed()
        val row = compose.onNodeWithText("Studio · Kodik")
        row.assertIsSelected().performClick()
        compose.runOnIdle {
            assertEquals(listOf(video.copy(subscribed = true)), requests)
            current.value = signedIn.copy(videos = LoadState.Ready(listOf(video)))
        }
        row.assertIsNotSelected()
        compose.runOnIdle { pressDialogBack() }
        compose.onNode(hasDialogTitle(action)).assertDoesNotExist()
        opener.assertIsFocused()
    }

    @Test fun viewerChangesCloseTheDialogAndIneligibleStatesHideTheAction() {
        show()
        val opener = compose.onNodeWithContentDescription(action)
        opener.performClick()
        compose.onNode(hasDialogTitle(action)).assertIsDisplayed()
        compose.runOnIdle { current.value = signedIn.copy(auth = AuthUiState(profile = UserProfile(2, "Other", ""))) }
        compose.onNode(hasDialogTitle(action)).assertDoesNotExist()
        opener.assertIsDisplayed()
        for (state in listOf(
            signedIn.copy(auth = AuthUiState()),
            signedIn.copy(forcedOfflineMode = true),
            signedIn.copy(networkUnavailable = true),
            signedIn.copy(details = LoadState.Ready(details.copy(status = "completed"))),
            signedIn.copy(videos = LoadState.Loading),
            signedIn.copy(videos = LoadState.Ready(listOf(video.copy(animeId = 42)))),
        )) {
            compose.runOnIdle { current.value = state }
            opener.assertDoesNotExist()
        }
        compose.runOnIdle { current.value = signedIn }
        opener.assertIsDisplayed()
        compose.onNode(hasDialogTitle(action)).assertDoesNotExist()
    }
}
