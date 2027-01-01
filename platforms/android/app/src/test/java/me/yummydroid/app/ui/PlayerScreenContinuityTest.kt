package me.yummydroid.app.ui

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.ui.PlayerView
import me.yummydroid.app.LoadState
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.PlayerEpisodeResumeChoice
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class PlayerScreenContinuityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun episodeResumeDialogOffersBothPositionsWithoutReplacingThePlayer() {
        val first = video(1, "CVH")
        val second = first.copy(id = 2, episode = "2", index = 2)
        val choice = PlayerEpisodeResumeChoice(second, 25_000L, PreferredQuality.P720)
        val selected = mutableStateOf(state(first, listOf(first, second)))
        val selectedPositions = mutableListOf<Long>()
        val actions = PlayerScreenActions(
            onSelectGroup = {}, onSelection = {},
            onChooseResumePosition = { position ->
                selectedPositions += position
                selected.value = selected.value.copy(episodeResumeChoice = null)
            },
            onToggleVideoSubscription = {}, onRetry = {}, onPlaybackFailed = { _, _, _ -> },
            onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = { _, _, _ -> },
            onEnterPictureInPicture = {}, onSettingsChange = {}, onBack = {}, onRegisterModalInputActionHandler = {},
        )
        var episodeLabel = ""
        var resumeLabel = ""
        var startOverLabel = ""
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    episodeLabel = second.localizedEpisodeTitle()
                    resumeLabel = uiText(R.string.client_episode_resume, formatPlaybackTime(choice.positionMs))
                    startOverLabel = uiText(UiStringKey.FromStart)
                    PlayerScreen(selected.value, actions)
                }
            }
        }

        val original = compose.runOnIdle { assertNotNull(findPlayer(compose.activity.window.decorView)) }
        compose.runOnIdle { selected.value = selected.value.copy(episodeResumeChoice = choice) }
        compose.onNodeWithText(episodeLabel).assertIsDisplayed()
        compose.onNodeWithText(resumeLabel).performClick()
        compose.runOnIdle { selected.value = selected.value.copy(episodeResumeChoice = choice) }
        compose.onNodeWithText(startOverLabel).performClick()
        compose.runOnIdle {
            assertSame(original, findPlayer(compose.activity.window.decorView))
            assertEquals(listOf(25_000L, 0L), selectedPositions)
        }
    }

    @Config(qualifiers = "w1024dp-h640dp-land")
    @Test fun pendingAndFailedSelectionKeepTheSurfaceAndSourceMenuUsable() =
        checkPendingAndFailedSelection(compact = false)

    @Config(qualifiers = "w320dp-h640dp-port")
    @Test fun pendingAndFailedSelectionKeepTheSurfaceAndSourceMenuUsableViaMore() =
        checkPendingAndFailedSelection(compact = true)

    private fun checkPendingAndFailedSelection(compact: Boolean) {
        val first = video(1, "CVH")
        val second = video(2, "Kodik")
        val third = video(3, "Alloha")
        val selected = mutableStateOf(state(first, listOf(first, second, third)))
        val intents = mutableListOf<Pair<Long, Boolean>>()
        val selections = mutableListOf<Long>()
        var retries = 0
        val actions = PlayerScreenActions(
            onSelectGroup = {}, onSelection = { selections += it.video.id }, onChooseResumePosition = {},
            onToggleVideoSubscription = {}, onRetry = { retries++ },
            onPlaybackFailed = { _, _, _ -> }, onPlaybackStarted = {}, onPlaybackEnded = {},
            onPlaybackProgress = { _, _, _ -> }, onEnterPictureInPicture = {},
            onSettingsChange = {}, onBack = {}, onRegisterModalInputActionHandler = {},
            onPlayerControlIntentChanged = { target, play -> intents += target.id to play },
        )
        val navigation = AppNavigationController()
        var sourceLabel = ""
        var moreLabel = ""
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides navigation) {
                YummyDroidTheme {
                    sourceLabel = uiText(R.string.player_source)
                    moreLabel = uiText(R.string.player_more)
                    PlayerScreen(selected.value, actions)
                }
            }
        }
        val view = compose.runOnIdle { assertNotNull(findPlayer(compose.activity.window.decorView)) }
        val surface = assertNotNull(view.videoSurfaceView)
        if (compact) {
            compose.onNodeWithContentDescription(sourceLabel).assertDoesNotExist()
            compose.onNodeWithContentDescription(moreLabel).performClick()
        }
        compose.onNodeWithContentDescription(sourceLabel).performClick()
        // The toolbar also shows the current source while the picker is open.
        fun sourceOption(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(isDialog()))
        sourceOption("Alloha").assertIsDisplayed()
        compose.runOnIdle {
            selected.value = selected.value.copy(video = second, streamState = LoadState.Loading)
        }
        sourceOption("Alloha").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(view, findPlayer(compose.activity.window.decorView))
            assertSame(surface, view.videoSurfaceView)
            selected.value = selected.value.copy(video = third, streamState = LoadState.Error("Fixture replacement failed"))
        }
        sourceOption("Alloha").assertIsDisplayed()
        sourceOption("Kodik").performClick()
        compose.onNodeWithText("Fixture replacement failed").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(second.id), selections)
            assertSame(view, findPlayer(compose.activity.window.decorView))
            assertSame(surface, view.videoSurfaceView)
            val input = assertNotNull(navigation.playerInputController)
            assertTrue(input.handleInput(InputActionEvent(InputAction.Play)))
            assertEquals(3L to true, intents.last())
            assertEquals(1, retries)
        }
    }

    @Test fun resolverDetailsAreShownWithoutExposingRawRequests() {
        val first = video(1, "CVH")
        val message = mutableStateOf("Offline stream unavailable")
        val actions = PlayerScreenActions(
            onSelectGroup = {}, onSelection = {}, onChooseResumePosition = {},
            onToggleVideoSubscription = {}, onRetry = {}, onPlaybackFailed = { _, _, _ -> },
            onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = { _, _, _ -> },
            onEnterPictureInPicture = {}, onSettingsChange = {}, onBack = {}, onRegisterModalInputActionHandler = {},
        )
        var fallback = ""
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    fallback = uiText(R.string.ui_playback_player_error)
                    PlayerScreen(state(first, listOf(first)).copy(streamState = LoadState.Error(message.value)), actions)
                }
            }
        }
        compose.onNodeWithText(message.value).assertIsDisplayed()
        for (detail in listOf("https://media.test/video?signature=private", "Cookie: private", "Bearer private")) {
            compose.runOnIdle { message.value = detail }
            compose.onNodeWithText(fallback).assertIsDisplayed()
            compose.onNodeWithText("private", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun displayPreparationMaskKeepsTheSurfaceAttachedWithoutNativeControls() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val view = android.view.LayoutInflater.from(android.view.ContextThemeWrapper(context, R.style.Theme_YummyDroid_Player))
            .inflate(R.layout.yummy_player_view, android.widget.FrameLayout(context), false) as PlayerView
        val surface = assertNotNull(view.videoSurfaceView)
        assertTrue(!view.useController)
        view.setVideoPreparationMaskVisible(true)
        val mask = assertNotNull(view.findViewById<View>(R.id.yummy_player_video_preparation_mask))
        assertSame<Any?>(view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame), mask.parent)
        assertSame(surface, view.videoSurfaceView)
        assertEquals(View.VISIBLE, mask.visibility)
        view.setVideoPreparationMaskVisible(false)
        assertEquals(View.GONE, mask.visibility)
        assertSame(surface, view.videoSurfaceView)
    }

    private fun findPlayer(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayer(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun video(id: Long, source: String) = VideoVariant(
        id = id, animeId = 10, player = source, dubbing = "Fixture voice", episode = "1",
        url = "", index = 1, durationSeconds = 1440, views = 0,
    )

    // A missing file races the first assertion by replacing the controls with the error toolbar.
    private val clip by lazy {
        val file = compose.activity.cacheDir.resolve("continuity.mp4")
        checkNotNull(javaClass.getResourceAsStream("/media/realtime-buffer/av-180s.mp4")).use { source ->
            file.outputStream().use { source.copyTo(it) }
        }
        android.net.Uri.fromFile(file).toString()
    }

    private fun state(video: VideoVariant, videos: List<VideoVariant>) = PlayerScreenState(
        animeTitle = "Fixture anime", video = video, interactive = true, settings = AppSettings(),
        startPositionMs = 0, preferredQuality = PreferredQuality.Auto, allVideos = videos,
        selectedGroup = video.groupKey,
        streamState = LoadState.Ready(ResolvedVideoStream(clip, "video/mp4", emptyMap())),
        playbackMetadataLoading = false, resumeChoicePositionMs = null, playWhenReady = false,
        isInPictureInPicture = false, forcedOfflineMode = false, allowSubscriptions = false,
        canUsePictureInPicture = false,
    )
}
