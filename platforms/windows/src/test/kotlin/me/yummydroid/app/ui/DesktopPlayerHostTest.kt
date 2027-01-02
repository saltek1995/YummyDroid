package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ContentContext
import me.yummydroid.app.PlaybackPosition
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.player.VideoEngine
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.player.VideoSnapshot

class DesktopPlayerHostTest {
    private val first = VideoVariant(
        51, 9, "Player", dubbing = "Studio", episode = "1", url = "https://player.test/1",
        index = 1, durationSeconds = 120, views = 0,
    )
    private val next = first.copy(id = 52, episode = "2", index = 2, url = "https://player.test/2")
    private val engines = mutableListOf<HostEngine>()
    private val sizes = mutableListOf<Double>()
    private val fullscreenChanges = mutableListOf<Boolean>()
    private val frame = DesktopFrame(fitVideo = { sizes += it }, fullscreen = { fullscreenChanges += it })
    private val saved = PlaybackPosition(42_000, 120_000)

    @Test
    fun onlyTheFirstDecodedAspectFitsTheWindowAndOnlyTheLastEpisodeFinishesPlayback() = play { session, original ->
        assertTrue(sizes.isEmpty())
        original.videoAspect.complete(4.0 / 3)
        settle()
        assertEquals(listOf(4.0 / 3), sizes)
        original.finish()
        val replacement = engineAt(1)
        assertTrue(original.closed)
        assertTrue(session.finished.isActive)
        assertEquals(0L, session.resume(first))
        assertEquals("https://media.test/52.mp4", replacement.input.location)
        replacement.videoAspect.complete(16.0 / 9)
        settle()
        assertEquals(listOf(4.0 / 3), sizes)
        replacement.finish()
        settle()
        assertTrue(session.finished.isCompleted)
        assertEquals(next.id, session.finished.await())
    }

    @Test
    fun keyboardCancelsJustThisSkipEvenAcrossAPauseAndSourceChange() {
        val opening = VideoSkipSegment(VideoSkipKind.Opening, 0, 60_000)
        val ending = VideoSkipSegment(VideoSkipKind.Ending, 90_000, 112_000)
        val primary = first.copy(skipSegments = listOf(opening, ending))
        val other = primary.copy(id = 53, player = "Other", url = "https://player.test/other")
        val selected = mutableStateOf(primary)
        val events = PlayerEvents(back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = {})
        withSettingsWindow({
            val video = selected.value
            val item = PlayerItem("Title", video, listOf(primary, other, next), VideoInput(video.url, startMs = 10_000),
                autoSkip = true, playWhenReady = false, skipCountdownSeconds = 8)
            ClientVideoPlayer(item, events, { HostEngine(it).also(engines::add) }) { _, modifier -> Box(modifier) }
        }) {
            val countdown = russianText(R.string.ui_skip) + " 8"
            assertTrue(shows(countdown))
            press(Key.Spacebar)
            assertEquals(VideoPhase.Playing, engines.single().phase)
            assertTrue(shows(R.string.ui_skip))
            press(Key.Spacebar)
            assertEquals(VideoPhase.Paused, engines.single().phase)
            selected.value = other
            settle()
            assertTrue(engines.first().closed)
            assertTrue(shows(R.string.ui_skip))
            engines.last().seekTo(95_000)
            settle()
            assertTrue(shows(countdown))
            press(Key.F)
            assertTrue(shows(R.string.ui_skip))
            clickLabel(russianText(R.string.ui_skip))
            assertEquals(ending.endMs, engines.last().currentPositionMs())
            selected.value = next.copy(skipSegments = primary.skipSegments)
            settle()
            assertTrue(shows(countdown))
        }
    }

    @Test
    fun latePlayerWindowAcceptsFullscreenKeysBeforeTheFirstClick() {
        val attached = mutableStateOf(false)
        val fullscreen = mutableStateOf(false)
        val engine = HostEngine(VideoInput("https://media.test/1.mp4"))
        val item = PlayerItem("Title", first, listOf(first), engine.input)
        withSettingsWindow({
            val events = PlayerEvents(
                host = { _, controls -> if (attached.value) controls() },
                fullscreen = fullscreen.value, fullScreen = { fullscreen.value = !fullscreen.value },
                back = { error("Unexpected back") }, retry = {}, select = {}, progress = { _, _ -> }, ended = {},
            )
            ClientVideoPlayer(item, events, { engine }) { _, modifier -> Box(modifier) }
        }) {
            attached.value = true
            settle()
            press(Key.F)
            assertTrue(fullscreen.value)
            press(Key.F11)
            assertFalse(fullscreen.value)
        }
    }

    @Test
    fun replacingTheFocusedFullscreenButtonKeepsKeyboardControl() = play { session, original ->
        for (key in listOf(Key.F, Key.F11)) {
            focus(action(R.string.controls_fullscreen))
            press(Key.Enter)
            assertTrue(fullscreenChanges.last())
            press(key)
            assertFalse(fullscreenChanges.last())
        }
        assertTrue(session.finished.isActive)
        assertFalse(original.closed)
    }

    @Test
    fun fullscreenConsumesTheInitialSizeWithoutResizingOnExitOrEpisodeChange() = play(fullscreen = true) { session, original ->
        assertTrue(fullscreenChanges.last())
        original.videoAspect.complete(16.0 / 9)
        settle()
        press(Key.Escape)
        assertFalse(fullscreenChanges.last())
        assertTrue(session.finished.isActive)
        press(Key.PageDown)
        engineAt(1).videoAspect.complete(4.0 / 3)
        settle()
        assertTrue(sizes.isEmpty())
    }

    @Test
    fun cancellingResumeRestoresPlaybackAndConfirmingUsesTheNextEpisodesOwnPosition() = play(history = true) { session, original ->
        press(Key.PageDown)
        assertTrue(shows(R.string.ui_from_start))
        assertEquals(VideoPhase.Paused, original.phase)
        press(Key.Escape)
        assertFalse(shows(R.string.ui_from_start))
        assertEquals(VideoPhase.Playing, original.phase)
        assertTrue(session.finished.isActive)
        assertEquals(1, engines.size)

        press(Key.PageDown)
        val resume = desktopText(ContentLanguage.Russian, R.string.client_episode_resume, formatPlaybackTime(saved.positionMs))
        focus(nodes().single { it.hasTestLabel(resume) && SemanticsActions.OnClick in it.config })
        press(Key.Enter)
        val replacement = engineAt(1)
        assertEquals(saved.positionMs, replacement.input.startMs)
        assertEquals(7_000L, session.resume(first))
        original.videoAspect.complete(4.0 / 3)
        replacement.videoAspect.complete(16.0 / 9)
        settle()
        assertEquals(listOf(16.0 / 9), sizes)
    }

    @Test
    fun cancellingWhilePausedKeepsThePauseAndStartOverIgnoresHistory() = play(history = true) { _, original ->
        press(Key.Spacebar)
        assertEquals(VideoPhase.Paused, original.phase)
        press(Key.PageDown)
        assertTrue(shows(R.string.ui_from_start))
        press(Key.Escape)
        assertEquals(VideoPhase.Paused, original.phase)
        assertFalse(original.closed)
        press(Key.PageDown)
        activate(R.string.ui_from_start)
        assertEquals(0L, engineAt(1).input.startMs)
        assertTrue(original.closed)
    }

    @Test
    fun manualRetryAfterDecoderFailureKeepsThePausedPositionAndSource() = play { session, original ->
        original.seekTo(18_000L)
        press(Key.Spacebar)
        original.state.value = original.state.value.copy(phase = VideoPhase.Failed)
        settle()
        assertTrue(original.closed)
        assertTrue(shows(R.string.ui_retry))
        activate(R.string.ui_retry)
        val retried = engineAt(1)
        assertEquals(VideoPhase.Paused, retried.phase)
        assertEquals(original.input.location, retried.input.location)
        assertEquals(18_000L, retried.input.startMs)
        assertTrue(session.finished.isActive)
    }

    private fun play(
        fullscreen: Boolean = false,
        history: Boolean = false,
        test: suspend SettingsTestWindow.(DesktopPlaybackSession, HostEngine) -> Unit,
    ) {
        val records = if (history) listOf(checkNotNull(saved.toProgress(next, "Title", "", 1))) else emptyList()
        val preferences = DesktopPreferences()
        val settings = AppSettings(autoplayNextEpisode = true, nextEpisodeDelaySeconds = 0)
        val session = DesktopPlaybackSession(
            "Title", listOf(first, next), 0, 7_000L, DesktopPlayerOptions(fullscreen, settings), { _, _, _ -> },
            resolve = { video, _ ->
                ResolvedVideoStream("https://media.test/${video.id}.mp4", "video/mp4", emptyMap(), runtimeMetadataResolved = true)
            },
        )
        try {
            withSettingsWindow({
                DesktopPlayerLayer(
                    session, frame, { records }, preferences, ContentContext(),
                    create = { HostEngine(it).also(engines::add) },
                    surface = { _, modifier -> Box(modifier) },
                )
            }) {
                test(session, engineAt(0))
            }
        } finally {
            session.finished.cancel()
        }
    }

    private suspend fun SettingsTestWindow.engineAt(index: Int): HostEngine = withTimeout(5_000) {
        while (engines.size <= index || engines[index].phase == VideoPhase.Opening) settle()
        settle()
        engines[index]
    }

    internal class HostEngine(val input: VideoInput) : VideoEngine, DesktopVideoGeometry {
        override val videoAspect = CompletableDeferred<Double>()
        override val state = MutableStateFlow(VideoSnapshot(positionMs = input.startMs, durationMs = 120_000, seekable = true))
        val phase get() = state.value.phase
        var closed = false
            private set

        override fun play() { state.value = state.value.copy(phase = VideoPhase.Playing) }
        override fun pause() { state.value = state.value.copy(phase = VideoPhase.Paused) }
        override fun seekTo(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun setVolume(percent: Int) { state.value = state.value.copy(volume = percent) }
        override fun setSpeed(speed: Float) = Unit
        override fun close() { closed = true }
        fun finish() { state.value = VideoSnapshot(VideoPhase.Ended, 119_999, 120_000) }
    }
}
