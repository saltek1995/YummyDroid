package me.yummydroid.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopSubtitleAvailabilityTest {
    @Test
    fun goingOfflineWhileOpeningCancelsPageSelectionAndKeepsTheLocalFile() = runBlocking(Dispatchers.Swing) {
        val video = VideoVariant(
            id = 42, animeId = 7, player = "Player", dubbing = "Voice", episode = "1",
            url = "https://player.test/1", index = 1, durationSeconds = null, views = 0,
        )
        val track = ResolvedSubtitleTrack("https://cdn.test/signs.vtt", "Signs", "en")
        val local = "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHello\n".encodeToByteArray()
        val session = SubtitleToolsSession<SubtitleDocument>().apply {
            file = SubtitleFile("local.vtt", decodeSubtitleDocument(local, "local.vtt"))
            fileSelected = true
            open = true
        }
        val offline = mutableStateOf(false)
        val input = VideoInput("https://cdn.test/video.mp4")
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected media request") }.build()
        // Keep the engine in Opening so a track cannot be attached before playback is ready.
        WindowsVlcEngine(input, mediaClient = client) { error("Unexpected VLC load") }.use { engine ->
            val controls = OpeningControls(engine)
            val scene = ImageComposeScene(960, 720, Density(1f), coroutineContext = coroutineContext) {
                YummyDroidTheme {
                    rememberDesktopSubtitleTools(
                        video, "Title", AppSettings(), controls, input, offline.value, listOf(track), session, null,
                    )
                }
            }
            try {
                val dialog = DesktopDialogFrames(scene, frames = 10, intervalNanos = 32_000_000L)
                dialog.settle()
                val row = scene.testNodes().single { node ->
                    SemanticsProperties.Selected in node.config && node.testSubtree().any { it.hasTestLabel(track.label) }
                }
                assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
                dialog.settle()
                assertTrue(session.busy)

                offline.value = true
                dialog.settle()
                assertFalse(session.busy)
                assertNull(session.error)
                assertEquals(SubtitleChoice.File, session.choice)
                assertTrue(scene.testNodes().any { it.hasTestLabel("local.vtt") })
                assertFalse(scene.testNodes().any { it.hasTestLabel(track.label) })

                offline.value = false
                dialog.settle()
                assertTrue(scene.testNodes().any { it.hasTestLabel(track.label) })
                assertTrue(session.fileSelected)
            } finally {
                scene.close()
            }
        }
    }

    internal class OpeningControls(override val engine: WindowsVlcEngine) : PlayerRemote {
        override val intentPlaying = true
        override val visible = true
        override fun hide() = Unit
        override fun show() = Unit
        override fun toggle() = Unit
        override fun setPlaying(play: Boolean) = Unit
        override fun seekBy(deltaMs: Long) = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun saveBeforeExit() = Unit
    }
}
