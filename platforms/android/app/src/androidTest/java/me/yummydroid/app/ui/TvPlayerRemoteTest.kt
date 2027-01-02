package me.yummydroid.app.ui

import android.net.Uri
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import me.yummydroid.app.AppRoute
import me.yummydroid.app.LoadState
import me.yummydroid.app.MainActivityInputRouter
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class TvPlayerRemoteTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val router = MainActivityInputRouter()
    private val selections = mutableListOf<PlayerSelection>()
    private val saved = mutableMapOf<Long, Long>()
    private var exits = 0
    private lateinit var playPause: String
    private lateinit var seekForward: String
    private lateinit var nextEpisode: String
    private lateinit var sources: String
    private lateinit var quality: String
    private lateinit var resolveSelection: () -> Unit
    private lateinit var voices: String
    private lateinit var more: String
    private lateinit var clientInput: ClientInput
    private lateinit var skip: String
    private lateinit var watch: String

    @Test
    fun hiddenTransportLeavesTheFirstArrowAndOkWithTheOpeningPrompt() {
        val opening = VideoSkipSegment(VideoSkipKind.Opening, 20_000L, 55_000L)
        withPlayer(listOf(opening)) { _, _ ->
            val prompt = compose.onNodeWithText(skip)
            prompt.performSemanticsAction(SemanticsActions.RequestFocus)
            press(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithContentDescription(seekForward).assertDoesNotExist()
            prompt.assertIsDisplayed().assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithText(watch).assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            prompt.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.waitUntil(5_000) {
                compose.runOnUiThread {
                    val current = checkNotNull(player())
                    !current.playWhenReady && abs(current.currentPosition - opening.endMs) <= 1_000L
                }
            }
            prompt.assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, exits) }
        }
    }

    @Test
    fun mediaButtonCancelsAutomaticSkipAndStillStartsPlayback() {
        val opening = VideoSkipSegment(VideoSkipKind.Opening, 20_000L, 55_000L)
        withPlayer(listOf(opening), autoSkip = true) { first, _ ->
            compose.onNodeWithText(skip, substring = true).assertIsDisplayed()
            compose.onNodeWithText(skip).assertDoesNotExist()
            press(KeyEvent.KEYCODE_MEDIA_PLAY)
            awaitPlaying(first.id, 30_250L)
            compose.onNodeWithText(skip).assertIsDisplayed()
            compose.onNodeWithText(watch).assertIsDisplayed()
        }
    }

    @Test
    fun keyboardPlaybackShortcutsWorkWithHiddenTransport() = withPlayer { _, _ ->
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription(playPause).assertDoesNotExist()
        press(KeyEvent.KEYCODE_SPACE)
        compose.waitUntil(5_000) { compose.runOnUiThread { player()?.isPlaying == true } }
        press(KeyEvent.KEYCODE_K)
        compose.waitUntil(5_000) { compose.runOnUiThread { player()?.playWhenReady == false } }
        compose.runOnIdle {
            assertTrue(checkNotNull(player()).currentPosition in 30_000L..36_000L)
            assertTrue(selections.isEmpty())
            assertEquals(0, exits)
        }
    }

    @Test
    fun dedicatedPlayAfterTheLastFrameStartsTheSameEpisodeAgain() = withPlayer { first, _ ->
        reachEndWithHiddenTransport()
        replay(first, KeyEvent.KEYCODE_MEDIA_PLAY)
    }

    @Test
    fun firstOkAfterTheEndReplaysWithoutAnExtraPress() = withPlayer { first, _ ->
        reachEndWithHiddenTransport()
        replay(first, KeyEvent.KEYCODE_DPAD_CENTER)
    }

    @Test
    fun endOfEpisodeAcceptsTheFirstArrowAndBack() = withPlayer { _, _ ->
        reachEndWithHiddenTransport()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(seekForward).assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        compose.runOnIdle { assertEquals(1, exits) }
    }

    private fun reachEndWithHiddenTransport() {
        compose.runOnIdle {
            val current = checkNotNull(player())
            current.seekTo(current.duration - 2_500L)
        }
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription(playPause).assertDoesNotExist()
        compose.waitUntil(15_000) {
            compose.runOnUiThread { player()?.playbackState == Player.STATE_ENDED }
        }
        compose.onNodeWithContentDescription(playPause).assertIsFocused()
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
    }

    private fun replay(first: VideoVariant, key: Int) {
        press(key)
        compose.waitUntil(15_000) {
            compose.runOnUiThread {
                val current = player()
                current?.currentMediaItem?.mediaId == "video:${first.id}" && current.isPlaying &&
                    current.currentPosition in 50L..5_000L
            }
        }
        compose.runOnIdle {
            val replay = selections.single()
            assertEquals(PlaybackChangeKind.Replay, replay.kind)
            assertEquals(first.id, replay.video.id)
            assertEquals(0L, replay.positionMs)
            assertTrue(replay.playWhenReady)
            assertEquals(0, exits)
        }
    }

    @Test
    fun sourceChangeAcceptsTheFirstArrowAndOkWithoutHidingControls() = withSources { first, second ->
        val opener = selectOtherSource(first, second)
        compose.runOnIdle { resolveSelection() }
        awaitPaused(second, 30_000L)
        compose.onNodeWithContentDescription(opener).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        if (hasButton(quality)) {
            compose.onNodeWithContentDescription(quality).assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.assertPlayerMenuAbove(quality)
            popupPress(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNode(hasText("360p") and hasAnyAncestor(isPopup())).assertIsFocused()
            popupPress(KeyEvent.KEYCODE_DPAD_CENTER)
            compose.runOnIdle { assertEquals(PlaybackChangeKind.Quality, selections.last().kind) }
            awaitPaused(second, 30_000L)
            compose.onNodeWithContentDescription(quality).assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
        }
        compose.onNodeWithContentDescription(seekForward).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitPaused(second, 45_000L)
    }

    @Test
    fun resolvingDuringPlaybackLeavesTheReopenedSourcePickerInControl() = withSources { first, second ->
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitPlaying(first.id, 30_250L)
        selectOtherSource(first, second)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.assertPlayerMenuAbove(sources)
        compose.runOnIdle { resolveSelection() }
        awaitPlaying(second.id, 30_250L)
        sourceRow(second).assertIsFocused()
        moveBetweenSources(second, first)
        popupPress(KeyEvent.KEYCODE_BACK)
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.onNodeWithContentDescription(if (hasButton(sources)) sources else more).assertIsFocused()
        compose.runOnIdle { assertEquals(1, selections.size) }
    }

    private fun withSources(test: (VideoVariant, VideoVariant) -> Unit) =
        withPlayer(alternative = PlaybackChangeKind.Source, test = test)

    private fun hasButton(label: String) = compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()

    private fun selectOtherSource(first: VideoVariant, second: VideoVariant): String {
        val opener = if (hasButton(sources)) sources else more
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(seekForward).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        if (hasButton(quality)) press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(opener).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        if (opener == more) {
            if (compose.onAllNodes(hasContentDescription(quality) and isFocused()).fetchSemanticsNodes().isNotEmpty()) {
                popupPress(KeyEvent.KEYCODE_DPAD_DOWN)
            }
            compose.onNodeWithContentDescription(sources).assertIsFocused()
            popupPress(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        compose.assertPlayerMenuAbove(opener)
        moveBetweenSources(first, second)
        popupPress(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.onNodeWithContentDescription(sources).assertIsFocused()
        compose.runOnIdle { assertEquals(PlaybackChangeKind.Source, selections.single().kind) }
        return opener
    }

    private fun sourceRow(video: VideoVariant) = compose.onNode(hasText(video.player) and hasAnyAncestor(isPopup()))

    private fun moveBetweenSources(from: VideoVariant, to: VideoVariant) {
        val current = sourceRow(from).assertIsFocused().fetchSemanticsNode()
        val target = sourceRow(to)
        val down = current.boundsInRoot.top < target.fetchSemanticsNode().boundsInRoot.top
        popupPress(if (down) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
        target.assertIsFocused()
    }

    @Test
    fun remoteSeeksAndChangesVoiceWhilePausedThenBackHidesControlsBeforeLeaving() = withPlayer { first, second ->
        val play = compose.onNodeWithContentDescription(playPause)
        play.assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        play.assertDoesNotExist()
        compose.runOnIdle { clientInput.pointerUsed() }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        play.assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { assertTrue(clientInput.showsFocus(androidx.compose.ui.input.InputMode.Keyboard)) }
        compose.runOnIdle { assertFalse(checkNotNull(player()).playWhenReady) }

        press(KeyEvent.KEYCODE_DPAD_UP)
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        timeline.assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        awaitPaused(first, 15_000L)
        timeline.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitPaused(first, 30_000L)
        press(KeyEvent.KEYCODE_BACK)
        play.assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        play.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(seekForward).assertIsFocused()
        press(KeyEvent.KEYCODE_ENTER)
        awaitPaused(first, 45_000L)

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val opener = if (hasButton(voices)) voices else more
        openVoices(opener, first)
        popupPress(KeyEvent.KEYCODE_DPAD_DOWN)
        voiceRow(second).assertIsFocused()
        popupPress(KeyEvent.KEYCODE_BACK)
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.onNodeWithContentDescription(opener).assertIsFocused()
        compose.runOnIdle {
            assertTrue(selections.isEmpty())
            assertEquals(0, exits)
        }
        openVoices(opener, first)
        popupPress(KeyEvent.KEYCODE_DPAD_DOWN)
        voiceRow(second).assertIsFocused()
        popupPress(KeyEvent.KEYCODE_ENTER)
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.runOnIdle {
            val selection = selections.single()
            assertEquals(PlaybackChangeKind.Voice, selection.kind)
            assertEquals(second.id, selection.video.id)
            assertFalse(selection.playWhenReady)
            assertTrue(abs(selection.positionMs - 45_000L) <= 1_000L)
        }
        awaitPaused(second, 45_000L)
        compose.onNodeWithContentDescription(opener).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithContentDescription(seekForward).assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        play.assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, exits) }
        press(KeyEvent.KEYCODE_BACK)
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test
    fun playingWithHiddenControlsKeepsSavingTheCurrentEpisode() = withPlayer { first, _ ->
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitPlaying(first.id, 30_500L)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription(playPause).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(15_100L)
        compose.runOnIdle {
            assertEquals(0, exits)
            assertTrue(checkNotNull(player()).isPlaying)
            assertTrue("No periodic checkpoint: $saved", (saved[first.id] ?: 0L) >= 30_500L)
        }
    }

    @Test
    fun leavingWithTheRemoteSavesTheLastFrameBeforeTheFirstTimerTick() = withPlayer { first, _ ->
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitPlaying(first.id, 30_500L)
        press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        val paused = compose.runOnIdle { checkNotNull(saved[first.id]) }
        assertTrue(paused >= 30_500L)
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitPlaying(first.id, paused + 500L)
        press(KeyEvent.KEYCODE_BACK)
        if (exits == 0) press(KeyEvent.KEYCODE_BACK)
        compose.runOnIdle {
            assertEquals(1, exits)
            assertTrue("Exit lost progress after $paused ms: $saved", checkNotNull(saved[first.id]) > paused)
        }
    }

    @Test
    fun advancingWithTheRemoteSavesTheOutgoingEpisode() = withPlayer(alternative = PlaybackChangeKind.Episode) { first, second ->
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitPlaying(first.id, 30_500L)
        val next = compose.onNodeWithContentDescription(nextEpisode)
        next.performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitPlaying(second.id, 250L)
        compose.runOnIdle { assertTrue("Wrong episode saved: $saved", (saved[first.id] ?: 0L) >= 30_500L) }
        compose.onNodeWithContentDescription(playPause).assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertFalse(checkNotNull(player()).playWhenReady) }
    }

    private fun awaitPlaying(id: Long, position: Long) {
        compose.waitUntil(10_000) {
            compose.runOnUiThread {
                val current = player()
                current?.currentMediaItem?.mediaId == "video:$id" && current.isPlaying && current.currentPosition >= position
            }
        }
    }

    private fun withPlayer(
        segments: List<VideoSkipSegment> = emptyList(),
        alternative: PlaybackChangeKind = PlaybackChangeKind.Voice,
        autoSkip: Boolean = false,
        test: (VideoVariant, VideoVariant) -> Unit,
    ) {
        val media = File.createTempFile("tv-player-", ".mp4", instrumentation.targetContext.cacheDir)
        var mounted by mutableStateOf(true)
        try {
            instrumentation.context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
                media.outputStream().use(input::copyTo)
            }
            val url = Uri.fromFile(media).toString()
            // Exercise the online picker and delayed resolver, with both streams backed by local media.
            val simulateOnline = alternative == PlaybackChangeKind.Source
            val first = VideoVariant(
                id = 1, animeId = 1, player = if (simulateOnline) "CVH" else "Local", dubbing = "First dub", episode = "1",
                url = url, index = 1, durationSeconds = 180, views = 0,
                localPlaybackUrl = if (simulateOnline) "" else url, localMimeType = if (simulateOnline) null else "video/mp4",
                sourceQualities = if (simulateOnline) listOf(SourceQuality(360)) else emptyList(),
                skipSegments = segments,
            )
            val second = when (alternative) {
                PlaybackChangeKind.Source -> first.copy(id = 2, player = "Alloha")
                PlaybackChangeKind.Episode -> first.copy(id = 2, episode = "2", index = 2)
                PlaybackChangeKind.Voice -> first.copy(id = 2, dubbing = "Second dub")
                else -> error("Unsupported test variant: $alternative")
            }
            showPlayer(first, second, autoSkip) { mounted }
            awaitPaused(first, 30_000L)
            test(first, second)
        } finally {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
            media.delete()
        }
    }

    private fun showPlayer(first: VideoVariant, second: VideoVariant, autoSkip: Boolean, mounted: () -> Boolean) {
        val stream = ResolvedVideoStream(first.url, "video/mp4", emptyMap())
        val settings = AppSettings(
            interfaceMode = InterfaceMode.Television, seekSeconds = 15, autoplayNextEpisode = false,
            skipOpeningsAndEndings = autoSkip,
        )
        var state by mutableStateOf(YummyDroidUiState(
            route = AppRoute.Player(first, "Local episode", startPositionMs = 30_000L, playWhenReady = false),
            settings = settings, forcedOfflineMode = first.localPlaybackUrl.isNotEmpty(), selectedVideoGroup = first.groupKey,
            videos = LoadState.Ready(listOf(first, second)), playerStream = LoadState.Ready(stream),
        ))
        val actions = noOpActions(
            register = router::setHandler,
            progress = { video, time, duration -> if (duration > 0) saved[video.id] = time },
            back = {
                exits++
                state = state.copy(route = AppRoute.Details(first.animeId))
            },
            selection = { change ->
                selections += change
                state = state.copy(
                    route = AppRoute.Player(change.video, "Local episode", change.positionMs, change.quality,
                        playWhenReady = change.playWhenReady),
                    playerStream = LoadState.Loading,
                )
                resolveSelection = {
                    state = state.copy(
                        selectedVideoGroup = change.video.groupKey,
                        playerStream = LoadState.Ready(stream.copy(playbackGeneration = stream.playbackGeneration + selections.size)),
                    )
                }
                if (change.kind != PlaybackChangeKind.Source) resolveSelection()
            },
        )
        compose.setContent {
            CompositionLocalProvider(LocalPlayerCastEnabled provides false, LocalUiLanguage provides settings.uiLanguage) {
                YummyDroidTheme {
                    clientInput = LocalClientInput.current
                    playPause = uiText(R.string.player_play_pause)
                    seekForward = uiText(R.string.player_seek_seconds, settings.seekSeconds)
                    nextEpisode = uiText(R.string.player_next)
                    sources = uiText(R.string.player_source)
                    quality = uiText(R.string.player_quality)
                    voices = uiText(R.string.player_voice)
                    more = uiText(R.string.player_more)
                    skip = uiText(R.string.ui_skip)
                    watch = uiText(R.string.player_watch)
                    if (mounted()) YummyDroidApp(state, false, false, 0, actions)
                }
            }
        }
    }

    private fun player() = (compose.activity.window.decorView as ViewGroup)
        .descendants.filterIsInstance<YummyPlayerView>().firstOrNull()?.player

    private fun awaitPaused(video: VideoVariant, position: Long) {
        compose.waitUntil(20_000) {
            compose.runOnUiThread {
                val current = player()
                current?.currentMediaItem?.mediaId == "video:${video.id}" &&
                    current.playbackState == Player.STATE_READY && !current.playWhenReady &&
                    abs(current.currentPosition - position) <= 1_000L
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(seekForward) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    // Same dispatch order as MainActivity. Use its router and the real focused Android view tree.
    private fun press(code: Int) {
        compose.runOnIdle { router.dispatchTvKey(compose.activity.window, code, playerActive = true) }
        compose.waitForIdle()
    }

    private fun openVoices(opener: String, current: VideoVariant) {
        compose.onNodeWithContentDescription(opener).assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        if (opener == more) {
            compose.onNodeWithContentDescription(voices).assert(hasAnyAncestor(isPopup())).assertIsFocused()
            popupPress(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        compose.assertPlayerMenuAbove(opener)
        voiceRow(current).assertIsDisplayed().assertIsFocused()
    }

    private fun voiceRow(video: VideoVariant) =
        compose.onNode(hasText(video.matchingVoiceTitle) and hasAnyAncestor(isPopup()))

    // Focusable popups handle keys in their own window, bypassing the activity's input router.
    private fun popupPress(code: Int) {
        compose.onNode(playerMenuPopup).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(code)
        compose.waitForIdle()
    }
}
