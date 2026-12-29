package me.yummydroid.app.ui

import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PreferredQuality
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import me.yummydroid.app.BrowseSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopLocalPlaybackFlowTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var downloadsRoot: File
    private lateinit var storage: DesktopShelf

    @Test
    fun siteEpisodeCanStartFromItsDownloadWithoutAVideoIdOrNetwork() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            val saved = savedRecording(firstViewer.id)
            val progress = requireNotNull(saved.progressEntry(DesktopLocalPosition(36_000, 100_000), null))
            val fromSite = progress.copy(videoId = 0, voice = "", episode = "1.0")
            assertNull(downloads.downloadedEpisode(fromSite.asProgress().copy(animeId = 200)))
            assertNull(downloads.downloadedEpisode(progress.asProgress().copy(episode = "2")))
            assertNull(downloads.downloadedEpisode(fromSite.asProgress().copy(episode = "")))
            storage.save(firstViewer.id, fromSite.copy(positionMs = 47_000L, updatedAt = fromSite.updatedAt + 1))
            open(fromSite.anime.id, resume = fromSite)
            await { player.recordingCalls.isNotEmpty() }
            assertEquals(47_000L, player.recordingCalls.single().resumeMs)
            storage.clearHistory(firstViewer.id)
            open(fromSite.anime.id, resume = fromSite)
            await { !loading }
            assertEquals(1, player.recordingCalls.size)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun offlineTitleAndShelfUseTheDisplayButDirectPlaybackKeepsTheChosenFile() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            await { !loading }
            val directory = downloadsRoot.resolve("viewer-${firstViewer.id}").apply { mkdirs() }
            val base = ticket()
            for (quality in listOf(PreferredQuality.P1080, PreferredQuality.P720)) {
                val saved = base.copy(quality = quality)
                directory.resolve(saved.mediaName).writeText("recording")
                DesktopDownloadTickets.save(directory, saved)
            }
            downloads.refresh()
            val files = awaitValue { downloads.recordings?.takeIf { it.size == 2 } }
            val high = files.single { it.ticket?.quality == PreferredQuality.P1080 }
            val low = files.single { it.ticket?.quality == PreferredQuality.P720 }
            playbackScreenHeightPx = { 720 }
            playbackQualities.select(base.video.animeId, PreferredQuality.Auto)
            applyFilters(BrowseFilters(offlineOnly = true))
            await { !loading && items.size == 1 }
            openGridTitle(base.video.animeId)
            assertTrue(details?.offlineMode == true)
            play(checkNotNull(details).videos.single(), 0)
            await { player.recordingCalls.size == 1 }
            val initial = player.recordingCalls.last().queue
            assertEquals(low, initial.recordings[initial.startIndex])
            assertEquals(files.toSet(), initial.catalog.toSet())
            assertEquals(PreferredQuality.Auto, initial.preferredQuality)
            back()
            await { selected == null && !loading }
            chooseRecording(high)
            await { player.recordingCalls.size == 2 }
            val direct = player.recordingCalls.last().queue
            assertEquals(high, direct.recordings[direct.startIndex])
            assertEquals(PreferredQuality.P1080, direct.preferredQuality)
            val progress = checkNotNull(high.progressEntry(DesktopLocalPosition(36_000, 100_000), null))
            storage.save(firstViewer.id, progress)
            open(base.video.animeId, resume = progress)
            await { player.recordingCalls.size == 3 }
            val resume = player.recordingCalls.last()
            assertEquals(36_000L, resume.resumeMs)
            assertEquals(low, resume.queue.recordings[resume.queue.startIndex])
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun disabledSyncKeepsTicketedPlaybackLocalAndClearsFileResumeOnCompletion() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            val saved = savedRecording(firstViewer.id)

            player.event = 40_000L to 100_000L
            chooseRecording(saved)
            await { history.singleOrNull()?.positionMs == 40_000L }
            assertEquals(40_000L, storage.history(firstViewer.id).single().positionMs)
            assertEquals(saved.ticket!!.video.id, history.single().videoId)
            assertEquals(40_000L, positions[saved.resumeKey]?.positionMs)
            assertEquals(1, player.recordingCalls.size)

            player.event = 100_000L to 100_000L
            open(saved.ticket.video.animeId, resume = history.single())
            await { history.singleOrNull()?.positionMs == 100_000L }
            assertEquals(100_000L, storage.history(firstViewer.id).single().positionMs)
            assertEquals(40_000L, player.recordingCalls.last().resumeMs)
            assertEquals(100_000L, history.single().positionMs)
            assertTrue(saved.resumeKey !in positions)
            assertTrue(storage.localResume.positions(firstViewer.id).isEmpty())
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun offlineCatalogOpensAndReturnsToTheSameViewerWithoutFetchingDetails() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        runState(CallbackPlayer(), requests) {
            login(firstViewer, "first-token", remember = false)
            await { !loading }
            val saved = savedRecording(firstViewer.id)
            applyFilters(BrowseFilters(offlineOnly = true))
            await { !loading && items.size == 1 }
            val id = items.single().id
            assertEquals(saved.ticket!!.video.animeId, id)
            assertTrue(paging.savedTitles)
            openGridTitle(id)
            assertTrue(details?.offlineMode == true)
            back()
            await { selected == null && !loading }
            assertEquals(id, items.single().id)
            assertTrue(paging.savedTitles)
            login(secondViewer, "other-token", remember = false)
            await { !loading }
            applyFilters(BrowseFilters(offlineOnly = true))
            await { !loading && paging.savedTitles }
            assertTrue(items.isEmpty())
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun unavailableSearchKeepsLocalCardsOnReturnAndRefreshRestoresSiteResults() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val searches = CopyOnWriteArrayList<String>()
        runState(CallbackPlayer(), requests, searchResponse = { query ->
            searches += query
            if (searches.size == 1) throw java.net.SocketTimeoutException()
            """{"response":[{"anime_id":2,"title":"Online title"}]}"""
        }) {
            login(firstViewer, "first-token", remember = false)
            await { !loading }
            val id = savedRecording(firstViewer.id).ticket!!.video.animeId
            applySearch("title")
            await { !loading && paging.savedTitles }
            assertEquals(BrowseSection.Catalog, section)
            assertEquals("title", query)
            assertEquals(id, items.single().id)
            openGridTitle(id)
            assertTrue(details?.offlineMode == true)
            back()
            await { selected == null && !loading }
            select(BrowseSection.History)
            select(BrowseSection.Catalog)
            await { !loading }
            assertEquals(id, items.single().id)
            assertTrue(paging.savedTitles)
            assertEquals(listOf("title"), searches)
            reload()
            await { !loading }
            assertEquals(2L, items.single().id)
            assertTrue(!paging.savedTitles)
            assertEquals(listOf("title", "title"), searches)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun interruptedTitleRequestUsesOnlyTheActiveViewersRecording() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        runState(CallbackPlayer(), requests, offlineTitle = true) {
            login(firstViewer, "first-token", remember = false)
            await { !loading }
            val opening = context
            val file = savedRecording(firstViewer.id)
            val id = file.ticket!!.video.animeId
            open(id)
            await { !loading }
            val title = checkNotNull(details)
            assertTrue(title.offlineMode)
            assertTrue(title.videos.single().isOfflineAvailable)
            assertEquals(opening, context)
            back()
            await { selected == null && !loading }
            assertEquals(BrowseSection.Catalog, section)
            assertEquals(opening, context)
            val attempts = requests.count { it == "GET /anime/1" }
            open(id)
            await { !loading }
            assertTrue(requests.count { it == "GET /anime/1" } > attempts)
            assertTrue(details?.offlineMode == true)
            back()
            login(secondViewer, "second-token", remember = false)
            await { !loading }
            open(id)
            await { !loading }
            assertNull(selected)
            assertNull(details)
            assertTrue(!message.isNullOrBlank())
        }
    }

    @Test
    fun savedTitlePlaysAndRefreshesOfflineUntilViewerChanges() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            select(BrowseSection.Downloads)
            val file = savedRecording(firstViewer.id)
            val title = downloads.savedTitles.single()
            openSavedTitle(title)
            val opened = checkNotNull(details)
            assertTrue(opened.offlineMode)
            val video = opened.videos.single()
            assertTrue(video.isOfflineAvailable)
            play(video, 12_345)
            await { player.recordingCalls.size == 1 }
            assertEquals(12_345L, player.recordingCalls.single().resumeMs)
            assertTrue(file.file.delete())
            reload()
            await { selected == null }
            assertEquals(BrowseSection.Downloads, section)
            assertTrue(requests.toString(), requests.isEmpty())
            openSavedTitle(title)
            assertNull(selected)
            savedRecording(firstViewer.id)
            openSavedTitle(downloads.savedTitles.single())
            assertTrue(details?.offlineMode == true)
            login(secondViewer, "other-token", remember = false)
            await { selected == null }
            openSavedTitle(title)
            assertNull(selected)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun reopenedDownloadOffersResumeOrStartOverAndNeverFetchesItsCatalogTitle() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            val saved = savedRecording(firstViewer.id)

            player.event = 45_000L to 100_000L
            chooseRecording(saved)
            await { localPosition(saved)?.positionMs == 45_000L }
            player.event = null

            chooseRecording(saved)
            await { localChoice?.position?.positionMs == 45_000L }
            confirmLocalResume(resume = true)
            await { player.recordingCalls.size == 2 }
            assertEquals(45_000L, player.recordingCalls.last().resumeMs)

            chooseRecording(saved)
            await { localChoice?.position?.positionMs == 45_000L }
            confirmLocalResume(resume = false)
            await { player.recordingCalls.size == 3 }
            assertEquals(0L, player.recordingCalls.last().resumeMs)
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun legacyGuestDownloadClearsProgressOnStartOverAndIgnoresItAfterReplacement() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            val file = downloadsRoot.resolve(desktopMp4FileName(ticket().video)).apply { writeText("first") }
            downloads.refresh()
            val saved = awaitValue { downloads.recordings?.singleOrNull() }
            assertNull(saved.ticket)
            val firstKey = saved.resumeKey
            player.event = 50_000L to 100_000L
            chooseRecording(saved)
            await { positions[firstKey]?.positionMs == 50_000L }
            assertEquals(saved, player.recordingCalls.single().queue.recordings.single())
            assertEquals(50_000L, storage.localResume.positions(0)[firstKey]?.positionMs)
            assertTrue(history.isEmpty())
            assertTrue(storage.history(0).isEmpty())
            assertTrue(requests.toString(), requests.isEmpty())

            chooseRecording(saved)
            await { localChoice?.position?.positionMs == 50_000L }
            player.event = 0L to 100_000L
            confirmLocalResume(resume = false)
            await { player.recordingCalls.size == 2 }
            assertEquals(0L, player.recordingCalls.last().resumeMs)
            await { firstKey !in positions }
            assertTrue(firstKey !in storage.localResume.positions(0))

            player.event = 12_000L to 100_000L
            chooseRecording(saved)
            await { positions[firstKey]?.positionMs == 12_000L }
            player.event = null

            file.writeText("replacement media")
            downloads.refresh()
            val replacement = awaitValue { downloads.recordings?.singleOrNull()?.takeIf { it.resumeKey != firstKey } }
            chooseRecording(saved)
            assertNull(localChoice)
            chooseRecording(replacement)
            await { player.recordingCalls.size == 4 }
            assertNull(localChoice)
            assertEquals(replacement, player.recordingCalls.last().queue.recordings.single())
            assertEquals(0L, player.recordingCalls.last().resumeMs)
            assertTrue(history.isEmpty())
            assertTrue(storage.history(0).isEmpty())
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun damagedFilePositionsDoNotPreventSavingDownloadedTitleHistory() = runBlocking {
        val player = CallbackPlayer()
        runState(player, CopyOnWriteArrayList()) {
            login(firstViewer, "first-token", remember = false)
            val saved = savedRecording(firstViewer.id)
            val broken = temporary.root.resolve("shelf/local-resume-${firstViewer.id}.json")
            broken.writeText("damaged")
            player.event = 40_000L to 100_000L
            chooseRecording(saved)
            await { history.singleOrNull()?.positionMs == 40_000L }
            assertEquals(40_000L, storage.history(firstViewer.id).single().positionMs)
            assertEquals("damaged", broken.readText())
            assertTrue(positions.isEmpty())
            assertTrue(message.orEmpty().contains("сохранить"))
        }
    }

    @Test
    fun damagedTitleHistoryDoesNotPreventResumingAnEpisodeFromDownloads() = runBlocking {
        val player = CallbackPlayer()
        runState(player, CopyOnWriteArrayList()) {
            login(firstViewer, "first-token", remember = false)
            val saved = savedRecording(firstViewer.id)
            val broken = temporary.root.resolve("shelf/history-${firstViewer.id}.json")
            broken.writeText("damaged")
            player.event = 30_000L to 100_000L
            chooseRecording(saved)
            await { positions[saved.resumeKey]?.positionMs == 30_000L }
            assertEquals(30_000L, storage.localResume.positions(firstViewer.id)[saved.resumeKey]?.positionMs)
            assertEquals("damaged", broken.readText())
            assertTrue(history.isEmpty())
            assertTrue(message.orEmpty().contains("сохранить"))
        }
    }

    @Test
    fun accountSwitchDismissesResumeIgnoresStaleCallbacksAndRejectsOtherViewersRecording() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            val firstSaved = savedRecording(firstViewer.id)
            player.event = 30_000L to 100_000L
            chooseRecording(firstSaved)
            await { localPosition(firstSaved)?.positionMs == 30_000L }
            player.event = null
            chooseRecording(firstSaved)
            await { localChoice != null }

            login(secondViewer, "second-token", remember = false)
            await { profile == secondViewer }
            assertNull(localChoice)
            val callsBeforeRejectedFile = player.recordingCalls.size
            chooseRecording(firstSaved)
            assertEquals(callsBeforeRejectedFile, player.recordingCalls.size)

            player.emitRecording(firstSaved, 70, 100)
            assertEquals(30_000L, storage.history(firstViewer.id).single().positionMs)
            assertTrue(history.isEmpty())
            assertTrue(storage.history(secondViewer.id).isEmpty())
            assertTrue(positions.isEmpty())
            assertTrue(requests.toString(), requests.isEmpty())
        }
    }

    @Test
    fun downloadedEpisodeUsesTheSameOptInAndJournalAsOnlinePlayback() = runBlocking {
        val player = CallbackPlayer()
        val requests = CopyOnWriteArrayList<String>()
        runState(player, requests) {
            login(firstViewer, "first-token", remember = false)
            val saved = savedRecording(firstViewer.id)
            player.event = 25_000L to 100_000L
            chooseRecording(saved)
            await { history.singleOrNull()?.positionMs == 25_000L }
            assertTrue(storage.pending(firstViewer.id).single().videoIds.isEmpty())
            changeSync(true)
            await { !historyLoading }
            assertTrue(requests.none { it.startsWith("PUT") })
            player.event = 45_000L to 100_000L
            chooseRecording(saved)
            await { localChoice != null }
            confirmLocalResume(resume = true)
            await { storage.pending(firstViewer.id).singleOrNull()?.sent == true }
            val change = storage.pending(firstViewer.id).single()
            assertEquals(45_000L, change.progress?.positionMs)
            assertEquals(listOf(101L), change.videoIds)
            assertEquals(listOf("PUT /video/101"), requests.filter { it.startsWith("PUT") })
        }
    }

    private suspend fun DesktopState.savedRecording(viewer: Long): DesktopDownloads.Recording {
        val directory = downloadsRoot.resolve("viewer-$viewer").apply { mkdirs() }
        val ticket = ticket()
        val file = directory.resolve(desktopMp4FileName(ticket.video)).apply { writeText("recording") }
        DesktopDownloadTickets.save(directory, ticket.copy(complete = true))
        downloads.refresh()
        return awaitValue { downloads.recordings?.singleOrNull()?.takeIf { it.file == file } }
    }

    private fun DesktopState.localPosition(saved: DesktopDownloads.Recording) =
        positions[desktopLocalKey(saved.file, saved.bytes, saved.modified)]

    private suspend fun runState(
        player: CallbackPlayer,
        requests: MutableList<String>,
        offlineTitle: Boolean = false,
        searchResponse: ((String) -> String)? = null,
        actions: suspend DesktopState.() -> Unit,
    ) = coroutineScope {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.encodedPath != "/anime") requests += "${request.method} ${request.url.encodedPath}"
            if (offlineTitle && request.url.encodedPath == "/anime/1") throw java.net.SocketTimeoutException()
            val search = request.url.queryParameter("q")?.let { searchResponse?.invoke(it) }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body((search ?: if (request.method == "PUT") "{\"response\":true}" else "{\"response\":[]}").toResponseBody()).build()
        }.build()
        storage = DesktopShelf(temporary.newFolder("shelf"))
        // These scenarios require local-only history. A fresh account now reads site history at login.
        storage.setSyncEnabled(firstViewer.id, false)
        storage.setSyncEnabled(secondViewer.id, false)
        downloadsRoot = temporary.newFolder("downloads")
        DesktopState(this, DesktopCatalog(YummyAnimeApi(client)), storage, player,
            DesktopDownloads(this, downloadsRoot)).run {
            start()
            actions()
        }
    }

    private suspend fun <T> awaitValue(value: () -> T?): T = withTimeout(5_000) {
        var found = value()
        while (found == null) {
            delay(1)
            found = value()
        }
        found
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(1)
    }

    private fun ticket() = DesktopDownloadTicket(
        VideoVariant(101, 1, "Player", playerId = 2, dubbing = "Voice", episode = "1", index = 0,
            url = "", durationSeconds = 100, views = 0),
        title = "Offline title", createdAt = 1, complete = true,
    )

    private class CallbackPlayer : DesktopVideoPlayer {
        data class RecordingCall(val queue: DesktopRecordingQueue, val resumeMs: Long)

        val recordingCalls = mutableListOf<RecordingCall>()
        var event: Pair<Long, Long>? = null
        private var recordingProgress: ((DesktopDownloads.Recording, Long, Long) -> Unit)? = null

        override suspend fun playEpisodes(
            title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
            onProgress: (VideoVariant, Long, Long) -> Unit,
        ) = error("Local videos must not open the network player")

        override suspend fun playRecordings(
            queue: DesktopRecordingQueue, resumeMs: Long,
            onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
        ) {
            recordingCalls += RecordingCall(queue, resumeMs)
            recordingProgress = onProgress
            event?.let { (position, duration) -> onProgress(queue.recordings[queue.startIndex], position, duration) }
        }

        fun emitRecording(recording: DesktopDownloads.Recording, positionMs: Long, durationMs: Long) =
            recordingProgress?.invoke(recording, positionMs, durationMs)
    }

    private companion object {
        val firstViewer = UserProfile(42, "First", "")
        val secondViewer = UserProfile(84, "Second", "")
    }
}
