package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ContentContext
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.NoOpDownloadBandwidthLimiter
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.sourceSelectionKey
import me.yummydroid.app.ui.DesktopDownloads.Recording
import me.yummydroid.app.ui.DesktopPlayerHostTest.HostEngine
import me.yummydroid.app.ui.DesktopSubtitleAvailabilityTest.OpeningControls
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopPlaybackInputsTest {
    @get:Rule val folder = TemporaryFolder()
    private val video = VideoVariant(
        71, 8, "North", playerId = 11, dubbing = "Studio", episode = "1", index = 1,
        url = "https://north.test/movie.mp4?token=one%2Btwo", durationSeconds = 120, views = 0,
    )
    private val engines = mutableListOf<HostEngine>()
    private val preferences = DesktopPreferences()

    @Test
    fun choosingTheFirstEpisodeWhileOpeningCancelsAPendingPause() {
        val open = kotlinx.coroutines.CompletableDeferred<Unit>()
        val session = DesktopPlaybackSession(
            "Title", listOf(video, video.copy(id = 72, episode = "2", index = 2)), 0, 11_000,
            DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { item, _ ->
                open.await()
                ResolvedVideoStream(item.url, "video/mp4", emptyMap())
            },
        )
        withPlayer(session, awaitOpening = false) {
            awaitState { nodes().any { it.hasTestLabel(russianText(R.string.ui_episodes)) } }
            press(Key.Spacebar)
            clickLabel(russianText(R.string.ui_episodes))
            clickLabel("Серия 1")
            assertTrue(engines.isEmpty())
            open.complete(Unit)
            awaitState { engines.isNotEmpty() }
            assertEquals(VideoPhase.Playing, engines.single().phase)
            assertEquals(11_000L, engines.single().currentPositionMs())
        }
    }

    @Test
    fun arrowShortcutsContinueAfterTheyRevealTheTransportAndYieldToNavigation() {
        val session = DesktopPlaybackSession(DesktopRecordingQueue(listOf(recording(video)), 0), 11_000)
        withPlayer(session) {
            val engine = engines.single()
            press(Key.Escape)
            repeat(5) { press(Key.DirectionDown) }
            assertEquals(75, engine.state.value.volume)
            press(Key.DirectionUp)
            assertEquals(80, engine.state.value.volume)
            press(Key.Enter)
            assertEquals(VideoPhase.Paused, engine.phase)
            press(Key.Spacebar)
            press(Key.Escape)
            repeat(4) { press(Key.DirectionRight) }
            assertEquals(51_000L, engine.currentPositionMs())
            press(Key.DirectionLeft)
            assertEquals(41_000L, engine.currentPositionMs())
            val play = russianText(R.string.player_play_pause)
            fun playFocused() = nodes().any { it.hasTestLabel(play) && it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertTrue(playFocused())
            press(Key.Tab)
            assertFalse(playFocused())
            press(Key.DirectionRight)
            assertEquals(41_000L, engine.currentPositionMs())
            press(Key.S)
            press(Key.DirectionDown)
            assertEquals(80, engine.state.value.volume)
            press(Key.Escape)
            press(Key.DirectionLeft)
            assertEquals(41_000L, engine.currentPositionMs())
        }
    }

    @Test
    fun advertisedPauseShortcutsControlTheSameRecording() {
        val session = DesktopPlaybackSession(DesktopRecordingQueue(listOf(recording(video)), 0), 11_000)
        withPlayer(session) {
            press(Key.K)
            assertEquals(VideoPhase.Paused, engines.single().phase)
            press(Key.Spacebar)
            assertEquals(VideoPhase.Playing, engines.single().phase)
            press(Key.Spacebar)
            press(Key.K)
            assertEquals(VideoPhase.Playing, engines.single().phase)
            assertEquals(11_000L, engines.single().currentPositionMs())
        }
    }

    @Test
    fun choosingPausedFirstEpisodePlaysFromTheSamePositionWithoutReopeningTheFile() {
        val first = recording(video)
        val next = recording(video.copy(id = 72, episode = "2", index = 2))
        val session = DesktopPlaybackSession(DesktopRecordingQueue(listOf(first, next), 0), 11_000)
        withPlayer(session) {
            press(Key.Spacebar)
            assertEquals(VideoPhase.Paused, engines.single().phase)
            clickLabel(russianText(R.string.ui_episodes))
            clickLabel("Серия 1")
            assertEquals(VideoPhase.Playing, engines.single().phase)
            assertEquals(11_000L, engines.single().currentPositionMs())
            clickLabel(russianText(R.string.ui_episodes))
            clickLabel("Серия 1")
            assertEquals(VideoPhase.Playing, engines.single().phase)
            assertEquals(11_000L, engines.single().currentPositionMs())
        }
    }

    @Test
    fun selectingTheFailedFirstEpisodeAgainRetriesItFromTheMenu() {
        val first = recording(video)
        val next = recording(video.copy(id = 72, episode = "2", index = 2))
        val session = DesktopPlaybackSession(DesktopRecordingQueue(listOf(first, next), 1), 11_000)
        val moved = folder.root.resolve("moved.mp4")
        withPlayer(session) {
            assertTrue(first.file.renameTo(moved))
            press(Key.PageUp)
            awaitState { shows(R.string.ui_retry) }
            assertTrue(moved.renameTo(first.file))
            clickLabel(russianText(R.string.ui_episodes))
            clickLabel("Серия 1")
            awaitState { engines.size == 2 && engines.last().phase == VideoPhase.Playing }
            assertEquals(first.file.absolutePath, engines.last().input.location)
            assertFalse(shows(R.string.ui_retry))
            clickLabel(russianText(R.string.ui_episodes))
            clickLabel("Серия 1")
            assertEquals(2, engines.size)
        }
    }

    @Test
    fun resolvedQualityAndCheckedRowAgreeWhenThePreferenceIsUnavailable() {
        val options = listOf(720, 480, 360).map { SourceQuality(it) }
        val session = DesktopPlaybackSession(
            "Title", listOf(video), 0, 0, DesktopPlayerOptions(), { _, _, _ -> },
            initialQuality = PreferredQuality.P1080,
            resolve = { _, _ ->
                ResolvedVideoStream(video.url, "video/mp4", emptyMap(), availableQualities = options, selectedVideoHeight = 720)
            },
        )
        withPlayer(session) {
            assertEquals(720, engines.single().input.targetHeight)
            assertTrue(shows("720p"))
            assertFalse(shows("1080p"))
            clickLabel(russianText(R.string.player_quality))
            assertTrue(shows("Auto"))
            assertTrue(shows("480p"))
            assertTrue(nodes().any { row ->
                row.config.contains(SemanticsProperties.Selected) && row.config[SemanticsProperties.Selected] &&
                    row.testSubtree().any { it.hasTestLabel("720p") }
            })
            press(Key.Escape)
            assertEquals(1, engines.size)
        }
    }

    @Test
    fun decodedHlsHeightAndMasterReplaceCatalogSuggestionsInAnOpenPicker() {
        val session = DesktopPlaybackSession(
            "Title", listOf(video), 0, 0, DesktopPlayerOptions(), { _, _, _ -> },
            initialQuality = PreferredQuality.P1080,
            resolve = { _, _ ->
                ResolvedVideoStream(video.url, "application/x-mpegURL", emptyMap(),
                    availableQualities = listOf(SourceQuality(1080), SourceQuality(480)), runtimeMetadataResolved = true)
            },
        )
        withPlayer(session) {
            val state = engines.single().state
            val options = listOf(720, 480, 360).map { SourceQuality(it) }
            state.value = state.value.copy(videoQualities = options)
            settle()
            assertFalse(shows("1080p"))
            clickLabel(russianText(R.string.player_quality))
            assertTrue(shows("720p") && shows("480p") && shows("360p"))
            assertTrue(nodes().none { it.config.getOrNull(SemanticsProperties.Selected) == true })
            for (height in listOf(720, 480)) {
                state.value = state.value.copy(videoHeight = height)
                settle()
                val checked = nodes().single { it.config.getOrNull(SemanticsProperties.Selected) == true }
                assertTrue(checked.testSubtree().any { it.hasTestLabel("${height}p") })
            }
            press(Key.Escape)
            assertTrue(shows("480p"))
            assertFalse(shows("720p"))
            assertEquals(1, engines.size)
        }
    }

    @Test
    fun changedDownloadCanBeRetriedLocallyAfterTheOriginalFileReturns() {
        val first = recording(video)
        val next = recording(video.copy(id = 72, episode = "2", index = 2))
        val session = DesktopPlaybackSession(DesktopRecordingQueue(listOf(first, next), 0), 11_000)
        val moved = folder.root.resolve("moved.mp4")
        withPlayer(session) {
            val original = engines.single()
            assertEquals(first.file.absolutePath, original.input.location)
            assertEquals(11_000L, original.input.startMs)
            assertTrue(next.file.renameTo(moved))
            next.file.writeText("a different recording")
            press(Key.PageDown)
            awaitState { shows(R.string.ui_retry) }
            assertFalse(shows(R.string.client_player_browser))
            assertEquals(1, engines.size)
            assertTrue(session.finished.isActive)

            assertTrue(next.file.delete())
            assertTrue(moved.renameTo(next.file))
            focus(action(R.string.ui_retry))
            press(Key.Enter)
            awaitState { engines.last() !== original && engines.last().phase == VideoPhase.Playing }
            assertTrue(original.closed)
            assertEquals(next.file.absolutePath, engines.last().input.location)
            assertEquals(0L, engines.last().input.startMs)
            press(Key.Spacebar)
            press(Key.Escape)
            assertTrue(session.finished.isCompleted)
            assertNull(session.finished.await())
        }
    }

    @Test
    fun switchingTheGuestSourceKeepsThePauseAndDoesNotChangeAnotherViewersSelection() {
        val alternate = video.copy(id = 81, playerId = 12, player = "South", url = "https://south.test/movie.mp4")
        val session = DesktopPlaybackSession("Title", listOf(video, alternate), 0, 0, DesktopPlayerOptions(), { _, _, _ -> })
        withPlayer(session) {
            val original = engines.single()
            assertEquals(video.url, original.input.location)
            original.seekTo(36_000)
            press(Key.Spacebar)
            assertNull(preferences.playbackSelections.read(null, video.animeId))
            clickLabel(russianText(R.string.player_source))
            clickLabel(alternate.playbackSourceLabel(false))
            awaitState { engines.last() !== original && engines.last().phase == VideoPhase.Paused }
            val selected = engines.last().input
            assertEquals(alternate.url, selected.location)
            assertEquals(36_000L, selected.startMs)
            assertEquals(alternate.sourceSelectionKey, preferences.playbackSelections.read(null, video.animeId)?.sourceKey)
            assertNull(preferences.playbackSelections.read(42L, video.animeId))
        }
    }

    @Test
    fun failedOptionalMetadataLeavesTheOriginalInputAndTransportAvailable() {
        val requests = AtomicInteger()
        val session = DesktopPlaybackSession(
            "Title", listOf(video), 0, 0, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { item, _ ->
                if (requests.incrementAndGet() > 1) throw IOException("Captions unavailable")
                ResolvedVideoStream(item.url, "video/mp4", emptyMap(), runtimeMetadataResolved = false)
            },
        )
        withPlayer(session) {
            awaitState { requests.get() >= 2 }
            press(Key.Spacebar)
            assertEquals(VideoPhase.Paused, engines.single().phase)
            assertFalse(shows(R.string.ui_retry))
            press(Key.Spacebar)
            assertEquals(VideoPhase.Playing, engines.single().phase)
            assertEquals(2, requests.get())
        }
    }

    @Test
    fun failedLocalSubtitleAttachmentKeepsTheDocumentAndAllowsTurningSubtitlesOff() {
        val input = VideoInput(video.url)
        val subtitle = SubtitleToolsSession<SubtitleDocument>().apply {
            val bytes = "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nSaved text\n".encodeToByteArray()
            file = SubtitleFile("Saved.vtt", decodeSubtitleDocument(bytes, "Saved.vtt"))
            open = true
        }
        WindowsVlcEngine(input) { error("Unexpected native playback") }.use { engine ->
            val controls = OpeningControls(engine)
            withSettingsWindow({
                rememberDesktopSubtitleTools(
                    video, "Title", AppSettings(), controls, input, true, emptyList(), subtitle, null,
                )
            }) {
                clickLabel("Saved.vtt")
                awaitState { !subtitle.busy }
                assertEquals(SubtitleFailure.File, subtitle.error)
                assertEquals("Saved.vtt", subtitle.file?.label)
                assertTrue(subtitle.open)
                assertFalse(subtitle.fileSelected)
                assertFalse(shows(R.string.subtitle_track_error))
                clickLabel(russianText(R.string.ui_off))
                assertEquals(SubtitleChoice.Off, subtitle.choice)
                assertNull(subtitle.error)
                assertFalse(subtitle.open)
            }
        }
    }

    @Test
    fun resolvingDirectMediaKeepsTheSignedPathAndRefusesToOverwriteACompletedDownload() = runBlocking {
        val stream = resolveDesktopDownloadStream(video, PreferredQuality.Auto)
        assertEquals(video.url, stream.url)
        assertEquals("video/mp4", stream.mimeType)
        val original = recording(video).file
        assertFailsWith<IOException> {
            downloadDesktopMp4(ResolvedPlayback(video, stream), folder.root, PreferredQuality.Auto, NoOpDownloadBandwidthLimiter)
        }
        assertEquals("original", original.readText())
    }

    private fun recording(item: VideoVariant): Recording {
        val ticket = DesktopDownloadTicket(item, "Title", 1, complete = true)
        val file = folder.newFile(ticket.mediaName).apply { writeText("original") }
        return Recording(file, file.length(), file.lastModified(), ticket)
    }

    private fun withPlayer(
        session: DesktopPlaybackSession, awaitOpening: Boolean = true, test: suspend SettingsTestWindow.() -> Unit,
    ) {
        try {
            withSettingsWindow({
                DesktopPlayerLayer(
                    session, DesktopFrame(), { emptyList() }, preferences, ContentContext(),
                    create = { HostEngine(it).also(engines::add) },
                    surface = { _, modifier -> Box(modifier) },
                )
            }) {
                if (awaitOpening) awaitState { engines.firstOrNull()?.phase == VideoPhase.Playing }
                test()
            }
        } finally {
            session.finished.cancel()
        }
    }

    private suspend fun SettingsTestWindow.awaitState(ready: () -> Boolean) = withTimeout(5_000) {
        while (!ready()) settle()
        settle()
    }
}
