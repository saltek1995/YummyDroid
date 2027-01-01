package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import java.awt.FileDialog
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ContentContext
import me.yummydroid.app.PlaybackPosition
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.ui.DesktopPlayerHostTest.HostEngine
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopPlayerActionsTest {
    @get:Rule val folder = TemporaryFolder()
    private val video = VideoVariant(
        22, 8, "Player", dubbing = "Studio", episode = "2", url = "https://player.test/2",
        index = 2, durationSeconds = 120, views = 0,
    )
    private val engines = mutableListOf<HostEngine>()
    private val offline = mutableStateOf(false)

    @Test
    fun delayedPreviousActionCannotReplaceThePendingNextEpisodeChoice() {
        val previous = video.copy(id = 21, episode = "1", index = 1, url = "https://player.test/1")
        val next = video.copy(id = 23, episode = "3", index = 3, url = "https://player.test/3")
        val saved = checkNotNull(PlaybackPosition(42_000, 120_000).toProgress(next, "Title", "", 1))
        var historyReads = 0
        val session = DesktopPlaybackSession(
            "Title", listOf(previous, video, next), 1, 7_000, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { item, _ ->
                ResolvedVideoStream(item.url, "video/mp4", emptyMap(), runtimeMetadataResolved = true)
            },
        )
        withLayer(session, readHistory = { historyReads++; listOf(saved) }) {
            val original = awaitPlaying(0)
            val previousButton = nodes().single { node ->
                SemanticsActions.OnClick in node.config &&
                    node.testSubtree().any { it.hasTestLabel(russianText(R.string.player_previous)) }
            }
            val previousAction = checkNotNull(previousButton.config[SemanticsActions.OnClick].action)
            press(Key.PageDown)
            assertTrue(shows(R.string.ui_from_start))
            assertTrue(previousAction())
            settle()
            assertEquals(1, historyReads)
            assertEquals(VideoPhase.Paused, original.phase)
            assertTrue(shows(R.string.ui_from_start))
            assertEquals(listOf(original), engines)

            press(Key.Escape)
            assertEquals(VideoPhase.Playing, original.phase)
            press(Key.PageUp)
            val replacement = awaitPlaying(1)
            assertEquals(previous.url, replacement.input.location)
            assertEquals(0L, replacement.input.startMs)
            assertEquals(7_000L, session.resume(video))
            assertEquals(2, historyReads)
        }
    }

    @Test
    fun retryDueDuringResumeChoiceRestoresTheOriginalPositionAndPlaybackOnDismiss() =
        retryDuringChoice(paused = false, acceptNext = false)

    @Test
    fun pausedPlayerStaysPausedAfterTheDeferredRetry() =
        retryDuringChoice(paused = true, acceptNext = false)

    @Test
    fun choosingTheNextEpisodeDiscardsTheOldRetry() =
        retryDuringChoice(paused = false, acceptNext = true)

    private fun retryDuringChoice(paused: Boolean, acceptNext: Boolean) {
        val original = video.copy(player = "Alloha")
        val next = original.copy(id = 23, episode = "3", index = 3, url = "https://player.test/3")
        val saved = checkNotNull(PlaybackPosition(42_000, 120_000).toProgress(next, "Title", "", 1))
        val requested = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val waiting = CompletableDeferred<Long>()
        val elapsed = CompletableDeferred<Unit>()
        val session = DesktopPlaybackSession(
            "Title", listOf(original, next), 0, 7_000, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { item, _ ->
                requested.add(item.id)
                if (requested.size == 1) throw java.net.SocketTimeoutException("Temporary failure")
                ResolvedVideoStream(item.url, "video/mp4", emptyMap(), runtimeMetadataResolved = true)
            },
        )
        withLayer(session, readHistory = { listOf(saved) }, waitForRetry = {
            waiting.complete(it)
            elapsed.await()
        }) {
            withTimeout(5_000) { while (!waiting.isCompleted) settle() }
            assertEquals(2_000L, waiting.await())
            if (paused) press(Key.Spacebar)
            press(Key.PageDown)
            assertTrue(shows(R.string.ui_from_start))
            elapsed.complete(Unit)
            settle()
            assertEquals(listOf(original.id), requested.toList())
            assertTrue(engines.isEmpty())
            if (acceptNext) activate(R.string.ui_from_start) else press(Key.Escape)
            val engine = awaitRecoveredEngine()
            val expected = if (acceptNext) next else original
            assertEquals(listOf(original.id, expected.id), requested.toList())
            assertEquals(expected.url, engine.input.location)
            assertEquals(if (acceptNext) 0L else 7_000L, engine.input.startMs)
            assertEquals(if (paused) VideoPhase.Paused else VideoPhase.Playing, engine.phase)
        }
    }

    @Test
    fun unverifiedExternalLinkKeepsRetryFocusedAndRechecksOfflineAccessOnEnter() {
        val external = video.copy(player = "YouTube", url = "https://unverified.test/watch")
        val session = DesktopPlaybackSession(
            "Title", listOf(external), 0, 0, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { _, _ -> throw AssertionError("External video entered the stream resolver") },
        )
        withLayer(session) {
            assertTrue(shows(R.string.ui_could_not_select_video_source))
            assertFalse(shows(R.string.client_player_browser))
            assertTrue(action(R.string.ui_retry).config[SemanticsProperties.Focused])
            offline.value = true
            settle()
            press(Key.Enter)
            assertTrue(shows(R.string.ui_episode_unavailable_offline))
            assertFalse(shows(R.string.client_player_browser))
            assertTrue(engines.isEmpty())
            assertTrue(session.finished.isActive)
            press(Key.Escape)
            assertTrue(session.finished.isCompleted)
            assertNull(session.finished.await())
        }
    }

    @Test
    fun localSubtitleRequiresAnExplicitPickAndPlaybackPausesOnlyDuringTheChooser() = withTransport { remote, engine ->
        val file = folder.newFile("Dialogue.srt").apply {
            writeText("1\n00:00:01,000 --> 00:00:02,000\nOpening line\n")
        }
        assertFailsWith<IllegalArgumentException> { ResolvedSubtitleTrack(file.toURI().toString()).loadDocument() }
        val picked = assertNotNull(remote.pickSubtitleFile("Choose captions") { title, filter, mode ->
            assertEquals("Choose captions", title)
            assertEquals(setOf("*.srt", "*.vtt", "*.ass", "*.ssa"), filter.split(';').toSet())
            assertEquals(FileDialog.LOAD, mode)
            assertEquals(VideoPhase.Paused, engine.phase)
            file
        })
        assertEquals(file.name, picked.label)
        assertEquals("vtt", picked.subtitle.extension)
        assertTrue(picked.subtitle.bytes.decodeToString().contains("Opening line"))
        assertEquals(VideoPhase.Playing, engine.phase)
        assertTrue(remote.intentPlaying)
    }

    @Test
    fun cancellationAndChooserFailureRestorePlaybackWhileAPausedViewerStaysPaused() = withTransport { remote, engine ->
        assertNull(remote.pickSubtitleFile("Captions") { _, _, _ ->
            assertFalse(remote.intentPlaying)
            null
        })
        assertEquals(VideoPhase.Playing, engine.phase)
        assertFailsWith<IOException> {
            remote.pickSubtitleFile("Captions") { _, _, _ -> throw IOException("Picker unavailable") }
        }
        assertEquals(VideoPhase.Playing, engine.phase)
        press(Key.Spacebar)
        assertEquals(VideoPhase.Paused, engine.phase)
        assertNull(remote.pickSubtitleFile("Captions") { _, _, _ -> null })
        assertFalse(remote.intentPlaying)
        assertEquals(VideoPhase.Paused, engine.phase)
    }

    @Test
    fun invalidLocalSubtitleFilesAreRejectedWithoutLeavingThePlayerPaused() = withTransport { remote, engine ->
        val empty = folder.newFile("empty.vtt")
        val malformed = folder.newFile("bad.srt").apply { writeText("not a subtitle\u0000") }
        val oversized = folder.newFile("large.vtt").apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nOpening line\n".padEnd(MAX_LOCAL_SUBTITLE_BYTES + 1))
        }
        for (invalid in listOf(folder.root, empty, malformed, oversized)) {
            assertFailsWith<IllegalArgumentException>(invalid.name) {
                remote.pickSubtitleFile("Captions") { _, _, _ -> invalid }
            }
            assertEquals(VideoPhase.Playing, engine.phase)
            assertTrue(remote.intentPlaying)
        }
    }

    private fun withLayer(
        session: DesktopPlaybackSession,
        readHistory: (Long) -> List<PlaybackProgress> = { emptyList() },
        waitForRetry: suspend (Long) -> Unit = { error("Unexpected retry") },
        test: suspend SettingsTestWindow.() -> Unit,
    ) {
        val preferences = DesktopPreferences()
        val frame = DesktopFrame()
        try {
            withSettingsWindow({
                DesktopPlayerLayer(
                    session, frame, readHistory, preferences, ContentContext(offline = offline.value),
                    create = { HostEngine(it).also(engines::add) },
                    surface = { _, modifier -> Box(modifier) },
                    waitForRetry = waitForRetry,
                )
            }, test)
        } finally {
            session.finished.cancel()
        }
    }

    private suspend fun SettingsTestWindow.awaitRecoveredEngine(): HostEngine = withTimeout(5_000) {
        while (engines.isEmpty() && !shows(R.string.ui_retry)) settle()
        settle()
        engines.single()
    }

    private suspend fun SettingsTestWindow.awaitPlaying(index: Int): HostEngine = withTimeout(5_000) {
        while (engines.getOrNull(index)?.phase != VideoPhase.Playing) settle()
        settle()
        engines[index]
    }

    private fun withTransport(test: suspend SettingsTestWindow.(PlayerRemote, HostEngine) -> Unit) {
        val engine = HostEngine(VideoInput(video.url))
        val item = PlayerItem("Title", video, listOf(video), engine.input, offlineOnly = true)
        var remote: PlayerRemote? = null
        val events = PlayerEvents(
            back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = {}, bindControls = { remote = it },
        )
        withSettingsWindow({
            ClientVideoPlayer(item, events, { engine }) { _, modifier -> Box(modifier) }
        }) {
            assertEquals(VideoPhase.Playing, engine.phase)
            test(checkNotNull(remote), engine)
        }
    }
}
