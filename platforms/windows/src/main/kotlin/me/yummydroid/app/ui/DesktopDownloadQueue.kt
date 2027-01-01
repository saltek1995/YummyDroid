package me.yummydroid.app.ui

import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.OfflineTitle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.yummydroid.app.DownloadAdmission
import me.yummydroid.app.DownloadBatchStatus
import me.yummydroid.app.DownloadPauseReason
import me.yummydroid.app.DownloadPlanProgress
import me.yummydroid.app.DownloadPlanMember
import me.yummydroid.app.DownloadPlanResults
import me.yummydroid.app.DownloadPlanSlot
import me.yummydroid.app.DownloadQueueEntry
import me.yummydroid.app.DownloadTaskRequest
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUpdate
import me.yummydroid.app.applyUpdate
import me.yummydroid.app.restored
import me.yummydroid.app.shouldPause
import me.yummydroid.app.shouldResumeAutomatically
import me.yummydroid.app.stopped
import me.yummydroid.app.admitDownload
import me.yummydroid.app.DownloadExecutionLimits
import me.yummydroid.app.DownloadExecutionStatus
import me.yummydroid.app.downloadHttpStatus
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.resolveExecution
import me.yummydroid.app.hasTicketQualityChoice
import me.yummydroid.app.DownloadRetrySources
import me.yummydroid.app.reservedDownloadIds
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.DownloadSourceCooldowns
import me.yummydroid.app.data.withDownloadSource
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.resolveDownloadPlaybacks
import me.yummydroid.app.data.resolveSampledDownloadQualities
import me.yummydroid.app.data.transferDownloadPlaybacks
import me.yummydroid.app.data.withoutLocalPlayback
import me.yummydroid.app.data.isCompletedVideoSize
import me.yummydroid.app.data.isDashStream
import me.yummydroid.app.data.isHlsStream
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.matchesDownloadSource
import me.yummydroid.app.releasesDownload

private val desktopQualityHeights = PreferredQuality.entries.mapNotNull { it.height }.joinToString("|")
internal val desktopRecordingName = Regex(
    """YummyDroid-(\d+)-(\d+)(?:-(?:$desktopQualityHeights)p)?\.mp4""", RegexOption.IGNORE_CASE,
)

internal class DesktopDownloads(
    private val scope: CoroutineScope,
    private val folder: File = desktopPlatform.downloadsDirectory,
    private val cooldowns: DownloadSourceCooldowns = DesktopPreferences().downloadCooldowns,
    private val resolveStream: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream = ::resolveDesktopDownloadStream,
    private val transfer: suspend (
        ResolvedPlayback, File, PreferredQuality, DownloadBandwidthLimiter, (Long, Long) -> Unit,
    ) -> File = ::downloadDesktopMp4,
) {
    class Task(
        val video: VideoVariant,
        val title: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        val quality: PreferredQuality = PreferredQuality.Auto,
        val batch: DownloadPlanProgress.Entry? = null,
        val legacyName: Boolean = false,
        val sourceKey: String = video.downloadSourceKey,
        val fixedFile: Boolean = quality.height == null && !video.hasTicketQualityChoice(),
    ) : DownloadQueueEntry {
        override val identity get() = snapshot.identity
        val storageQuality get() = quality.desktopStorageQuality(legacyName)
        val name get() = desktopMp4FileName(video, storageQuality)
        private var snapshot by mutableStateOf(
            (batch?.let { it.member?.request(video, quality, title, it.status.value.completed) }
                ?: DownloadTaskRequest(
                    video.animeId, video.id, title, video.episode, quality.title, groupKey = video.groupKey,
                    preferredQualityName = quality.name, playerId = video.playerId,
                    episodeKey = video.downloadEpisodeKey, voiceKey = video.downloadPlanVoiceKey,
                )).createTask(video.id).copy(sourceKey = sourceKey, createdAtMs = createdAt, updatedAtMs = createdAt),
        )
        var unsupportedMedia by mutableStateOf(false)
            private set
        var httpStatus by mutableStateOf<Int?>(null)
            private set
        var savedBytes by mutableStateOf<Long?>(null)
        var switched = false
        override val queueState get() = snapshot.queueState
        val active get() = snapshot.isActive
        val paused get() = snapshot.isWaiting
        val failed get() = snapshot.state == DownloadTaskState.Failed
        val released get() = snapshot.state.releasesDownload
        val autoResume get() = (quality.height != null || fixedFile) &&
            snapshot.shouldResumeAutomatically(includeInterrupted = true)
        fun shouldPause(reason: DownloadPauseReason) = snapshot.shouldPause(reason)
        var executionStatus by mutableStateOf<DownloadExecutionStatus?>(null)
            private set
        // The MP4 indexer reports a zero total while preparing the local video.
        val preparing get() = executionStatus == null && queueState == DownloadQueueState.Running && snapshot.totalBytes == 0L
        val progress: Pair<Long, Long>?
            get() = snapshot.run {
                if (state == DownloadTaskState.Running || downloadedBytes > 0L || totalBytes >= 0L) {
                    downloadedBytes to totalBytes
                } else null
            }

        fun ticket() = DesktopDownloadTicket(
            video, title, createdAt, quality = quality, pendingState = snapshot.state, legacyName = legacyName,
            member = batch?.member, sourceKey = sourceKey, fixedFile = fixedFile,
        )

        fun updateExecutionStatus(status: DownloadExecutionStatus) {
            if (!active) return
            snapshot = snapshot.applyUpdate(status.taskUpdate())
            executionStatus = status
        }

        fun report(bytes: Long, total: Long) {
            // A callback from the previous transfer cannot end a scheduler wait.
            if (!active || (queueState == DownloadQueueState.Queued && executionStatus != null)) return
            executionStatus = null
            snapshot = snapshot.applyUpdate(DownloadTaskUpdate(
                state = DownloadTaskState.Running, downloadedBytes = bytes, totalBytes = total,
            ))
        }

        fun stop(state: DownloadTaskState, failure: Exception? = null, commit: Boolean = true) {
            snapshot = snapshot.stopped(state)
            executionStatus = null
            unsupportedMedia = failure is InvalidHlsMedia
            httpStatus = failure?.downloadHttpStatus()
            if (commit) batch?.record(snapshot.state)
        }

        fun restore(state: DownloadTaskState?, saved: Pair<Long, Long>?) {
            snapshot = snapshot.copy(state = state ?: DownloadTaskState.Paused).restored()
            batch?.record(snapshot.state)
            savedProgress(saved)
        }

        fun savedProgress(saved: Pair<Long, Long>?) {
            if (saved != null) snapshot = snapshot.applyUpdate(
                DownloadTaskUpdate(downloadedBytes = saved.first, totalBytes = saved.second),
            )
            savedBytes = saved?.first ?: 0L
        }

        lateinit var job: Job
    }

    data class Recording(val file: File, val bytes: Long, val modified: Long, val ticket: DesktopDownloadTicket? = null) {
        val resumeKey = desktopLocalKey(file, bytes, modified)
        val displayTitle get() = ticket?.title?.takeIf(String::isNotBlank) ?: file.name
    }

    private class Viewer(val id: Long, val directory: File) {
        val limits = DownloadExecutionLimits()
        // Persist pending items even while the first transfer occupies its slot.
        // Changes to the same owner's tickets are ordered before a re-enqueue.
        val updates = DesktopDownloadLocks.updatesFor(directory)
        val queue = mutableStateListOf<Task>()
        val touched = mutableSetOf<String>()
        val restoringPlans = mutableMapOf<Pair<Long, String>, DownloadPlanProgress>()
        var restored = false
        var pauseOnRestore = false
    }

    // Older versions saved unowned recordings in the root. Only guests list that directory.
    private val viewers = mutableMapOf(0L to Viewer(0L, folder))
    private var viewer by mutableStateOf(viewers.getValue(0L))
    private var scan: Job? = null
    var onCompleted: (suspend (Long, Recording) -> Unit)? = null
    var resolveVideos: (suspend (Long, VideoVariant) -> List<VideoVariant>)? = null
    val guest: Boolean get() = viewer.id == 0L
    val tasks: List<Task> get() = viewer.queue.toList()
    val activeCount: Int get() = viewer.queue.count { it.active }
    var recordings by mutableStateOf<List<Recording>?>(emptyList())
        private set

    val savedTitles by derivedStateOf { recordings.orEmpty().savedTitles() }

    // Startup and viewer changes may still be scanning the current directory.
    suspend fun savedTitlesFor(id: Long): List<OfflineTitle> {
        val owner = viewer
        if (owner.id != id) return emptyList()
        while (owner === viewer) {
            val current = scan
            current?.join()
            if (current === scan && owner === viewer) return savedTitles
        }
        return emptyList()
    }

    private var settings = AppSettings()

    fun updateLimits(settings: AppSettings) {
        this.settings = settings
        viewer.limits.update(settings)
    }

    fun switchViewer(id: Long) {
        require(id >= 0)
        val previous = viewer
        if (previous.id == id) return
        viewer = viewers.getOrPut(id) { Viewer(id, folder.resolve("viewer-$id")) }
        viewer.limits.update(settings)
        recordings = emptyList()
        previous.queue.forEach { task ->
            task.switched = true
            pause(previous, task, DownloadPauseReason.ViewerChange)
        }
        // A signed-in startup can replace the initial guest before the guest was ever bound.
        if (!previous.restored && (scan != null || previous.queue.isNotEmpty())) pauseUnrestored(previous)
        refresh()
    }

    fun enqueue(video: VideoVariant, title: String = ""): Boolean {
        if (!canDownloadDesktopVideo(video) || video.hasTicketQualityChoice()) return false
        return enqueue(Task(video, title), resolve = false)
    }

    fun queued(animeId: Long, catalog: List<VideoVariant> = emptyList()): Set<Long> =
        viewer.queue.reservedDownloadIds(animeId, catalog)

    fun downloaded(animeId: Long, withoutTicket: Boolean = false): Set<Long> = buildSet {
        for (file in recordings.orEmpty()) {
            if (withoutTicket && file.ticket != null) continue
            val match = desktopRecordingName.matchEntire(file.file.name) ?: continue
            if (match.groupValues[1].toLongOrNull() == animeId) match.groupValues[2].toLongOrNull()?.let { add(it) }
        }
    }

    suspend fun resolveQualities(
        voices: Set<String>,
        videos: List<VideoVariant>,
    ): Map<String, List<PreferredQuality>> = resolveSampledDownloadQualities(
        voices, videos.filter(::canDownloadDesktopVideo), waitingFor = cooldowns::waitingFor,
        resolve = ::resolveCandidate,
    )

    private suspend fun resolveCandidate(video: VideoVariant, quality: PreferredQuality): ResolvedVideoStream =
        cooldowns.withDownloadSource(video) { resolveStream(video, quality) }

    fun enqueuePlan(plan: DownloadPlan, videos: List<VideoVariant>): StateFlow<DownloadBatchStatus> {
        val catalog = videos.filter { it.animeId == plan.animeId && canDownloadDesktopVideo(it) }
        val execution = plan.resolveExecution(
            downloadCatalog(plan.animeId, catalog), queued(plan.animeId, catalog),
            downloadedWithoutQuality = downloaded(plan.animeId, withoutTicket = true),
        )
        val progress = execution.start()
        execution.targets.forEachIndexed { index, target ->
            val entry = progress.entry(index)
            val task = Task(
                target.video.withoutLocalPlayback(), plan.animeTitle, quality = target.quality, batch = entry,
            )
            if (!enqueue(task, resolve = false)) entry.record(DownloadTaskState.Interrupted)
        }
        return progress.status
    }

    // A reused video ID does not authorize replacing another task's checkpoint.
    private fun Task.conflictsWith(other: Task): Boolean =
        video.animeId == other.video.animeId && video.id == other.video.id &&
            (identity != other.identity || name != other.name)

    private fun Viewer.admit(task: Task, resumeStopped: Boolean): Boolean {
        if (queue.any { it.conflictsWith(task) }) return false
        when (val admission = queue.admitDownload(task.identity, resumeStopped = resumeStopped)) {
            DownloadAdmission.New -> Unit
            is DownloadAdmission.Keep -> return false
            is DownloadAdmission.Resume -> {
                if (admission.existing.identity != task.identity) return false
                task.batch?.record(DownloadTaskState.Queued)
                queue.remove(admission.existing)
                queue.removeAll(admission.redundant)
            }
        }
        queue.add(task)
        if (!restored) touched.add(task.name)
        return true
    }

    // Retire finished tasks even in hidden queues. Only the visible list needs a refresh.
    private fun Viewer.retireTask(task: Task): Boolean = task.released && queue.remove(task) && this === viewer

    private fun enqueue(task: Task, resolve: Boolean): Boolean {
        if (!scope.isActive) return false
        val owner = viewer
        if (!owner.admit(task, resumeStopped = resolve || task.batch == null)) return false
        val ticket = task.ticket()
        // A queued ticket must survive shutdown even if it is still waiting for a writer slot.
        val prepared = scope.async(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                owner.updates.withLock {
                    withContext(Dispatchers.IO) { owner.directory.prepare(ticket) }
                }
            }
        }
        task.job = DownloadRun(owner, task).start(prepared, resolve)
        return true
    }

    private enum class Preparation { Existing, Ready, Failed }

    private fun File.canSavePending(ticket: DesktopDownloadTicket): Boolean =
        !resolve(ticket.mediaName).isRecording() && ticket.canResume && DesktopDownloadTickets.canUseCheckpoint(this, ticket)

    private fun File.prepare(ticket: DesktopDownloadTicket): Preparation = try {
        check(Files.isDirectory(Files.createDirectories(toPath()), NOFOLLOW_LINKS))
        if (hasRecording(ticket)) {
            recordCompletion(ticket)
            Preparation.Existing
        } else {
            check(canSavePending(ticket))
            DesktopDownloadTickets.save(this, ticket)
            Preparation.Ready
        }
    } catch (_: Exception) {
        Preparation.Failed
    }

    private inner class DownloadRun(private val owner: Viewer, private val task: Task) {
        private fun stopped() = owner !== viewer || !task.active

        fun start(prepared: Deferred<Preparation>, resolve: Boolean): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val transferred = try {
                execute(prepared, resolve)
            } catch (cancelled: CancellationException) {
                if (task.active) task.stop(DownloadTaskState.Interrupted)
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                task.stop(DownloadTaskState.Failed, failure)
                checkpointStop(owner, task)
                updateSavedBytes(owner, task)
                null
            } finally {
                if (owner.retireTask(task) && scope.isActive) refresh()
            }
            // Export never occupies a network slot or changes the outcome of a completed download.
            if (transferred != null) export(transferred)
        }

        private fun retrySources(resolve: Boolean) = DownloadRetrySources(
            listOf(task.video), task.video, task.quality, DownloadSourcePolicy.Mp4ProviderResolver,
            refreshOnStart = resolve, requestedSourceKey = task.sourceKey,
        ) {
            val fetch = resolveVideos ?: throw IOException("Не удалось обновить список серий")
            fetch(owner.id, task.video)
        }

        private suspend fun CoroutineScope.execute(prepared: Deferred<Preparation>, resolve: Boolean): File? {
            val sources = retrySources(resolve)
            val outcome = owner.limits.execute(
                output = task.name,
                shouldStop = ::stopped,
                onStatus = { if (!stopped()) task.updateExecutionStatus(it) },
            ) { attempt ->
                val file = when (prepared.await()) {
                    Preparation.Existing -> null
                    Preparation.Ready -> download(sources, attempt)
                    Preparation.Failed -> throw IOException("Не удалось сохранить задание")
                }
                Result.success(file)
            } ?: return null
            val file = outcome.result.getOrThrow()
            if (task.active) task.stop(DownloadTaskState.Completed)
            return file
        }

        private suspend fun CoroutineScope.download(sources: DownloadRetrySources, attempt: Int): File {
            val (candidate, choices) = sources.forAttempt(attempt, ::stopped) ?: throw IOException("Серия недоступна")
            // Legacy Auto tickets have no selected rendition. Only a fixed MP4 can be resumed safely.
            if (task.quality.height == null && candidate.hasTicketQualityChoice()) {
                throw IOException("Не удалось определить сохранённое качество.")
            }
            val playbacks = resolveDownloadPlaybacks(
                candidate, choices, task.quality, waitingFor = cooldowns::waitingFor, resolve = ::resolveCandidate,
            )
            val savedFile = transferDownloadPlaybacks(
                playbacks, isCancelled = ::stopped, waitingFor = { cooldowns.waitingFor(choices) },
            ) { playback -> transferPlayback(playback) }
            ensureActive()
            owner.updates.withLock {
                withContext(Dispatchers.IO) { publish(savedFile) }
            }
            return savedFile
        }

        private suspend fun CoroutineScope.transferPlayback(playback: ResolvedPlayback): File {
            ensureActive()
            if (viewer !== owner) throw CancellationException("Viewer changed")
            check(playback.video.matchesDownloadSource(task.video, task.sourceKey))
            if (task.quality.height == null && (playback.stream.isHlsStream() || playback.stream.isDashStream())) {
                throw IOException("Не удалось определить сохранённое качество.")
            }
            return cooldowns.withDownloadSource(playback.video) {
                transfer(playback, owner.directory, task.quality, owner.limits.bandwidthLimiter) { bytes, total ->
                    if (isActive) task.report(bytes, total)
                }
            }
        }

        private fun publish(file: File) {
            check(file == owner.directory.resolve(task.name) && file.isRecording()) {
                "Загрузка не создала файл выбранного качества."
            }
            try {
                DesktopDownloadTickets.save(owner.directory, task.ticket().copy(complete = true, pendingState = null))
            } catch (_: IOException) {
                // A label failure must not downgrade an already published recording.
            }
            owner.directory.recordCompletion(task.ticket())
        }

        private suspend fun export(file: File) {
            val completed = onCompleted ?: return
            val recording = withContext(Dispatchers.IO) {
                Recording(file, file.length(), file.lastModified(), task.ticket().copy(complete = true, pendingState = null))
            }
            if (!task.switched && owner === viewer) completed(owner.id, recording)
        }
    }

    fun pause(task: Task) {
        if (task in viewer.queue) pause(viewer, task, DownloadPauseReason.User)
    }

    private fun pause(owner: Viewer, task: Task, reason: DownloadPauseReason) {
        if (!task.shouldPause(reason)) return
        task.stop(DownloadTaskState.Paused)
        task.job.cancel()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            checkpointStop(owner, task)
            task.job.join()
            updateSavedBytes(owner, task)
        }
    }

    private suspend fun checkpointStop(owner: Viewer, task: Task) {
        // Join the directory waiters on the owner thread before cancellation can queue its cleanup.
        if (task !in owner.queue || task.active) return
        withContext(NonCancellable) {
            owner.updates.withLock {
                if (task in owner.queue && !task.active) persistStopped(owner, task)
            }
        }
    }

    private suspend fun persistStopped(owner: Viewer, task: Task) {
        val stopped = task.ticket()
        withContext(Dispatchers.IO) { saveStoppedTicket(owner.directory, stopped) }
    }

    private fun pauseUnrestored(owner: Viewer) {
        owner.pauseOnRestore = true
        // Join the directory lock's waiters before a return or a replacement queue can scan it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                owner.updates.withLock {
                    withContext(Dispatchers.IO) {
                        val tickets = try { DesktopDownloadTickets.read(owner.directory) }
                        catch (_: SecurityException) { emptyList() }
                        for (ticket in tickets) {
                            val state = ticket.pendingState ?: continue
                            if (state.queueState.isActive || state == DownloadTaskState.Interrupted) {
                                saveStoppedTicket(owner.directory, ticket.copy(pendingState = DownloadTaskState.Paused))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun saveStoppedTicket(directory: File, stopped: DesktopDownloadTicket) {
        try {
            if (Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) && directory.canSavePending(stopped)) {
                DesktopDownloadTickets.save(directory, stopped)
            }
        } catch (failure: IOException) {
            reportCheckpointFailure(failure)
        } catch (failure: SecurityException) {
            reportCheckpointFailure(failure)
        } catch (failure: IllegalStateException) {
            reportCheckpointFailure(failure)
        } catch (failure: IllegalArgumentException) {
            reportCheckpointFailure(failure)
        }
    }

    private fun reportCheckpointFailure(failure: Exception) {
        // Keep the transfer outcome and avoid exposing paths or ticket data in exception messages.
        System.getLogger(DesktopDownloads::class.java.name).log(
            System.Logger.Level.WARNING, "Could not save stopped download (${failure.javaClass.simpleName})",
        )
    }

    private suspend fun updateSavedBytes(owner: Viewer, task: Task) {
        if (task !in owner.queue) return
        val (complete, saved) = owner.updates.withLock {
            if (task !in owner.queue) return
            withContext(Dispatchers.IO) { owner.directory.savedBytes(task) }
        }
        if (task !in owner.queue) return
        task.savedProgress(saved)
        if (complete) task.stop(DownloadTaskState.Completed)
        if (owner.retireTask(task)) refresh()
    }

    private data class SavedBytes(val complete: Boolean, val partial: Pair<Long, Long>? = null)

    private fun File.savedBytes(task: Task): SavedBytes {
        if (!Files.isDirectory(toPath(), NOFOLLOW_LINKS)) return SavedBytes(complete = false)
        val ticket = task.ticket()
        if (hasRecording(ticket)) {
            recordCompletion(ticket)
            return SavedBytes(complete = true)
        }
        return SavedBytes(complete = false, partial = desktopMp4PartialProgress(task.video, this, task.storageQuality))
    }

    fun cancel(task: Task) {
        val owner = viewer
        if (!owner.queue.remove(task)) return
        task.stop(DownloadTaskState.Cancelled, commit = false)
        task.job.cancel()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Reserve cleanup ahead of any replacement for the same file, even during shutdown.
            withContext(NonCancellable) {
                owner.updates.withLock { finishCancellation(owner, task) }
            }
            if (owner === viewer && isActive) refresh()
        }
    }

    private suspend fun finishCancellation(owner: Viewer, task: Task) {
        task.job.join()
        try {
            val accepted = withContext(Dispatchers.IO) { owner.directory.cancelCheckpoint(task) }
            task.stop(accepted)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (owner.queue.any { it.name == task.name }) return
            task.stop(DownloadTaskState.Failed)
            owner.queue.add(task)
            persistStopped(owner, task)
        }
    }

    private fun File.cancelCheckpoint(task: Task): DownloadTaskState {
        if (!Files.isDirectory(toPath(), NOFOLLOW_LINKS)) return DownloadTaskState.Cancelled
        val ticket = task.ticket()
        if (!DesktopDownloadTickets.canUseCheckpoint(this, ticket)) return DownloadTaskState.Cancelled
        discardDesktopMp4Partial(task.video, this, task.storageQuality)
        // The writer may have published the file before cancellation reached it.
        if (resolve(task.name).isRecording()) {
            recordCompletion(ticket)
            return DownloadTaskState.Completed
        }
        DesktopDownloadTickets.record(this, ticket, DownloadTaskState.Cancelled)
        try {
            DesktopDownloadTickets.remove(this, task.video, task.storageQuality)
        } catch (failure: IOException) {
            if (ticket.member == null) throw failure
            // The plan now owns the cancellation even if Windows still holds the label open.
            reportCheckpointFailure(failure)
        }
        return DownloadTaskState.Cancelled
    }

    fun retry(task: Task) {
        if (task.queueState.canResume && task in viewer.queue) {
            val replacement = Task(
                task.video, task.title, task.createdAt, task.quality, batch = task.batch,
                legacyName = task.legacyName, sourceKey = task.sourceKey, fixedFile = task.fixedFile,
            )
            enqueue(replacement, resolve = true)
        }
    }

    fun owns(saved: Recording): Boolean = saved in recordings.orEmpty()

    // A dialog can outlive a directory refresh or a viewer change. Resolve only snapshot records,
    // never a filesystem path supplied by a UI callback.
    fun deleteSaved(title: OfflineTitle, videoId: Long?, playbackUrl: String? = null, onFailure: () -> Unit) {
        if (title !in savedTitles) return
        val owner = viewer
        val id = title.anime.id
        val selected = selectedRecordings(id, videoId, playbackUrl)
        if (selected.isEmpty()) return
        val selectedName = if (videoId == null) null else selected.single().file.name
        cancelMatchingTasks(owner, id, selectedName)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val deleted = owner.updates.withLock {
                if (owner !== viewer || title !in savedTitles) return@launch
                withContext(Dispatchers.IO) { owner.directory.deleteRecordings(selected) }
            }
            if (owner === viewer) {
                if (!deleted) onFailure()
                refresh()
            }
        }
    }

    private fun selectedRecordings(animeId: Long, videoId: Long?, playbackUrl: String?): List<Recording> {
        val selected = recordings.orEmpty().filter { saved ->
            val video = saved.ticket?.video
            video?.animeId == animeId && (videoId == null || video.id == videoId) &&
                (playbackUrl == null || saved.offlineVideo()?.localPlaybackUrl == playbackUrl)
        }
        // A single episode can have several qualities. Never guess which copy to delete.
        if (videoId != null && selected.size != 1) return emptyList()
        return selected
    }

    private fun cancelMatchingTasks(owner: Viewer, animeId: Long, name: String?) {
        owner.queue.filter { task ->
            task.video.animeId == animeId && (name == null || task.name == name)
        }.forEach(::cancel)
    }

    private fun File.deleteRecordings(selected: List<Recording>): Boolean {
        var ok = true
        for (saved in selected) {
            try {
                if (saved.file.parentFile != this || saved.checkedRecordingPath() == null) {
                    ok = false
                    continue
                }
                Files.delete(saved.file.toPath())
                val ticket = checkNotNull(saved.ticket)
                DesktopDownloadTickets.remove(this, ticket.video, ticket.storageQuality)
            } catch (_: IOException) {
                ok = false
            } catch (_: SecurityException) {
                ok = false
            }
        }
        return ok
    }

    private data class Pending(
        val ticket: DesktopDownloadTicket,
        val saved: Pair<Long, Long>?,
        val results: DownloadPlanResults,
    )

    private data class Scan(val files: List<Recording>, val interrupted: List<Pending>, val complete: Boolean = true)

    fun refresh() = refresh {}

    fun refresh(onScanned: () -> Unit) {
        scan?.cancel()
        val owner = viewer
        // Only the owner thread reads touched. An incomplete scan may be retried
        // while restored transfers are already writing new checkpoints.
        val alreadyHandled = if (owner.restored) null else owner.touched.toSet()
        scan = scope.launch {
            val result = owner.updates.withLock {
                withContext(Dispatchers.IO) {
                    try { scanDirectory(owner.directory, alreadyHandled) }
                    catch (_: IOException) { null }
                    catch (_: SecurityException) { null }
                }
            }
            if (!isActive || owner !== viewer) return@launch
            // Publication happens on IO. An earlier refresh can observe the MP4 before
            // the queue has finished committing its label and retiring the task.
            val transferring = owner.queue.filter { it.active }.mapTo(hashSetOf()) { it.name }
            recordings = result?.files?.filterNot { it.file.name in transferring }
            if (alreadyHandled != null && result != null) restoreQueue(owner, result)
            onScanned()
        }
    }

    private fun restoreQueue(owner: Viewer, result: Scan) {
        val restored = result.interrupted.mapNotNull { owner.restoreTask(it) }
        owner.queue.addAll(restored)
        if (result.complete) {
            owner.touched.clear()
            owner.restoringPlans.clear()
            owner.restored = true
        }
        // Tickets that were unreadable during a viewer change still need a manual resume.
        if (owner.pauseOnRestore) {
            restored.forEach { pause(owner, it, DownloadPauseReason.ViewerChange) }
        } else if (resolveVideos != null) {
            restored.filter { it.autoResume }.forEach(::retry)
        }
    }

    private fun Viewer.restoreTask(pending: Pending): Task? {
        val ticket = pending.ticket
        // Retry unreadable tickets on refresh without resurrecting cancelled tasks.
        if (!touched.add(ticket.mediaName)) return null
        val entry = ticket.member?.let { member ->
            val key = ticket.video.animeId to member.planId
            val progress = restoringPlans.getOrPut(key) {
                DownloadPlanProgress.restore(member, pending.results)
            }
            progress.restoreEntry(member) ?: return null
        }
        return Task(
            ticket.video, ticket.title, ticket.createdAt, ticket.quality,
            batch = entry, legacyName = ticket.legacyName, sourceKey = ticket.sourceKey,
            fixedFile = ticket.fixedFile,
        ).apply {
            restore(if (ticket.canResume) ticket.pendingState else DownloadTaskState.Failed, pending.saved)
            job = Job().apply { complete() }
        }
    }

    private fun CoroutineScope.scanDirectory(directory: File, alreadyHandled: Set<String>?): Scan? {
        val path = directory.toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) return Scan(emptyList(), emptyList())
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return null
        val entries = directory.listFiles() ?: return null
        var complete = true
        ensureActive()
        val tickets = DesktopDownloadTickets.read(directory, entries, beforeRead = { ensureActive() }) {
            complete = false
        }.associateBy { it.mediaName }
        ensureActive()
        if (complete) DesktopDownloadTickets.pruneClosedPlans(directory, entries, tickets.values)
        val files = entries.mapNotNull {
            ensureActive()
            it.recording(tickets[it.name])
        }.sortedByDescending { it.modified }
        val interrupted = if (alreadyHandled == null) emptyList() else {
            interruptedTasks(directory, tickets.values, files, alreadyHandled, entries) { complete = false }
        }
        return Scan(files, interrupted, complete)
    }

    private fun File.recording(ticket: DesktopDownloadTicket?): Recording? {
        if (!desktopRecordingName.matches(name)) return null
        // Take size, type and timestamp from the same directory entry, without following a replacement link.
        val attributes = try {
            Files.readAttributes(toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: IOException) {
            return null
        }
        if (!attributes.isRegularFile || !isCompletedVideoSize(attributes.size())) return null
        return Recording(this, attributes.size(), attributes.lastModifiedTime().toMillis(), ticket)
    }

    private fun publishedSlots(files: List<Recording>): Map<Pair<Long, String>, Set<DownloadPlanSlot>> {
        // Publication can precede a metadata write. Index the published slots once per scan.
        val published = mutableMapOf<Pair<Long, String>, MutableSet<DownloadPlanSlot>>()
        for (file in files) {
            val ticket = file.ticket ?: continue
            val member = ticket.member ?: continue
            published.getOrPut(ticket.video.animeId to member.planId) { mutableSetOf() }.add(member.slot)
        }
        return published
    }

    private fun CoroutineScope.interruptedTasks(
        directory: File,
        tickets: Collection<DesktopDownloadTicket>,
        files: List<Recording>,
        alreadyHandled: Set<String>,
        entries: Array<File>,
        onIncomplete: () -> Unit,
    ): List<Pending> {
        val interrupted = tickets.filter {
            ensureActive()
            // A transfer can publish its file after the initial directory listing.
            !it.complete && it.mediaName !in alreadyHandled && !directory.resolve(it.mediaName).isRecording()
        }
        if (interrupted.isEmpty()) return emptyList()
        val checkpoints = desktopCheckpointTargets(entries)
        val published = publishedSlots(files)
        // A failed read belongs to the whole plan. Retry it on refresh, but keep
        // independent downloads available and never turn a cancellation into a retry.
        val results = mutableMapOf<Pair<Long, String>, DownloadPlanResults?>()
        return interrupted.mapNotNull { ticket ->
            ensureActive()
            val previous = ticket.member?.let { member ->
                val key = ticket.video.animeId to member.planId
                if (key !in results) {
                    results[key] = try {
                        directory.recoverPlan(key.first, member, published[key].orEmpty())
                    } catch (_: IOException) {
                        onIncomplete()
                        null
                    }
                }
                results[key] ?: return@mapNotNull null
            } ?: DownloadPlanResults()
            // Keep the ticket for restore bookkeeping, but a released slot cannot resume.
            val released = ticket.member?.slot?.let { it in previous } == true
            val partial = if (released || ticket.mediaName !in checkpoints) null
                else desktopMp4PartialProgress(ticket.video, directory, ticket.storageQuality)
            Pending(ticket, partial, previous)
        }
    }

    private fun File.recoverPlan(animeId: Long, member: DownloadPlanMember, published: Set<DownloadPlanSlot>): DownloadPlanResults {
        val saved = DesktopDownloadTickets.results(this, animeId, member)
        if (published.isEmpty()) return saved
        val added = published.filterNot { it in saved }
        val recovered = saved.copy(completed = saved.completed + added)
        return recovered.takeIf { it.size <= member.total - member.unavailable } ?: saved
    }

    private fun File.recordCompletion(ticket: DesktopDownloadTicket) {
        try {
            DesktopDownloadTickets.record(this, ticket, DownloadTaskState.Completed)
        } catch (_: IOException) {
            // The recording and its label can also recover this result on the next scan.
        }
    }

    private fun File.hasRecording(ticket: DesktopDownloadTicket): Boolean {
        fun matches(name: String): Boolean {
            if (!resolve(name).isRecording()) return false
            // A legacy MP4 may have been written for any quality. Never infer its height
            // from the new request or relabel an unverified recording as that request.
            return try {
                val saved = DesktopDownloadTickets.ticketFor(this, name)
                    ?: return ticket.quality == PreferredQuality.Auto
                saved.sameMediaAs(ticket)
            } catch (_: IOException) {
                false
            }
        }
        return matches(ticket.mediaName) || ticket.storageQuality.height != null && matches(desktopMp4FileName(ticket.video))
    }

    private fun File.isRecording(): Boolean = recording(ticket = null) != null
}
