package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.DownloadProgressInfo
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.decodeAppJsonOrNull
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.encodeAppJson

class DownloadServiceTest {
    @Test
    fun activeTransfersRecheckNetworkAndSettingsWithoutQueryingForEveryBuffer() {
        var now = 0L
        var networkAllowed = true
        var calls = 0
        val checks = DownloadNetworkChecks(allowed = { calls++; networkAllowed }, clockMs = { now })
        assertTrue(checks.isAllowed())
        repeat(1000) { assertTrue(checks.isAllowed()) }
        assertEquals(1, calls)
        networkAllowed = false
        now = 250L
        assertFalse(checks.isAllowed())
        repeat(1000) { assertFalse(checks.isAllowed()) }
        assertEquals(2, calls)
        networkAllowed = true
        now = 500L
        assertTrue(checks.isAllowed())
    }

    @Test
    fun fastDownloadPublishesFourIntermediateUpdatesPerSecondAndCompletionImmediately() {
        var now = 0L
        val updates = DownloadProgressUpdates { now }
        val published = mutableListOf<Long>()
        repeat(1_000) { index ->
            now = index.toLong()
            val progress = DownloadProgressInfo(index / 1_000f, downloadedBytes = index * 8_192L)
            if (updates.shouldPublish(1L, progress)) published += now
        }
        assertEquals(listOf(0L, 250L, 500L, 750L), published)
        assertTrue(updates.shouldPublish(1L, DownloadProgressInfo(1f, downloadedBytes = 8_192_000L)))
        assertFalse(updates.shouldPublish(1L, DownloadProgressInfo(1f, downloadedBytes = 8_192_000L)))
    }

    @Test
    fun downloadSourceVoiceQualityAndNewAttemptArePublishedWithoutWaiting() {
        val updates = DownloadProgressUpdates { 0L }
        val initial = DownloadProgressInfo(0f, qualityTitle = "720p", voiceTitle = "Voice A")
        assertTrue(updates.shouldPublish(1L, initial))
        assertFalse(updates.shouldPublish(1L, initial.copy(fraction = 0.1f)))
        assertTrue(updates.shouldPublish(2L, initial))
        assertTrue(updates.shouldPublish(2L, initial.copy(voiceTitle = "Voice B")))
        assertTrue(updates.shouldPublish(2L, initial.copy(voiceTitle = "Voice B", qualityTitle = "1080p")))
        assertTrue(DownloadProgressUpdates { 0L }.shouldPublish(2L, initial))
    }

    @Test
    fun sourceWaitLetsAnIndependentPlanUseTheOnlyTransferSlot() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 1))
        val waiting = CompletableDeferred<Unit>()
        val retry = CompletableDeferred<Unit>()
        var now = 0L
        val events = mutableListOf<String>()
        val first = commands.launch(this, animeId = 1L, planId = "first") {
            commands.runVideo(10L) {
                limits.execute(
                    shouldStop = { false },
                    nowMs = { now },
                    wait = { waiting.complete(Unit); retry.await() },
                ) { attempt ->
                    events += "first $attempt"
                    if (attempt == 1) Result.failure(DownloadSourceCoolingDown(300_000L, 429)) else Result.success(Unit)
                }
            }
        }
        withTimeout(5_000) { waiting.await() }
        val second = commands.launch(this, animeId = 1L, planId = "second") {
            commands.runVideo(11L) {
                limits.execute(shouldStop = { false }) {
                    events += "second"
                    Result.success(Unit)
                }
            }
        }
        withTimeout(5_000) { second.join() }
        assertEquals(listOf("first 1", "second"), events)
        assertFalse(commands.isIdle())
        now = 300_000L
        retry.complete(Unit)
        withTimeout(5_000) { first.join() }
        assertEquals(listOf("first 1", "second", "first 2"), events)
        assertTrue(commands.isIdle())
    }

    @Test
    fun replayedCommandSamePlanAndOverlappingFilesCannotStartDuplicateWriters() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val id = commands.reserve(1L, null)
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val first = commands.launch(this, id = id, planId = "first") {
            commands.runVideo(10L) {
                writing.complete(Unit)
                release.await()
                events += "finished"
            }
        }
        withTimeout(5_000) { writing.await() }
        val replay = commands.launch(this, id = id, planId = "first") { events += "replayed" }
        assertSame(first, replay)
        val resume = commands.launch(this, animeId = 1L, videoId = 11L, planId = "first") { events += "resume" }
        val overlap = commands.launch(this, animeId = 1L, planId = "other") {
            commands.runVideo(10L) { events += "same file" }
        }
        val independent = commands.launch(this, animeId = 2L) {
            commands.runVideo(10L) { events += "other title" }
        }
        withTimeout(5_000) { independent.join() }
        assertEquals(listOf("other title"), events)
        release.complete(Unit)
        resume.join()
        overlap.join()
        assertEquals(listOf("other title", "finished"), events.take(2))
        assertEquals(setOf("resume", "same file"), events.drop(2).toSet())
        assertTrue(commands.isIdle())
    }

    @Test
    fun viewerChangeDrainsAllRunningCommandsBeforeNewDownloadsStart() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val started = List(2) { CompletableDeferred<Unit>() }
        val release = List(2) { CompletableDeferred<Unit>() }
        val outgoing = started.indices.map { index ->
            commands.launch(this, animeId = index + 1L) {
                started[index].complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { release[index].await() }
                }
            }
        }
        try {
            withTimeout(5_000) { started.forEach { it.await() } }
            commands.cancelForAccountChange()
            assertFalse(commands.isIdle())
            var entered = false
            val next = commands.launch(this, animeId = 3L) { entered = true }
            release[0].complete(Unit)
            outgoing[0].join()
            yield()
            assertFalse(entered)
            release[1].complete(Unit)
            next.join()
            assertTrue(entered)
            assertTrue(outgoing.all { it.isCancelled })
            assertTrue(commands.isIdle())
        } finally {
            release.forEach { it.complete(Unit) }
        }
    }

    @Test
    fun replacingAnUpdateDrainsItsPredecessorAndDiscardsUndeliveredOldRequests() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val writing = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        commands.launch(this) {
            writing.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopping.complete(Unit)
                withContext(NonCancellable) { releaseWriter.await() }
                events += "old writer stopped"
            }
        }
        writing.await()
        val undelivered = commands.reserve(0L, null)
        val replacement = commands.reserve(0L, null, replacePending = true)
        val next = commands.launch(this, id = replacement) { events += "new update" }
        commands.launch(this, id = undelivered) { events += "obsolete update" }.join()
        stopping.await()
        assertTrue(events.isEmpty())
        releaseWriter.complete(Unit)
        next.join()

        assertEquals(listOf("old writer stopped", "new update"), events)
    }

    @Test
    fun deletingOneEpisodeStopsItsWriterAndSkipsItsLaterAttemptsWhileTheBatchContinues() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val writing = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        val otherWriting = CompletableDeferred<Unit>()
        val releaseOther = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val batch = commands.launch(this, animeId = 1L) {
            coroutineScope {
                launch {
                    val downloaded = commands.runVideo(10L) {
                        writing.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            stopping.complete(Unit)
                            withContext(NonCancellable) { releaseWriter.await() }
                            events += "target stopped"
                        }
                    }
                    assertFalse(downloaded)
                    assertFalse(commands.runVideo(10L) { events += "target redownloaded" })
                    assertFalse(commands.runVideo(99L, "1") { events += "target redownloaded" })
                    assertTrue(commands.runVideo(12L) { events += "next episode" })
                }
                launch {
                    commands.runVideo(11L) {
                        otherWriting.complete(Unit)
                        releaseOther.await()
                        events += "other episode completed"
                    }
                }
            }
        }
        writing.await()
        otherWriting.await()
        val deletion = launch { commands.withMaintenance(DownloadRemoval(1L, setOf(10L), setOf("1"))) { events += "deleted" } }
        stopping.await()
        assertTrue(events.isEmpty())
        releaseWriter.complete(Unit)
        deletion.join()
        assertTrue(batch.isActive)
        assertTrue(events.indexOf("target stopped") < events.indexOf("deleted"))
        releaseOther.complete(Unit)
        batch.join()

        assertTrue("next episode" in events)
        assertTrue("other episode completed" in events)
        assertFalse("target redownloaded" in events)
    }

    @Test
    fun cleanupAlsoCancelsRequestsWhoseAndroidIntentsHaveNotReachedTheService() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val removed = commands.reserve(1L, 10L)
        val retained = commands.reserve(2L, 20L)
        val events = mutableListOf<Long>()

        commands.withMaintenance(DownloadRemoval(1L)) {}
        commands.launch(this, animeId = 1L, videoId = 10L, id = removed) { events += 1L }.join()
        commands.launch(this, animeId = 2L, videoId = 20L, id = retained) { events += 2L }.join()
        commands.launch(this, animeId = 1L, videoId = 10L) { events += 3L }.join()

        assertEquals(listOf(2L, 3L), events)
    }

    @Test
    fun cacheResetDrainsTheWriterAndCancelsCommandsWaitingBehindIt() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val writing = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        commands.launch(this) {
            writing.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopping.complete(Unit)
                withContext(NonCancellable) { releaseWriter.await() }
                events += "writer stopped"
            }
        }
        writing.await()
        commands.launch(this) { events += "old queued command" }

        val reset = async { commands.withMaintenance { events += "cache cleared" } }
        stopping.await()
        assertTrue(events.isEmpty())
        releaseWriter.complete(Unit)
        reset.await()

        assertEquals(listOf("writer stopped", "cache cleared"), events)
        assertTrue(commands.isIdle())
    }

    @Test
    fun commandsAddedDuringCacheResetWaitUntilDeletionFinishes() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val clearing = CompletableDeferred<Unit>()
        val releaseClear = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val reset = launch {
            commands.withMaintenance {
                clearing.complete(Unit)
                releaseClear.await()
                events += "cache cleared"
            }
        }
        clearing.await()
        val next = commands.launch(this) { events += "new download" }
        yield()
        assertTrue(events.isEmpty())
        releaseClear.complete(Unit)
        reset.join()
        next.join()

        assertEquals(listOf("cache cleared", "new download"), events)
    }

    @Test
    fun closingTheInitiatingScreenStillCompletesResetBeforeReleasingFutureCommands() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val writing = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        var cleared = false
        var nextStarted = false
        commands.launch(this) {
            writing.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopping.complete(Unit)
                withContext(NonCancellable) { releaseWriter.await() }
            }
        }
        writing.await()
        val reset = launch { commands.withMaintenance { cleared = true } }
        stopping.await()
        reset.cancel()
        val next = commands.launch(this) { nextStarted = true }
        yield()
        assertFalse(reset.isCompleted)
        assertFalse(nextStarted)
        releaseWriter.complete(Unit)
        reset.join()
        next.join()

        assertTrue(cleared)
        assertTrue(nextStarted)
    }

    @Test
    fun resumedTicketRequiresTheSameVideoTitleEpisodeVoiceAndProvider() {
        val selected = downloadPlanTestVideo(5, "CVH", "AniDUB", "5", 720)
        val ticket = DownloadTaskRequest(
            selected.animeId, selected.id, "Anime", "5", groupKey = selected.groupKey,
            preferredQualityName = PreferredQuality.P720.name, episodeKey = "5",
            voiceKey = selected.downloadPlanVoiceKey, playerId = selected.playerId, sourceKey = selected.downloadSourceKey,
        )
        val queue = DownloadCenterController()
        val id = queue.addTask(ticket)
        queue.requestPause(id)
        val saved = queue.state.value.tasks.encodeAppJson()
        val restored = DownloadCenterController(restored = saved.decodeAppJsonOrNull<List<DownloadTaskUi>>()!!)
            .task(id)!!.identity
        assertEquals(ticket.identity, restored)
        val wrong = listOf(
            selected.copy(id = 99, localFiles = listOf(offlineFile("720p"))),
            selected.copy(animeId = 99), selected.copy(episode = "6"), selected.copy(dubbing = "other"),
            selected.copy(player = "Alloha"), selected.copy(playerId = 99),
        )
        wrong.forEach { assertTrue(restored.requestedVideos(listOf(it)).isEmpty()) }
        val refreshed = selected.copy(url = "https://example.test/renewed")
        assertTrue(restored.requestedVideos(wrong + refreshed).isEmpty())
        assertEquals(listOf(refreshed), restored.requestedVideos(listOf(wrong.first(), refreshed)))
        assertTrue(restored.copy(groupKey = "").requestedVideos(listOf(refreshed)).isEmpty())
        assertTrue(restored.copy(sourceKey = "other").requestedVideos(listOf(refreshed)).isEmpty())
        assertTrue(restored.copy(voiceKey = "other").requestedVideos(listOf(refreshed)).isEmpty())
        assertTrue(restored.copy(planId = "missing").requestedVideos(listOf(refreshed)).isEmpty())
    }

    @Test
    fun restoredYummyTaskCannotStartButItsCompletedFileIsStillAvailable() {
        val video = downloadPlanTestVideo(5, "Yummy", "Studio", "5", 720)
            .copy(url = "https://cdn.test/film.mp4", localFiles = listOf(offlineFile("720p")))
        val ticket = DownloadTaskIdentity(video.animeId, video.id, video.groupKey,
            preferredQualityName = PreferredQuality.P720.name, sourceKey = video.downloadSourceKey)
        assertTrue(ticket.requestedVideos(listOf(video)).isEmpty())
        assertEquals(video.localFiles.single(), video.completedDownloadFile(PreferredQuality.P720))
    }

    @Test
    fun autoIsOnlyValidForAFixedFileAndAnUnknownQualityCannotBecomeAuto() {
        val video = downloadPlanTestVideo(5, "CVH", "AniDUB", "5", 720)
        val ticket = DownloadTaskIdentity(video.animeId, video.id, video.groupKey)
        val fixed = video.copy(url = "https://example.test/file.mp4")
        assertEquals(listOf(fixed), ticket.requestedVideos(listOf(fixed)))
        assertTrue(ticket.requestedVideos(listOf(video)).isEmpty())
        assertTrue(ticket.copy(preferredQualityName = "unknown").requestedVideos(listOf(fixed)).isEmpty())
    }

    @Test
    fun legacyUnnamedPlayerCannotChangeHostsWhenTheLinkIsRefreshed() {
        val video = downloadPlanTestVideo(5, "", "AniDUB", "5", 720).copy(url = "https://first.test/file.mp4")
        val oldTicket = DownloadTaskIdentity(video.animeId, video.id, video.groupKey)
        assertTrue(oldTicket.requestedVideos(listOf(video)).isEmpty())
        val ticket = oldTicket.copy(sourceKey = video.downloadSourceKey)
        assertEquals(listOf(video), ticket.requestedVideos(listOf(video)))
        assertTrue(ticket.requestedVideos(listOf(video.copy(url = "https://other.test/file.mp4"))).isEmpty())
    }

    @Test
    fun cancelWinsWhenTaskHasCancelAndPauseRequests() {
        val result = resolveDownloadTaskInterruption(
            taskCancelRequested = true,
            parentCancelRequested = false,
            taskPauseRequested = true,
            parentPauseRequested = false,
        )

        assertEquals(DownloadTaskInterruption.Cancelled, result)
    }

    @Test
    fun parentCancelWinsOverTaskPause() {
        val result = resolveDownloadTaskInterruption(
            taskCancelRequested = false,
            parentCancelRequested = true,
            taskPauseRequested = true,
            parentPauseRequested = false,
        )

        assertEquals(DownloadTaskInterruption.Cancelled, result)
    }

    @Test
    fun taskPausePausesWhenCancelIsNotRequested() {
        val result = resolveDownloadTaskInterruption(
            taskCancelRequested = false,
            parentCancelRequested = false,
            taskPauseRequested = true,
            parentPauseRequested = false,
        )

        assertEquals(DownloadTaskInterruption.Paused, result)
    }

    @Test
    fun parentPausePausesWhenCancelIsNotRequested() {
        val result = resolveDownloadTaskInterruption(
            taskCancelRequested = false,
            parentCancelRequested = false,
            taskPauseRequested = false,
            parentPauseRequested = true,
        )

        assertEquals(DownloadTaskInterruption.Paused, result)
    }

    @Test
    fun noStopRequestDoesNotInterruptTask() {
        val result = resolveDownloadTaskInterruption(
            taskCancelRequested = false,
            parentCancelRequested = false,
            taskPauseRequested = false,
            parentPauseRequested = false,
        )

        assertNull(result)
    }

    @Test
    fun preRunningPauseDoesNotClearStopRequest() {
        val result = resolveDownloadTaskInterruptionHandling(
            interruption = resolveDownloadTaskInterruption(
                taskCancelRequested = false,
                parentCancelRequested = false,
                taskPauseRequested = true,
                parentPauseRequested = false,
            ),
            clearStopRequestOnCancel = true,
            clearStopRequestOnPause = false,
        )

        assertEquals(
            DownloadTaskInterruptionHandling(
                interruption = DownloadTaskInterruption.Paused,
                clearStopRequest = false,
                waitingForUnmetered = null,
            ),
            result,
        )
    }

    @Test
    fun retryCheckpointPauseClearsStopRequestAndResetsNetworkWait() {
        val result = resolveDownloadTaskInterruptionHandling(
            interruption = resolveDownloadTaskInterruption(
                taskCancelRequested = false,
                parentCancelRequested = false,
                taskPauseRequested = true,
                parentPauseRequested = false,
            ),
            clearStopRequestOnCancel = true,
            clearStopRequestOnPause = true,
            waitingForUnmetered = false,
        )

        assertEquals(
            DownloadTaskInterruptionHandling(
                interruption = DownloadTaskInterruption.Paused,
                clearStopRequest = true,
                waitingForUnmetered = false,
            ),
            result,
        )
    }

    @Test
    fun cancelCheckpointClearsStopRequest() {
        val result = resolveDownloadTaskInterruptionHandling(
            interruption = resolveDownloadTaskInterruption(
                taskCancelRequested = true,
                parentCancelRequested = false,
                taskPauseRequested = false,
                parentPauseRequested = false,
            ),
            clearStopRequestOnCancel = true,
            clearStopRequestOnPause = false,
        )

        assertEquals(
            DownloadTaskInterruptionHandling(
                interruption = DownloadTaskInterruption.Cancelled,
                clearStopRequest = true,
                waitingForUnmetered = null,
            ),
            result,
        )
    }

    @Test
    fun downloadAllTargetsStayWithTheRequestedPlayerAndVoice() {
        val videos = listOf(
            downloadVideo(id = 3, player = "Kodik", dubbing = "MiraiDUB", episode = "2", index = 3),
            downloadVideo(id = 1, player = "CVH", dubbing = "AniDUB", episode = "1", index = 1),
            downloadVideo(id = 2, player = "Alloha", dubbing = "MiraiDUB", episode = "1", index = 2),
        )

        val targets = videos.selectDownloadAllTargets(preferredGroupKey = videos.first().groupKey)

        assertEquals(listOf(3L), targets.map { it.id })
    }

    @Test
    fun downloadAllTargetsRejectAMissingGroup() {
        val videos = listOf(
            downloadVideo(id = 1, player = "Kodik", dubbing = "Voice", episode = "1", index = 2),
            downloadVideo(id = 2, player = "CVH", dubbing = "Voice", episode = "1", index = 3),
            downloadVideo(id = 3, player = "Alloha", dubbing = "Voice", episode = "2", index = 1),
        )

        val targets = videos.selectDownloadAllTargets(preferredGroupKey = "missing|voice")

        assertTrue(targets.isEmpty())
    }

    @Test
    fun completionCannotUseAnOlderFileOfAnotherQuality() {
        val downloaded720 = downloadVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniDUB",
            episode = "1",
            index = 1,
            offlineFiles = listOf(offlineFile("720p")),
        )
        assertEquals(offlineFile("720p"), downloaded720.completedDownloadFile(PreferredQuality.P720))
        assertNull(downloaded720.completedDownloadFile(PreferredQuality.P1080))
        val previous = offlineFile("1080p").copy(playbackUrl = "file:///previous.mp4")
        val downloaded = downloaded720.copy(
            localPlaybackUrl = downloaded720.localFiles.single().playbackUrl,
            localFiles = listOf(previous) + downloaded720.localFiles,
        )
        assertNull(downloaded.completedDownloadFile(PreferredQuality.P1080))
        assertEquals(offlineFile("720p"), downloaded.completedDownloadFile(PreferredQuality.P720))
    }

    @Test
    fun notificationSummaryTextUsesStableAsciiSeparator() {
        assertEquals("2/5 - 1 MB/s", downloadNotificationSummaryText("2/5", "1 MB/s"))
        assertEquals("2/5", downloadNotificationSummaryText("2/5", null))
    }

    @Test
    fun downloadTaskSubtitleShowsVoiceSourceAndQuality() {
        val video = downloadVideo(id = 1, player = "Player Alloha", dubbing = "AniLibria", episode = "1", index = 1)

        assertEquals(
            "AniLibria \u2022 Alloha \u2022 1080p",
            video.downloadTaskSubtitle(quality = "1080p", voice = "AniLibria"),
        )
    }

    @Test
    fun downloadTaskActionPreservesVideoAnimeAndPlanRoutes() {
        val videoTask = downloadTask(videoId = 20L)
        val animeTask = downloadTask(videoId = null)
        val planTask = downloadTask(videoId = null, planId = "plan-1", isBatchSummary = true)

        assertEquals(DOWNLOAD_ACTION_VIDEO, downloadActionForTask(videoTask))
        assertEquals(DOWNLOAD_ACTION_ANIME, downloadActionForTask(animeTask))
        assertEquals(DOWNLOAD_ACTION_PLAN, downloadActionForTask(planTask))
    }

    private fun downloadVideo(
        id: Long,
        player: String,
        dubbing: String,
        episode: String,
        index: Int,
        offlineFiles: List<OfflineVideoFile> = emptyList(),
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 10,
            player = player,
            dubbing = dubbing,
            episode = episode,
            url = "https://example.test/$id",
            index = index,
            durationSeconds = null,
            views = 0,
            localFiles = offlineFiles,
        )
    }

    private fun offlineFile(qualityTitle: String): OfflineVideoFile {
        return OfflineVideoFile(
            playbackUrl = "file:///episode.m3u8",
            bytes = 1024,
            qualityTitle = qualityTitle,
        )
    }

    private fun downloadTask(
        videoId: Long?,
        planId: String = "",
        isBatchSummary: Boolean = false,
    ): DownloadTaskUi {
        return DownloadTaskUi(
            id = 1L,
            animeId = 10L,
            videoId = videoId,
            title = "Anime",
            episodeTitle = "Episode",
            planId = planId,
            isBatchSummary = isBatchSummary,
        )
    }
}
