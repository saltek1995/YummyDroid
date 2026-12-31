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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import me.yummydroid.app.DownloadPlanResults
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
        val updates = DesktopDownloadTickets.updatesFor(directory)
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

    private fun enqueue(task: Task, resolve: Boolean): Boolean {
        if (!scope.isActive) return false
        val owner = viewer
        // A reused video ID does not authorize replacing another task's checkpoint.
        if (owner.queue.any {
                it.video.animeId == task.video.animeId && it.video.id == task.video.id &&
                    (it.identity != task.identity || it.name != task.name)
            }
        ) return false
        when (val admission = owner.queue.admitDownload(task.identity, resumeStopped = resolve || task.batch == null)) {
            DownloadAdmission.New -> Unit
            is DownloadAdmission.Keep -> return false
            is DownloadAdmission.Resume -> {
                if (admission.existing.identity != task.identity) return false
                task.batch?.record(DownloadTaskState.Queued)
                owner.queue.remove(admission.existing)
                owner.queue.removeAll(admission.redundant)
            }
        }
        owner.queue.add(task)
        if (!owner.restored) owner.touched.add(task.name)
        val ticket = task.ticket()
        val prepared = scope.async(start = CoroutineStart.UNDISPATCHED) {
            owner.updates.withLock {
                withContext(Dispatchers.IO) {
                    try {
                        val directory = Files.createDirectories(owner.directory.toPath())
                        check(Files.isDirectory(directory, NOFOLLOW_LINKS))
                        if (owner.directory.hasRecording(ticket)) {
                            owner.directory.recordCompletion(ticket)
                            true
                        } else {
                            check(!owner.directory.resolve(ticket.mediaName).isRecording())
                            check(ticket.canResume && DesktopDownloadTickets.canUseCheckpoint(owner.directory, ticket))
                            DesktopDownloadTickets.save(owner.directory, ticket)
                            false
                        }
                    } catch (_: Exception) { null }
                }
            }
        }
        task.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var transferred: File? = null
            try {
                val sources = DownloadRetrySources(
                    listOf(task.video), task.video, task.quality, DownloadSourcePolicy.Mp4ProviderResolver,
                    refreshOnStart = resolve, requestedSourceKey = task.sourceKey,
                ) {
                    val fetch = resolveVideos ?: throw IOException("Не удалось обновить список серий")
                    fetch(owner.id, task.video)
                }
                fun stopped() = owner !== viewer || !task.active
                val outcome = owner.limits.execute(
                    output = task.name,
                    shouldStop = ::stopped,
                    onStatus = { if (!stopped()) task.updateExecutionStatus(it) },
                ) { attempt ->
                    if (prepared.await() ?: throw IOException("Не удалось сохранить задание")) return@execute Result.success(Unit)
                    val (candidate, choices) = sources.forAttempt(attempt, ::stopped)
                        ?: throw IOException("Серия недоступна")
                    // Legacy Auto tickets have no selected rendition. Only a fixed MP4 can be resumed safely.
                    if (task.quality.height == null && candidate.hasTicketQualityChoice()) {
                        throw IOException("Не удалось определить сохранённое качество.")
                    }
                    val playbacks = resolveDownloadPlaybacks(
                        candidate, choices, task.quality, waitingFor = cooldowns::waitingFor,
                        resolve = ::resolveCandidate,
                    )
                    val savedFile = transferDownloadPlaybacks(
                        playbacks, isCancelled = { viewer !== owner || !task.active },
                        waitingFor = { cooldowns.waitingFor(choices) },
                    ) { playback ->
                        ensureActive()
                        if (viewer !== owner) throw CancellationException("Viewer changed")
                        check(playback.video.matchesDownloadSource(task.video, task.sourceKey))
                        if (task.quality.height == null && (playback.stream.isHlsStream() || playback.stream.isDashStream())) {
                            throw IOException("Не удалось определить сохранённое качество.")
                        }
                        cooldowns.withDownloadSource(playback.video) {
                            transfer(playback, owner.directory, task.quality, owner.limits.bandwidthLimiter) { bytes, total ->
                                if (isActive) task.report(bytes, total)
                            }
                        }
                    }
                    ensureActive()
                    owner.updates.withLock {
                        withContext(Dispatchers.IO) {
                            check(savedFile == owner.directory.resolve(task.name) && savedFile.isRecording()) {
                                "Загрузка не создала файл выбранного качества."
                            }
                            // A label failure must not downgrade an already published recording.
                            try { DesktopDownloadTickets.save(owner.directory, task.ticket().copy(complete = true, pendingState = null)) }
                            catch (_: IOException) { }
                            owner.directory.recordCompletion(task.ticket())
                        }
                    }
                    transferred = savedFile
                    Result.success(Unit)
                }
                if (outcome != null) {
                    outcome.result.getOrThrow()
                    if (task.active) task.stop(DownloadTaskState.Completed)
                }
            } catch (cancelled: CancellationException) {
                if (task.active) task.stop(DownloadTaskState.Interrupted)
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                task.stop(DownloadTaskState.Failed, failure)
                checkpointStop(owner, task)
                updateSavedBytes(owner, task)
            } finally {
                if (task.released && owner.queue.remove(task) && owner === viewer && scope.isActive) refresh()
            }
            // Export never occupies a network slot or changes the outcome of a completed download.
            val file = transferred ?: return@launch
            val completed = onCompleted ?: return@launch
            val recording = withContext(Dispatchers.IO) {
                Recording(file, file.length(), file.lastModified(), task.ticket().copy(complete = true, pendingState = null))
            }
            if (!task.switched && owner === viewer) completed(owner.id, recording)
        }
        return true
    }

    fun pause(task: Task) {
        if (task in viewer.queue) pause(viewer, task, DownloadPauseReason.User)
    }

    private fun pause(owner: Viewer, task: Task, reason: DownloadPauseReason) {
        if (!task.shouldPause(reason)) return
        task.stop(DownloadTaskState.Paused)
        task.job.cancel()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { checkpointStop(owner, task) }
            task.job.join()
            updateSavedBytes(owner, task)
        }
    }

    private suspend fun checkpointStop(owner: Viewer, task: Task) {
        owner.updates.withLock {
            if (task !in owner.queue || task.active) return
            val stopped = task.ticket()
            withContext(Dispatchers.IO) { saveStoppedTicket(owner.directory, stopped) }
        }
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
            if (Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) &&
                !directory.resolve(stopped.mediaName).isRecording() && stopped.canResume &&
                DesktopDownloadTickets.canUseCheckpoint(directory, stopped)
            ) DesktopDownloadTickets.save(directory, stopped)
        } catch (_: IOException) {
            // A read-only directory must not turn a failed transfer into success.
        } catch (_: SecurityException) {
        } catch (_: IllegalStateException) {
            // Refuse to replace an unexpected directory or link.
        } catch (_: IllegalArgumentException) {
            // The original failure may have been invalid ticket metadata.
        }
    }

    private suspend fun updateSavedBytes(owner: Viewer, task: Task) {
        if (task !in owner.queue) return
        val (complete, saved) = owner.updates.withLock {
            if (task !in owner.queue) return
            withContext(Dispatchers.IO) {
                if (!Files.isDirectory(owner.directory.toPath(), NOFOLLOW_LINKS)) return@withContext false to null
                val ticket = task.ticket()
                val published = owner.directory.hasRecording(ticket)
                if (published) owner.directory.recordCompletion(ticket)
                published to desktopMp4PartialProgress(task.video, owner.directory, task.storageQuality)
            }
        }
        if (task !in owner.queue) return
        task.savedProgress(saved)
        if (complete) task.stop(DownloadTaskState.Completed)
        if (task.released && owner.queue.remove(task) && owner === viewer) refresh()
    }

    fun cancel(task: Task) {
        val owner = viewer
        if (!owner.queue.remove(task)) return
        task.stop(DownloadTaskState.Cancelled, commit = false)
        task.job.cancel()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            owner.updates.withLock {
                task.job.join()
                try {
                    val accepted = withContext(Dispatchers.IO) {
                        if (Files.isDirectory(owner.directory.toPath(), NOFOLLOW_LINKS)) {
                            val ticket = task.ticket()
                            if (!DesktopDownloadTickets.canUseCheckpoint(owner.directory, ticket)) {
                                return@withContext DownloadTaskState.Cancelled
                            }
                            discardDesktopMp4Partial(task.video, owner.directory, task.storageQuality)
                            if (owner.directory.resolve(task.name).isRecording()) {
                                owner.directory.recordCompletion(ticket)
                                return@withContext DownloadTaskState.Completed
                            }
                            DesktopDownloadTickets.remove(owner.directory, task.video, task.storageQuality)
                            DesktopDownloadTickets.record(owner.directory, ticket, DownloadTaskState.Cancelled)
                        }
                        DownloadTaskState.Cancelled
                    }
                    task.stop(accepted)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (owner.queue.none { it.name == task.name }) {
                        task.stop(DownloadTaskState.Failed)
                        owner.queue.add(task)
                    }
                }
            }
            if (owner === viewer) refresh()
        }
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
        val selected = recordings.orEmpty().filter { saved ->
            val video = saved.ticket?.video
            video?.animeId == id && (videoId == null || video.id == videoId) &&
                (playbackUrl == null || saved.offlineVideo()?.localPlaybackUrl == playbackUrl)
        }
        if (selected.isEmpty() || videoId != null && selected.size != 1) return
        owner.queue.filter { task ->
            task.video.animeId == id && (videoId == null || task.name == selected.single().file.name)
        }.forEach(::cancel)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val deleted = owner.updates.withLock {
                if (owner !== viewer || title !in savedTitles) return@launch
                withContext(Dispatchers.IO) {
                    var ok = true
                    for (saved in selected) {
                        try {
                            if (saved.file.parentFile != owner.directory || saved.checkedRecordingPath() == null) {
                                ok = false
                                continue
                            }
                            Files.delete(saved.file.toPath())
                            val ticket = checkNotNull(saved.ticket)
                            DesktopDownloadTickets.remove(owner.directory, ticket.video, ticket.storageQuality)
                        } catch (_: IOException) {
                            ok = false
                        } catch (_: SecurityException) {
                            ok = false
                        }
                    }
                    ok
                }
            }
            if (owner === viewer) {
                if (!deleted) onFailure()
                refresh()
            }
        }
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
        val restore = !owner.restored
        scan = scope.launch {
            val result = owner.updates.withLock {
                withContext(Dispatchers.IO) {
                    try { scanDirectory(owner.directory, restore) }
                    catch (_: IOException) { null }
                    catch (_: SecurityException) { null }
                }
            }
            if (!isActive || owner !== viewer) return@launch
            // Publication happens on IO. An earlier refresh can observe the MP4 before
            // the queue has finished committing its label and retiring the task.
            val transferring = owner.queue.filter { it.active }.mapTo(hashSetOf()) { it.name }
            recordings = result?.files?.filterNot { it.file.name in transferring }
            if (restore && result != null) {
                // Retry unreadable tickets on refresh without resurrecting cancelled tasks.
                val restored = result.interrupted.mapNotNull { pending ->
                    val ticket = pending.ticket
                    if (!owner.touched.add(ticket.mediaName)) return@mapNotNull null
                    val entry = ticket.member?.let { member ->
                        val key = ticket.video.animeId to member.planId
                        val progress = owner.restoringPlans.getOrPut(key) {
                            DownloadPlanProgress.restore(member, pending.results)
                        }
                        progress.restoreEntry(member) ?: return@mapNotNull null
                    }
                    Task(
                        ticket.video, ticket.title, ticket.createdAt, ticket.quality,
                        batch = entry, legacyName = ticket.legacyName, sourceKey = ticket.sourceKey,
                        fixedFile = ticket.fixedFile,
                    ).apply {
                        restore(if (ticket.canResume) ticket.pendingState else DownloadTaskState.Failed, pending.saved)
                        job = Job().apply { complete() }
                    }
                }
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
            onScanned()
        }
    }

    private fun scanDirectory(directory: File, restore: Boolean): Scan? {
        val path = directory.toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) return Scan(emptyList(), emptyList())
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return null
        val entries = directory.listFiles() ?: return null
        var complete = true
        val tickets = DesktopDownloadTickets.read(directory) { complete = false }.associateBy { it.mediaName }
        val files = entries.filter { it.isRecording() }
            .map { Recording(it, it.length(), it.lastModified(), tickets[it.name]) }
            .sortedByDescending { it.modified }
        val results = mutableMapOf<Pair<Long, String>, DownloadPlanResults>()
        val interrupted = if (restore) tickets.values.filter { !it.complete && !directory.resolve(it.mediaName).isRecording() }
            .map { ticket ->
                val previous = ticket.member?.let { member ->
                    val animeId = ticket.video.animeId
                    results.getOrPut(animeId to member.planId) {
                        // The file may have been published just before an interrupted metadata write.
                        val saved = DesktopDownloadTickets.results(directory, animeId, member)
                        val published = files.mapNotNullTo(mutableSetOf()) { file ->
                            file.ticket?.takeIf { it.video.animeId == animeId && it.member?.planId == member.planId }
                                ?.member?.slot?.takeUnless { it in saved }
                        }
                        val recovered = saved.copy(completed = saved.completed + published)
                        recovered.takeIf { it.size <= member.total - member.unavailable } ?: saved
                    }
                } ?: DownloadPlanResults()
                Pending(ticket, desktopMp4PartialProgress(ticket.video, directory, ticket.storageQuality), previous)
            } else emptyList()
        return Scan(files, interrupted, complete)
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

    private fun File.isRecording(): Boolean = desktopRecordingName.matches(name) &&
        Files.isRegularFile(toPath(), NOFOLLOW_LINKS) && isCompletedVideoSize(length())
}
