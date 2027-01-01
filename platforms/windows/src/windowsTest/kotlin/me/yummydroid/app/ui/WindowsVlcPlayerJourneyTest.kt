@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package me.yummydroid.app.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ContentContext
import me.yummydroid.app.R
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assume.assumeTrue

/** Real pointer hits on the desktop overlay, with VLC drawing the silent 720p fixture. */
class WindowsVlcPlayerJourneyTest {
    private val first = VideoVariant(
        id = 1, animeId = 1, player = "CVH", dubbing = "Studio", episode = "1", index = 1,
        url = "https://media.invalid/movie.mp4", durationSeconds = 8, views = 0,
    )
    private val requests = CopyOnWriteArrayList<PreferredQuality>()
    private lateinit var scene: ImageComposeScene
    private lateinit var frames: DesktopDialogFrames
    private var engine: WindowsVlcEngine? = null

    @Test
    fun qualityButtonAndPopupTrackEverySwitchWhenTheSavedHeightIsMissing() = withPlayer {
        openQuality("720p")
        click("Auto")
        openQuality("Auto")
        click("720p")
        openQuality("720p")
        assertEquals(listOf(PreferredQuality.P1080, PreferredQuality.Auto, PreferredQuality.P720), requests.toList())
    }

    @Test
    fun selectingPausedFirstEpisodeResumesAndBothEpisodeChangesProduceFrames() = withPlayer {
        val original = ready()
        click(russianText(R.string.player_play_pause))
        await { original.state.value.phase == VideoPhase.Paused }
        val pausedAt = original.currentPositionMs()
        click(russianText(R.string.ui_episodes))
        click("Серия 1")
        assertSame(original, ready())
        await { original.currentPositionMs() > pausedAt + 100 }
        for (number in listOf(2, 1)) {
            val previous = engine
            click(russianText(R.string.ui_episodes))
            click("Серия $number")
            await { engine !== previous }
            ready()
            await {
                scene.testNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { "Серия $number из 2" in it.text }
                }
            }
        }
    }

    private fun withPlayer(test: suspend () -> Unit) = runBlocking(Dispatchers.Swing) {
        val path = System.getenv("YUMMYDROID_TEST_VLC_CVH")
        assumeTrue("Set YUMMYDROID_TEST_VLC_CVH to the local CVH fixtures directory", !path.isNullOrBlank())
        val movie = File(path, "movie.mp4").absolutePath
        val options = listOf(720, 480, 360).map { SourceQuality(it) }
        val session = DesktopPlaybackSession(
            "Title", listOf(first, first.copy(id = 2, episode = "2", index = 2)), 0, 0,
            DesktopPlayerOptions(), { _, _, _ -> }, initialQuality = PreferredQuality.P1080,
            resolve = { _, quality ->
                requests.add(quality)
                ResolvedVideoStream(movie, "video/mp4", emptyMap(), availableQualities = options,
                    selectedVideoHeight = 720, runtimeMetadataResolved = true)
            },
        )
        val frame = DesktopFrame()
        val preferences = DesktopPreferences()
        val context = ContentContext()
        scene = ImageComposeScene(1280, 720, Density(1.25f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                DesktopPlayerLayer(session, frame, { emptyList() }, preferences, context,
                    create = { WindowsVlcEngine(it).also { active -> engine = active } })
            }
        }
        frames = DesktopDialogFrames(scene, frames = 1, intervalNanos = 16_666_667L)
        try {
            test()
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(12_000) {
        while (!predicate()) {
            frames.settle()
            delay(10)
        }
    }

    private suspend fun ready(): WindowsVlcEngine {
        await { engine?.frames?.displayed == true && engine?.state?.value?.phase == VideoPhase.Playing }
        repeat(12) { frames.settle() }
        return checkNotNull(engine)
    }

    private suspend fun click(label: String) {
        val point = scene.testNodes().first { it.hasTestLabel(label) }.boundsInWindow.center
        scene.sendPointerEvent(PointerEventType.Move, point)
        scene.sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary,
            buttons = PointerButtons(isPrimaryPressed = true))
        frames.settle()
        scene.sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary, buttons = PointerButtons())
        repeat(12) { frames.settle() }
    }

    private suspend fun openQuality(mode: String) {
        ready()
        val label = russianText(R.string.player_quality)
        val button = scene.testNodes().first { it.hasTestLabel(label) }
        assertEquals(mode, button.config.getOrNull(SemanticsProperties.StateDescription))
        click(label)
        val selected = scene.testNodes().single { it.config.getOrNull(SemanticsProperties.Selected) == true }
        assertEquals(mode, selected.config[SemanticsProperties.Text].single().text)
    }
}
