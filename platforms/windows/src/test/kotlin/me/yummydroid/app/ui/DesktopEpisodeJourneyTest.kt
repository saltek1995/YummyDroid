package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopEpisodeJourneyTest : DesktopRenderFixture() {
    @Test fun oneClickOpensTheExactEpisodeAndBackAllowsTheSameChoiceAgain() = runBlocking(Dispatchers.Swing) {
        // Keep the real inline player and its Back handling without opening a media source.
        val player = DesktopPlayback(resolve = { _, _ -> throw IOException("Offline fixture") })
        val state = DesktopState(
            this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), player,
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            clickOnce(titles.first(), "Просмотры")
            awaitLabel("Серии", clickable = true)
            for ((episode, id) in listOf(1 to 101L, 2 to 102L, 1 to 101L)) {
                clickOnce("Серии")
                scene.action("Серия 1")
                scene.action("Серия 2")
                clickOnce("Серия $episode")
                awaitLabel(russianText(R.string.ui_retry), clickable = true)
                val session = checkNotNull(player.session)
                assertEquals(id, session.initial.id)
                assertEquals(episode.toString(), session.initial.episode)
                assertEquals(0L, session.resume(session.initial))
                scene.assertAbsent("Серия 3")

                scene.rightClick(scene.action("Серии"))
                awaitLabel("Смотреть", clickable = true)
                assertNull(player.session)
                assertEquals(1L, state.visibleTitle)
            }
            clickOnce("Серии")
            scene.rightClick(scene.action("Серия 1"))
            settle()
            scene.focused("Серии")
            scene.rightClick(scene.action("Серии"))
            settle()
            scene.focused(titles.first())
        }
    }

    @Test fun downloadedFirstEpisodeCanBeCancelledThenResumedWithOneClickPerChoice() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val shelf = DesktopShelf(temporary.newFolder())
        val first = VideoVariant(
            id = 301, animeId = 73, player = "Плеер", dubbing = "Ветер", episode = "1",
            url = "", index = 0, durationSeconds = 1_440, views = 0,
        )
        fun download(video: VideoVariant): java.io.File {
            DesktopDownloadTickets.save(directory, DesktopDownloadTicket(video, "Ночной причал", 1, complete = true))
            return directory.resolve(desktopMp4FileName(video)).apply { writeText("download") }
        }
        val file = download(first)
        download(first.copy(id = 302, episode = "2", index = 1))
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        shelf.localResume.save(0, key, DesktopLocalPosition(510_000, 1_440_000))
        val started = CompletableDeferred<Pair<Long, Long>>()
        val player = object : DesktopVideoPlayer {
            override suspend fun playEpisodes(
                title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
                onProgress: (VideoVariant, Long, Long) -> Unit,
            ) = throw AssertionError("A saved title must use its local recording")

            override suspend fun playRecordings(
                queue: DesktopRecordingQueue, resumeMs: Long,
                onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
            ) {
                val recording = queue.recordings[queue.startIndex]
                started.complete(checkNotNull(recording.ticket).video.id to resumeMs)
            }
        }
        val state = DesktopState(this, fixtures.offlineCatalog(), shelf, player, DesktopDownloads(this, directory))
        state.start()
        state.awaitLoaded()
        state.select(BrowseSection.Downloads)
        withScene(state, 960, 540) {
            awaitLabel("Ночной причал", clickable = true)
            clickOnce("Ночной причал")
            awaitLabel("Серии", clickable = true)
            assertTrue(state.details?.offlineMode == true)
            clickOnce("Серии")
            scene.action("Серия 2")
            clickOnce("Серия 1")
            scene.focused("Продолжить с 08:30")
            scene.rightClick(scene.action("С начала"))
            settle()
            scene.focused("Серия 1")
            assertFalse(started.isCompleted)
            clickOnce("Серия 1")
            clickOnce("Продолжить с 08:30")
            assertEquals(301L to 510_000L, withTimeout(5_000) { started.await() })
            scene.assertAbsent("С начала", "Серия 2")
            scene.rightClick(scene.action("Серии"))
            awaitLabel("Ночной причал", clickable = true)
            scene.focused("Ночной причал")
        }
    }

    private fun RenderSession.clickOnce(vararg labels: String) {
        val point = scene.action(*labels).boundsInWindow.center
        scene.sendPointerEvent(PointerEventType.Move, point)
        scene.sendPointerEvent(
            PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary,
        )
        frame()
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
        settle()
    }
}
