package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.playbackQualityChoices
import me.yummydroid.app.player.PlayerChoices
import me.yummydroid.app.player.playerSelection
import me.yummydroid.app.sourceSelectionKey
import me.yummydroid.app.ui.DesktopDownloads.Recording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopRecordingQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private fun video(number: Int) = VideoVariant(
        id = number.toLong(), animeId = 7, player = "Player", playerId = 12, dubbing = "Voice",
        episode = number.toString(), index = number, url = "", durationSeconds = null, views = 0,
    )

    private fun save(
        video: VideoVariant, directory: File = folder.root, quality: PreferredQuality = PreferredQuality.Auto,
    ): Recording {
        val file = directory.resolve(desktopMp4FileName(video, quality)).apply { writeText("recording") }
        val ticket = DesktopDownloadTicket(video, "Аниме", 1, complete = true, quality = quality)
        return Recording(file, file.length(), file.lastModified(), ticket)
    }

    private fun assertQueue(expected: DesktopRecordingQueue, actual: DesktopRecordingQueue) {
        assertEquals(expected.recordings, actual.recordings)
        assertEquals(expected.startIndex, actual.startIndex)
        val session = DesktopPlaybackSession(actual, 0)
        val (previous, next) = session.adjacent(session.initial)
        assertEquals(expected.recordings.getOrNull(expected.startIndex - 1)?.ticket?.video?.id, previous?.id)
        assertEquals(expected.recordings.getOrNull(expected.startIndex + 1)?.ticket?.video?.id, next?.id)
    }

    @Test
    fun localFileValidationRunsOffTheCallerAndCancelledPreparationNeverReplacesTheSession() = runBlocking {
        val caller = Thread.currentThread()
        val original = save(video(1))
        val file = object : File(original.file.path) {
            var onPath: () -> Unit = {}
            override fun toPath(): Path {
                onPath()
                return super.toPath()
            }
        }
        val queue = DesktopRecordingQueue(listOf(original.copy(file = file)), 0)
        val player = DesktopPlayback(options = {
            assertSame(caller, Thread.currentThread())
            DesktopPlayerOptions(fullscreen = true)
        })
        val checked = CompletableDeferred<Thread>()
        file.onPath = { checked.complete(Thread.currentThread()) }
        fun start() = launch(start = CoroutineStart.UNDISPATCHED) {
            player.playRecordings(queue, 123) { _, _, _ -> error("no progress") }
        }
        val first = start()
        try {
            val session = withTimeout(5_000) {
                assertNotSame(caller, checked.await())
                while (player.session == null) yield()
                checkNotNull(player.session)
            }
            assertTrue(session.options.fullscreen)
            assertEquals(123L, session.resume(session.initial))
            session.finished.complete(session.initial.id)
            first.join()
        } finally {
            first.cancelAndJoin()
        }
        val completed = checkNotNull(player.completedVideoId)
        val checking = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        file.onPath = {
            assertNotSame(caller, Thread.currentThread())
            checking.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
        }
        val cancelled = start()
        try {
            withTimeout(5_000) { checking.await() }
            assertNull(player.session)
            cancelled.cancel()
        } finally {
            release.countDown()
            cancelled.cancelAndJoin()
        }
        assertNull(player.session)
        // Even a transient publication would have cleared the previous completion.
        assertEquals(completed, player.completedVideoId)
    }

    @Test
    fun mixedSessionUsesOnlyTheViewersCheckedFileAndKeepsOnlineQualityChoices() {
        val original = save(video(1))
        val recording = original.copy(ticket = checkNotNull(original.ticket).copy(quality = PreferredQuality.P720, legacyName = true))
        val network = video(1).copy(url = "https://example.invalid/1", sourceQualities = listOf(SourceQuality(1080)))
        fun build(quality: PreferredQuality, manual: String? = null) =
            listOf(recording).episodePlayback(network, listOf(network), quality, manual)
        assertEquals(network, build(PreferredQuality.Auto).queue.run { episodes[startIndex] })
        assertEquals(network, build(PreferredQuality.P720).queue.run { episodes[startIndex] })
        val playback = build(PreferredQuality.Auto, "local")
        val session = DesktopPlaybackSession(
            "Title", playback.queue.episodes, playback.queue.startIndex, 500, DesktopPlayerOptions(), { _, _, _ -> },
            downloads = playback.files,
        )
        assertTrue(!session.offline)
        assertEquals(recording.file.absolutePath, session.localPath(session.initial))
        assertEquals(null, session.localPath(network))
        val choices = session.initial.playbackQualityChoices(session.videos, emptyList(), session.offline)
        assertEquals(listOf(network, session.initial), choices.map { it.video })
        assertEquals(network, build(PreferredQuality.P1080).queue.run { episodes[startIndex] })
        assertEquals(network, build(PreferredQuality.Auto, network.sourceSelectionKey).queue.run { episodes[startIndex] })
        recording.file.appendText("replaced")
        assertFailsWith<IOException> { session.localPath(session.initial) }
    }

    @Test
    fun temporaryOfflineAccessUsesOnlyMatchingDownloadsAndNeverUnlocksALocalQueue() {
        val first = video(1).copy(url = "https://example.invalid/watch/1")
        val next = video(2).copy(url = "https://example.invalid/watch/2")
        val recording = save(video(2))
        val otherSource = save(video(1).copy(id = 3, playerId = 16, player = "Other"))
        val otherVoice = save(video(1).copy(id = 4, dubbing = "Other voice"))
        val mixed = listOf(recording, otherSource, otherVoice).episodePlayback(
            first, listOf(first, next), PreferredQuality.Auto, manualSource = null,
        )
        val session = DesktopPlaybackSession(
            "Title", mixed.queue.episodes, mixed.queue.startIndex, 500, DesktopPlayerOptions(), { _, _, _ -> },
            downloads = mixed.files,
        )
        val local = DesktopPlaybackSession(desktopRecordingQueue(recording, listOf(recording)), 0)
        val online = ContentContext(profileId = 12L)
        val offline = online.copy(offline = true)
        assertTrue(session.access(offline).offlineOnly)
        assertEquals(null, session.localVariant(first, PreferredQuality.Auto, 720))
        val saved = checkNotNull(session.adjacent(first, session.access(offline).offlineOnly).second)
        assertEquals(recording.file.absolutePath, session.localPath(saved))
        assertTrue(!session.access(online).offlineOnly)
        assertEquals(next, session.adjacent(first, session.access(online).offlineOnly).second)
        assertTrue(local.access(offline).offlineOnly)
        assertTrue(local.access(online).offlineOnly)
        assertEquals(recording.file.absolutePath, local.localPath(local.initial))
    }

    @Test
    fun ordersLocalEpisodesAroundSelectionAndStopsBeforeMissingWholeNumbers() {
        val first = save(video(1))
        val extra = save(video(15).copy(episode = "1,50"))
        val second = save(video(2))
        val fourth = save(video(4))
        val available = listOf(fourth, second, first, extra)
        assertQueue(DesktopRecordingQueue(listOf(first, extra, second), 1), desktopRecordingQueue(extra, available))
        assertQueue(DesktopRecordingQueue(listOf(fourth), 0), desktopRecordingQueue(fourth, available))
        assertQueue(DesktopRecordingQueue(listOf(extra), 0), desktopRecordingQueue(extra, listOf(first, second)))
    }

    @Test
    fun stopsAtAnotherViewerSourceOrUnavailableRecordingInBothDirections() {
        val first = save(video(1))
        val third = save(video(3))
        val second = save(video(2))
        for (middle in listOf(
            save(video(2), folder.newFolder("viewer-2")),
            save(video(2).copy(animeId = 8)),
            save(video(2).copy(id = 20, dubbing = "VOICE")),
            save(video(2).copy(id = 21, player = "Other")),
            save(video(2).copy(id = 22, playerId = 19)),
            second.copy(ticket = null),
            second.copy(file = first.file),
            second.copy(bytes = second.bytes + 1),
            second.copy(modified = second.modified + 1),
        )) {
            val available = listOf(first, middle, third)
            assertQueue(DesktopRecordingQueue(listOf(first), 0), desktopRecordingQueue(first, available))
            assertQueue(DesktopRecordingQueue(listOf(third), 0), desktopRecordingQueue(third, available))
        }
        assertTrue(second.file.delete())
        val available = listOf(first, second, third)
        assertQueue(DesktopRecordingQueue(listOf(first), 0), desktopRecordingQueue(first, available))
    }

    @Test
    fun neverGuessesBetweenVariantsOrStepsPastAnUnavailableFractionalEpisode() {
        val first = save(video(1))
        val second = save(video(2))
        for (other in listOf(
            save(video(2).copy(id = 20, episode = "02.0")),
            save(video(2).copy(id = 21, episode = "Special")),
            save(video(15).copy(episode = "1.5", dubbing = "Other")),
        )) {
            val available = listOf(second, first, other)
            assertQueue(DesktopRecordingQueue(listOf(first), 0), desktopRecordingQueue(first, available))
            assertQueue(DesktopRecordingQueue(listOf(second), 0), desktopRecordingQueue(second, available))
        }
    }

    @Test
    fun playerCatalogKeepsBothQualitiesWhileAutoAndPositionUseTheRightRecording() {
        val firstLow = save(video(1), quality = PreferredQuality.P720)
        val firstHigh = save(video(1), quality = PreferredQuality.P1080)
        val nextLow = save(video(2), quality = PreferredQuality.P720)
        val nextHigh = save(video(2), quality = PreferredQuality.P1080)
        val alternate = save(video(1).copy(id = 10, player = "Other", playerId = 20))
        val voice = save(video(1).copy(id = 11, dubbing = "Another"))
        val later = save(video(4))
        val all = listOf(nextHigh, firstLow, firstHigh, nextLow, alternate, voice, later)
        val foreign = save(video(1), folder.newFolder("viewer-2"), PreferredQuality.P480)
        for (pool in listOf(all, all.reversed())) {
            val automatic = desktopRecordingQueue(firstHigh, pool, screenHeightPx = 720, explicitFile = false)
            assertEquals(listOf(firstLow, nextLow), automatic.recordings)
            val queue = desktopRecordingQueue(firstHigh, pool + foreign, screenHeightPx = 720)
            assertEquals(listOf(firstHigh, nextLow), queue.recordings)
            val reported = mutableListOf<Recording>()
            val session = DesktopPlaybackSession(queue, 120) { recording, _, _ -> reported += recording }
            assertEquals(firstHigh.file.absolutePath, session.localPath(session.initial))
            assertEquals(all.map { it.file.absolutePath }.toSet(), session.videos.map(session::localPath).toSet())
            val choices = PlayerChoices(session.initial, session.videos, session.offline)
            assertEquals(1, choices.sources.size)
            assertEquals(2, choices.voices.size)
            assertEquals(listOf("1", "2", "4"), playerEpisodeQueue(session.initial, session.videos).episodes.map { it.episode })
            fun menu(video: VideoVariant) = video.playbackQualityChoices(session.videos, emptyList(), session.offline)
            val options = menu(session.initial)
            assertEquals(listOf(1080, 720), options.map { it.quality.height })
            val low = options.last().video
            assertEquals(firstLow.file.absolutePath, session.localPath(low))
            session.record(low, 300, 1000)
            assertEquals(120L, session.resume(session.initial))
            assertEquals(300L, session.resume(low))
            val next = checkNotNull(session.adjacent(low).second)
            val auto = low.playerSelection(next, 300, PreferredQuality.Auto, false)
                .withRecordingQuality(session.videos, 720).video
            assertEquals(nextLow.file.absolutePath, session.localPath(auto))
            assertEquals(listOf(1080, 720), menu(auto).map { it.quality.height })
            val high = low.playerSelection(next, 300, PreferredQuality.P1080, false)
                .withRecordingQuality(session.videos, 720).video
            assertEquals(nextHigh.file.absolutePath, session.localPath(high))
            assertEquals(null, session.adjacent(high).second)
            session.record(high, 100, 1000)
            assertEquals(listOf(firstLow, nextHigh), reported)
        }
    }

    @Test
    fun unreadableCopyDoesNotHideTheValidQualityButAMissingFractionalEpisodeStopsStepping() {
        val first = save(video(1))
        val low = save(video(2), quality = PreferredQuality.P720)
        val high = save(video(2), quality = PreferredQuality.P1080)
        val extra = save(video(15).copy(episode = "1.5"))
        assertTrue(high.file.delete())
        val files = listOf(first, high, low)
        val queue = desktopRecordingQueue(first, files)
        assertQueue(DesktopRecordingQueue(listOf(first, low), 0), queue)
        assertTrue(high !in queue.catalog)
        val surviving = desktopRecordingQueue(high, files, explicitFile = false)
        assertEquals(low, surviving.recordings[surviving.startIndex])
        assertFailsWith<IOException> { DesktopPlaybackSession(desktopRecordingQueue(high, files), 0) }
        assertTrue(extra.file.delete())
        val interrupted = desktopRecordingQueue(first, files + extra)
        assertQueue(DesktopRecordingQueue(listOf(first), 0), interrupted)
        assertEquals(listOf(first, low), interrupted.catalog)
        assertQueue(DesktopRecordingQueue(listOf(low), 0), desktopRecordingQueue(low, files + extra))
    }

    @Test
    fun positionAndPathAreBoundToTheRecordingRatherThanTheProvider() {
        val first = save(video(1).copy(url = "https://example.invalid/1.mp4", localPlaybackUrl = "file:///C:/other.mp4"))
        val second = save(video(2))
        val session = DesktopPlaybackSession(desktopRecordingQueue(second, listOf(first, second)), 120)
        assertEquals(120L, session.resume(session.initial))
        assertEquals(first.file.absolutePath, session.localPath(session.videos.first()))
        session.record(session.initial, 175, 1000)
        assertEquals(175L, session.resume(session.initial))
        session.record(session.initial, 1000, 1000)
        assertEquals(0L, session.resume(session.initial))
    }

    @Test
    fun onlyActiveSessionSamplesWithValidTimesUpdatePlaybackHistory() {
        val selected = video(1)
        val samples = mutableListOf<Pair<Long, Long>>()
        val session = DesktopPlaybackSession(
            "Title", listOf(selected), 0, 120, DesktopPlayerOptions(),
            onProgress = { _, time, duration -> samples += time to duration },
        )
        session.record(selected, 125, 0)
        session.record(selected, -1, 200)
        session.record(selected, 130, -1)
        session.record(selected, 201, 200)
        session.record(video(2), 140, 200)
        session.finished.complete(null)
        session.record(selected, 150, 200)

        assertEquals(125L, session.resume(selected))
        assertEquals(0L, session.resume(video(2)))
        assertEquals(listOf(125L to 0L), samples)
    }

    @Test
    fun ticketlessFilesStaySingleAndCannotBeInsertedIntoAQueue() {
        val first = save(video(1)).copy(ticket = null)
        val second = save(video(2))
        val available = listOf(first, second)
        val queue = desktopRecordingQueue(first, available)
        assertEquals(DesktopRecordingQueue(listOf(first), 0), queue)
        val session = DesktopPlaybackSession(queue, 0)
        assertTrue(session.initial.isOfflineAvailable)
        assertEquals(first.file.absolutePath, session.localPath(session.initial))
        assertFailsWith<IOException> { DesktopPlaybackSession(DesktopRecordingQueue(available, 1), 0) }
    }

    @Test
    fun changedFilesAreRecheckedOnEveryStep() {
        val first = save(video(1))
        val second = save(video(2))
        val queue = desktopRecordingQueue(first, listOf(first, second))
        val session = DesktopPlaybackSession(queue, 0)
        second.file.appendText("changed")
        assertFailsWith<IOException> { session.localPath(session.videos[1]) }
        assertTrue(second.file.delete())
        assertEquals(first.file.absolutePath, session.localPath(session.initial))
        assertTrue(first.file.delete())
        assertFailsWith<IOException> { session.localPath(session.initial) }
        assertFailsWith<IOException> { DesktopPlaybackSession(queue, 0) }
    }

    @Test
    fun refusesMismatchedTicketsUnsafePathsAndMalformedQueues() {
        val first = save(video(1))
        val second = save(video(2))
        val other = save(video(2), folder.newFolder("viewer-9"))
        val unsafeType = folder.newFile("YummyDroid-7-1.mp4.exe").apply { writeText("recording") }
        val directory = folder.newFolder("YummyDroid-7-5.mp4")
        for (unsafe in listOf(
            second.copy(ticket = first.ticket),
            first.copy(bytes = first.bytes + 1),
            first.copy(modified = first.modified + 1),
            first.copy(file = File("""\\server\share\YummyDroid-7-1.mp4""")),
            Recording(unsafeType, unsafeType.length(), unsafeType.lastModified()),
            Recording(directory, directory.length(), directory.lastModified()),
        )) {
            assertFailsWith<IOException> { DesktopPlaybackSession(DesktopRecordingQueue(listOf(unsafe), 0), 0) }
        }
        for (invalid in listOf(
            listOf(first, other), listOf(first, first), listOf(second, first),
            listOf(first, first.copy(ticket = second.ticket)),
            listOf(first, save(video(3))), listOf(first, save(video(2).copy(id = 24, dubbing = "Other"))),
        )) {
            assertFailsWith<IOException> { DesktopPlaybackSession(DesktopRecordingQueue(invalid, 0), 0) }
        }
        assertFailsWith<IOException> { DesktopPlaybackSession(DesktopRecordingQueue(emptyList(), 0), 0) }
        assertFailsWith<IOException> { DesktopPlaybackSession(DesktopRecordingQueue(listOf(first), -1), 0) }
    }

    @Test
    fun rejectsSymbolicLinksToRecordingsAndViewerDirectories() {
        val target = save(video(1), folder.newFolder("viewer-1"))
        val fileLink = folder.root.resolve(target.file.name)
        val directoryLink = folder.root.resolve("viewer-2")
        try {
            Files.createSymbolicLink(fileLink.toPath(), target.file.toPath())
            Files.createSymbolicLink(directoryLink.toPath(), target.file.parentFile.toPath())
        } catch (failure: IOException) {
            assumeNoException(failure) // Windows may require developer mode to create a symlink.
        } catch (failure: UnsupportedOperationException) {
            assumeNoException(failure)
        }
        for (file in listOf(fileLink, directoryLink.resolve(target.file.name))) {
            val linked = target.copy(file = file)
            assertFailsWith<IOException> { DesktopPlaybackSession(DesktopRecordingQueue(listOf(linked), 0), 0) }
        }
    }
}
