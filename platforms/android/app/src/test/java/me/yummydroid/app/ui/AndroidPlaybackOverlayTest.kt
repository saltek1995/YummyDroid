package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.media3.common.Player
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.AppRoute
import me.yummydroid.app.LoadState
import me.yummydroid.app.LoadedAnimeDetails
import me.yummydroid.app.NextTitlePlaybackCoordinator
import me.yummydroid.app.PipPlayerHandle
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.hostAnime
import me.yummydroid.app.hostAnimeDetails
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.prepareSavedTitle
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(qualifiers = "w900dp-h520dp-land-mdpi")
class AndroidPlaybackOverlayTest : RobolectricComposeFixture() {
    private val first = VideoVariant(
        41, 10, "North", playerId = 1, dubbing = "Studio", episode = "1",
        url = "https://north.invalid/first.mp4", index = 1, durationSeconds = 100, views = 0,
    )
    private val recording = first.copy(localPlaybackUrl = "file:///first.mp4", localBytes = 500)
    private val selections = mutableListOf<PlayerSelection>()
    private val seeks = mutableListOf<Long>()
    private var exits = 0
    private var retries = 0

    @Test
    fun remoteArrowsOnTheDownloadedTimelineUseTheSelectedStepAndKeepThePause() {
        val player = showPlayer(recording)
        compose.onNodeWithContentDescription("Player volume").assertDoesNotExist()
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        timeline.focus()
        timeline.press(Key.DirectionRight)
        timeline.press(Key.DirectionLeft)
        assertEquals(listOf(50_000L, 35_000L), seeks)
        assertFalse(player.playWhenReady)
        timeline.assertIsFocused().press(Key.Escape)
        assertEquals(1, exits)
    }

    @Test
    fun guestCanBackOutOfADifferentVoicesSourcePickerAndChooseWithoutRestarting() {
        val south = first.copy(id = 42, player = "South", playerId = 2, dubbing = "Dub", url = "https://south.invalid/1")
        val east = south.copy(id = 43, player = "East", playerId = 3, url = "https://east.invalid/1")
        showPlayer(first, listOf(first, south, east))
        val voice = compose.onNodeWithContentDescription("Voice")
        voice.performClick()
        val dub = compose.onNodeWithText("Dub")
        dub.performClick()
        val source = compose.onNodeWithText("Dub · South")
        source.focus()
        source.press(Key.Escape)
        dub.assertIsDisplayed()
        assertTrue(selections.isEmpty())
        dub.performClick()
        compose.onNodeWithText("Dub · East").performClick()
        voice.assertIsFocused()
        val change = selections.single()
        assertEquals(PlaybackChangeKind.Voice, change.kind)
        assertEquals(east, change.video)
        assertEquals(35_000L, change.positionMs)
        assertFalse(change.playWhenReady)
        assertEquals(0, exits)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h240dp-land-mdpi")
    fun longOfflineFailureScrollsBothWaysWithTheRemoteAndKeepsRetryAvailable() {
        showPlayer(recording, failure = "Cannot read this recording. ".repeat(9))
        compose.onNode(hasText("Open in browser") or hasContentDescription("Open in browser")).assertDoesNotExist()
        val retry = compose.onNodeWithTag(PLAYER_SHELL_ERROR_RETRY_TAG)
        retry.assertIsFocused()
        val message = compose.onNodeWithTag(PLAYER_SHELL_ERROR_MESSAGE_TAG)
        message.focus()
        val axis = SemanticsProperties.VerticalScrollAxisRange
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(axis), useUnmergedTree = true)
        fun offset() = scroll.fetchSemanticsNode().config[axis].value()
        val top = offset()
        message.press(Key.DirectionDown)
        assertTrue(offset() > top)
        message.assertIsFocused().press(Key.DirectionUp)
        assertEquals(top, offset())
        retry.assertIsDisplayed().performClick()
        assertEquals(1, retries)
        assertEquals(0, exits)
    }

    @Test
    fun pictureInPicturePausesBufferingAndStepsOnlyToCurrentDownloadedNeighbours() {
        val second = recording.copy(id = 42, episode = "2", index = 2, localPlaybackUrl = "file:///second.mp4")
        val player = TestTransportPlayer()
        var current by mutableStateOf(recording)
        val starts = mutableListOf<Pair<Long, Long>>()
        var controlsVisible = true
        lateinit var handle: PipPlayerHandle
        lateinit var navigation: AppNavigationController
        setEnglishContent {
            navigation = LocalAppNavigationController.current
            val (previous, next) = findAdjacentPlayerVideos(current, listOf(recording, second), current.groupKey)
            handle = rememberNativePipPlayerHandle(
                LocalContext.current, player, { null }, rememberNativePlayerPlaybackActions(player),
                current, previous, next,
            ) { selected, position ->
                assertFalse(player.playWhenReady)
                starts += selected.id to position
                current = selected
            }
        }
        compose.waitForIdle()
        val unbind = navigation.bindPlayerInput(
            PlayerInputController({ controlsVisible }, { controlsVisible = false; true }, { false }),
        )
        try {
            compose.runOnIdle {
                player.transition(Player.STATE_BUFFERING)
                assertFalse(handle.isRemotePlayback)
                assertFalse(handle.isPlaying)
                assertTrue(handle.showPause)
                handle.hideAppControls()
                assertFalse(controlsVisible)
                handle.pause()
                assertFalse(handle.showPause)
                handle.play()
                assertTrue(handle.showPause)
                assertFalse(handle.canPlayPreviousEpisode)
                assertTrue(handle.canPlayNextEpisode)
                handle.playNextEpisode()
            }
            compose.runOnIdle {
                assertFalse(handle.canPlayNextEpisode)
                assertTrue(handle.canPlayPreviousEpisode)
                handle.playNextEpisode()
                handle.playPreviousEpisode()
            }
            assertEquals(listOf(second.id to 0L, recording.id to 0L), starts)
        } finally {
            unbind()
            player.release()
        }
    }

    @Test
    fun anotherVoiceOfTheSameNamedFinaleDoesNotSuppressTheNextTitle() {
        val finale = first.copy(episode = "Finale")
        val alternate = finale.copy(id = 42, dubbing = "Dub", index = 2)
        val flow = showTitleFlow(finale, listOf(finale, alternate))
        compose.runOnIdle { assertTrue(flow.coordinator.onPlaybackCompleted(finale)) }
        awaitDisplayedText("Anime 20")
        compose.onNodeWithText("Not now").performClick()
        compose.onNodeWithText("Anime 20").assertDoesNotExist()
        assertTrue(flow.starts.isEmpty())
    }

    @Test
    fun aBonusListedAfterTheNumberedEpisodeDefersThePromptUntilItsOwnEnd() {
        val bonus = first.copy(id = 42, episode = "Bonus", index = 0)
        val videos = listOf(bonus, first)
        assertEquals(bonus, findAdjacentPlayerVideos(first, videos, first.groupKey).second)
        val flow = showTitleFlow(first, videos)
        compose.runOnIdle {
            assertFalse(flow.coordinator.onPlaybackCompleted(first))
            assertTrue(flow.requests.isEmpty())
            flow.state = flow.state.copy(route = AppRoute.Player(bonus, "Series"))
            assertTrue(flow.coordinator.onPlaybackCompleted(bonus))
        }
        awaitDisplayedText("Anime 20")
        compose.onNodeWithText("Watch").performClick()
        assertEquals(listOf(20L), flow.starts.map { it.animeId })
    }

    @Test
    fun unnumberedOfflineFinaleReloadsMissingDetailsAndRejectsConfirmationFromAPreviousViewer() {
        val finale = recording.copy(episode = "Finale", index = 0)
        val prelude = finale.copy(id = 40, episode = "Prelude", localPlaybackUrl = "file:///prelude.mp4")
        val alternate = prelude.copy(id = 44, dubbing = "Dub", localPlaybackUrl = "file:///dub.mp4")
        val flow = showTitleFlow(finale, listOf(alternate, finale, prelude))
        compose.runOnIdle { assertTrue(flow.coordinator.onPlaybackCompleted(finale)) }
        awaitDisplayedText("Anime 20")
        assertEquals(listOf(10L to true, 20L to true), flow.requests)
        compose.runOnIdle { flow.state = flow.state.copy(contentSessionRevision = 1) }
        compose.onNodeWithText("Watch").performClick()
        compose.onNodeWithText("Anime 20").assertDoesNotExist()
        assertTrue(flow.starts.isEmpty())
        compose.runOnIdle { assertTrue(flow.coordinator.onPlaybackCompleted(finale)) }
        awaitDisplayedText("Anime 20")
        compose.onNodeWithText("Watch").performClick()
        assertEquals("file:///next.mp4", flow.starts.single().localPlaybackUrl)
    }

    @Test
    fun timingOutAndFailingTheLookupReportOnceWhileLeavingThePlayerCancelsSilently() {
        var fail = false
        val flow = showTitleFlow(first, listOf(first)) {
            if (fail) throw IOException("Offline")
            awaitCancellation()
        }
        compose.runOnIdle { flow.coordinator.onPlaybackCompleted(first) }
        compose.mainClock.advanceTimeBy(10_100)
        compose.runOnIdle {
            assertEquals(listOf(first.animeId), flow.failures)
            flow.coordinator.cancel()
            flow.coordinator.onPlaybackCompleted(first)
        }
        compose.runOnIdle {
            flow.coordinator.cancel()
            assertEquals(1, flow.failures.size)
            fail = true
            flow.coordinator.onPlaybackCompleted(first)
        }
        compose.runOnIdle {
            assertEquals(listOf(first.animeId, first.animeId), flow.failures)
            assertTrue(flow.starts.isEmpty())
        }
    }

    private fun showPlayer(
        video: VideoVariant, available: List<VideoVariant> = listOf(video), failure: String? = null,
    ): TestTransportPlayer {
        val player = TestTransportPlayer().apply { pause() }
        val engine = AndroidMedia3Engine(player).apply { refresh() }
        val input = VideoInput(video.localPlaybackUrl.ifEmpty { video.url }, startMs = player.currentPosition)
        val item = PlayerItem(
            "Series", video, available, input, seekSeconds = 15, playWhenReady = false,
            offlineOnly = video.isOfflineAvailable, error = failure,
        )
        val events = PlayerEvents(
            back = { exits++ }, retry = { retries++ }, select = { selections += it }, seek = { seeks += it },
            progress = { _, _ -> }, ended = {}, openBrowser = { error("Unexpected external navigation") },
        )
        setEnglishContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            ClientVideoPlayer(item, events, { engine }) { _, modifier -> Box(modifier) }
        }
        compose.waitForIdle()
        return player
    }

    private fun SemanticsNodeInteraction.focus() =
        performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()

    private fun SemanticsNodeInteraction.press(key: Key) = performKeyInput { pressKey(key) }

    private fun showTitleFlow(
        current: VideoVariant,
        videos: List<VideoVariant>,
        loadNext: suspend () -> LoadedAnimeDetails = {
            val next = recording.copy(id = 51, animeId = 20, localPlaybackUrl = "file:///next.mp4")
            OfflineTitle(hostAnime(20), listOf(next, recording)).prepareSavedTitle()
        },
    ): TitleFlow {
        lateinit var flow: TitleFlow
        setEnglishContent {
            val scope = rememberCoroutineScope()
            flow = remember { TitleFlow(scope, current, videos, loadNext) }
            flow.state.nextTitleSuggestion?.let { offer ->
                PlayerNextTitleDialog(
                    offer, { flow.coordinator.confirm(offer.requestId) }, { flow.coordinator.dismiss(offer.requestId) },
                )
            }
        }
        compose.waitForIdle()
        return flow
    }

    private class TitleFlow(
        scope: CoroutineScope,
        current: VideoVariant,
        videos: List<VideoVariant>,
        loadNext: suspend () -> LoadedAnimeDetails,
    ) {
        var state by mutableStateOf(
            YummyDroidUiState(
                route = AppRoute.Player(current, "Series"), videos = LoadState.Ready(videos),
                forcedOfflineMode = current.isOfflineAvailable,
                playerStream = LoadState.Ready(ResolvedVideoStream(current.localPlaybackUrl.ifEmpty { current.url }, null, emptyMap())),
            ),
        )
        val requests = mutableListOf<Pair<Long, Boolean>>()
        val starts = mutableListOf<VideoVariant>()
        val failures = mutableListOf<Long>()
        val coordinator = NextTitlePlaybackCoordinator(
            scope, { state }, { state = it(state) },
            loadAnime = { id, offline ->
                requests += id to offline
                if (id == current.animeId) {
                    val related = listOf(10L, 20L).map { RelatedAnime(it, "Series", "", null, null, "", "", "", it == 10L) }
                    LoadedAnimeDetails(hostAnimeDetails(id).copy(relatedAnime = related), videos)
                } else loadNext()
            },
            startPlayback = { _, video -> starts += video }, onUnavailable = { failures += it },
        )
    }
}
