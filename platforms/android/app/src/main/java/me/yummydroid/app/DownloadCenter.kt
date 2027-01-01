package me.yummydroid.app

import android.content.Context
import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.uiLanguage

// Each worker holds the controller it started with, even across a rapid A -> guest -> A switch.
internal class DownloadCenterController(
    val profileId: Long? = null,
    private val appContext: Context? = null,
    restored: List<DownloadTaskUi> = emptyList(),
    private val onPublish: (DownloadQueueSnapshot) -> Unit = {},
    private val onPlanCancellation: (DownloadTaskUi) -> Unit = {},
    private val persist: (List<DownloadTaskUi>, Boolean) -> Unit = { _, _ -> },
) : DownloadTaskQueue {
    private val stopRequests = DownloadStopRequests()
    @Volatile
    var retired = false
        private set

    private val mutableState = MutableStateFlow(DownloadQueueSnapshot(
        tasks = if (restored.isEmpty()) restored else restored.restoreInterruptedTasks(
            waitingForNetworkMessage = localizedText(R.string.ui_download_network_waiting_unmetered),
            waitingToResumeMessage = localizedText(R.string.ui_waiting_to_resume),
        ),
        profileId = profileId,
    ))
    val state = mutableState.asStateFlow()

    init {
        restored.maxOfOrNull { it.id }?.let { lastId -> nextId.updateAndGet { maxOf(it, lastId) } }
    }

    @Synchronized
    fun retire() {
        val snapshot = mutableState.value
        val pauseIds = snapshot.tasks.filter { it.shouldPause(DownloadPauseReason.ViewerChange) }
            .mapTo(mutableSetOf()) { it.id }
        if (pauseIds.isNotEmpty()) {
            publishAndPersist(snapshot.copy(tasks = snapshot.tasks.updateTaskStates(
                pauseIds, DownloadTaskState.Paused, localizedText(R.string.ui_paused),
            )))
        }
        retired = true
    }

    @Synchronized
    override fun addTask(request: DownloadTaskRequest): Long {
        if (retired) throw CancellationException("Download account changed")
        val existing = request.existingTaskId?.let(::task)
        if (existing != null && request.matchesExisting(existing)) {
            updateTask(existing.id, request.metadataUpdate())
            return existing.id
        }
        val admission = state.value.tasks.admitDownload(request.identity, resumeStopped = request.episodeKey.isNotBlank())
        when (admission) {
            DownloadAdmission.New -> Unit
            is DownloadAdmission.Keep -> return admission.existing.id
            is DownloadAdmission.Resume -> {
                reusePlanEpisode(admission, request)
                return admission.existing.id
            }
        }

        val task = request.createTask(nextId.incrementAndGet())
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = listOf(task) + snapshot.tasks)
        }
        return task.id
    }

    private fun DownloadTaskRequest.matchesExisting(existing: DownloadTaskUi): Boolean {
        val sameSummary = existing.isBatchSummary && isBatchSummary &&
            existing.animeId == animeId && existing.planId == planId
        return sameSummary || identity.matches(existing.identity)
    }

    private fun reusePlanEpisode(admission: DownloadAdmission.Resume<DownloadTaskUi>, request: DownloadTaskRequest) {
        val id = admission.existing.id
        val redundantIds = admission.redundant.mapTo(mutableSetOf()) { it.id }
        stopRequests.clear(id)
        redundantIds.forEach(stopRequests::clear)
        val update = request.metadataUpdate().copy(
            state = DownloadTaskState.Queued,
            message = localizedText(R.string.ui_queued),
            bytesPerSecond = 0L,
            waitingForUnmetered = false,
        )
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = snapshot.tasks.filterNot { it.id in redundantIds }.map { task ->
                if (task.id == id) task.applyUpdate(update) else task
            })
        }
    }

    override fun updateTask(id: Long, update: DownloadTaskUpdate) {
        updateTaskIfUnstopped(id, update)
    }

    @Synchronized
    fun updateTaskIfUnstopped(id: Long, update: DownloadTaskUpdate): Boolean {
        if (retired) return false
        var applied = false
        var progressOnly = false
        val snapshot = mutableState.value
        val tasks = snapshot.tasks.map { task ->
            if (task.id != id || stopRequests.isStopRequested(id)) return@map task
            applied = true
            val next = task.applyUpdate(update)
            if (next.copy(updatedAtMs = task.updatedAtMs) == task) return@map task
            progressOnly = task.state == DownloadTaskState.Running && next.copy(
                progress = task.progress, downloadedBytes = task.downloadedBytes,
                totalBytes = task.totalBytes, bytesPerSecond = task.bytesPerSecond,
                updatedAtMs = task.updatedAtMs,
            ) == task
            next
        }
        publishAndPersist(snapshot.copy(tasks = tasks), progressOnly)

        return applied
    }

    @Synchronized
    fun requestPause(id: Long, reason: DownloadPauseReason = DownloadPauseReason.User) {
        requestStop(
            targetIds = state.value.tasks.stopTargetIds(id, reason),
            request = DownloadStopRequest.Pause,
            targetState = DownloadTaskState.Paused,
            message = localizedText(R.string.ui_paused),
        )
    }

    @Synchronized
    fun requestCancel(id: Long) {
        if (retired || task(id)?.isUnfinished != true) return
        requestStop(
            targetIds = state.value.tasks.stopTargetIds(id),
            request = DownloadStopRequest.Cancel,
            targetState = DownloadTaskState.Cancelled,
            message = localizedText(R.string.ui_cancelled),
        )
        task(id)?.takeIf { it.planId.isNotBlank() }?.let(onPlanCancellation)
    }

    override fun isCancelRequested(id: Long): Boolean = !retired && stopRequests.isCancelRequested(id)

    override fun isPauseRequested(id: Long): Boolean = retired || stopRequests.isPauseRequested(id)

    override fun isStopRequested(id: Long): Boolean = retired || stopRequests.isStopRequested(id)

    override fun clearStopRequest(id: Long) {
        stopRequests.clear(id)
    }

    override fun task(id: Long): DownloadTaskUi? = state.value.tasks.firstOrNull { it.id == id }

    @Synchronized
    fun resumeTask(context: Context, id: Long) {
        if (retired) return
        val task = state.value.tasks.firstOrNull { it.id == id } ?: return
        if (!task.canResume) return
        clearStopRequest(id)
        updateTask(
            id,
            DownloadTaskUpdate(
                state = DownloadTaskState.Queued,
                progress = if (task.isBatchSummary) task.progress else 0f,
                downloadedBytes = 0L,
                totalBytes = -1L,
                bytesPerSecond = 0L,
                message = localizedText(R.string.ui_queued),
                waitingForUnmetered = false,
                attemptCount = 0,
            ),
        )
        try {
            DownloadServiceStarter.enqueueTask(context, state.value.tasks.first { it.id == id }, this)
        } catch (failure: Throwable) {
            updateAndPersist { snapshot ->
                snapshot.copy(tasks = snapshot.tasks.map { if (it.id == id) task else it })
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && failure is ForegroundServiceStartNotAllowedException) {
                AppLog.w("DownloadCenter", "Android deferred background resume until the next visible app session", failure)
                return
            }
            throw failure
        }
    }

    fun resumeWaitingForAllowedNetwork(context: Context, includeInterrupted: Boolean = false) {
        if (retired) return
        val settings = AppSettingsStorage(context).read()
        if (!includeInterrupted && !DownloadNetworkPolicy.canDownloadNow(context, settings)) return
        state.value.tasks
            .automaticResumeTargets(includeInterrupted)
            .forEach { resumeTask(context, it.id) }
    }

    fun clearFinished() {
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = snapshot.tasks.filter { it.isActive || it.isWaiting })
        }
    }

    @Synchronized
    override fun removeTask(id: Long) {
        stopRequests.clear(id)
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = snapshot.tasks.filterNot { it.id == id })
        }
    }

    fun moveTaskToTop(id: Long) {
        updateAndPersist { snapshot ->
            val task = snapshot.tasks.firstOrNull { it.id == id } ?: return@updateAndPersist snapshot
            snapshot.copy(tasks = listOf(task) + snapshot.tasks.filterNot { it.id == id })
        }
    }

    @Synchronized
    fun clearAll() {
        stopRequests.clearAll()
        updateAndPersist { DownloadQueueSnapshot(profileId = profileId) }
    }

    fun interruptActiveTasks() {
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = snapshot.tasks.restoreInterruptedTasks(
                waitingForNetworkMessage = localizedText(R.string.ui_download_network_waiting_unmetered),
                waitingToResumeMessage = localizedText(R.string.ui_download_system_interrupted),
            ))
        }
    }

    @Synchronized
    fun cancelTargets(target: DownloadRemoval, removedPlanIds: Set<String> = emptySet()) {
        val ids = state.value.tasks.filter { target.matches(it.animeId, it.videoId) || it.planId in removedPlanIds }
            .filterNot { it.state.releasesDownload }
            .mapTo(mutableSetOf()) { it.id }
        stopRequests.request(ids, DownloadStopRequest.Cancel)
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = snapshot.tasks.updateTaskStates(ids, DownloadTaskState.Cancelled, localizedText(R.string.ui_cancelled)))
        }
    }

    private fun requestStop(
        targetIds: Set<Long>,
        request: DownloadStopRequest,
        targetState: DownloadTaskState,
        message: String,
    ) {
        if (retired || targetIds.isEmpty()) return
        stopRequests.request(targetIds, request)
        updateAndPersist { snapshot ->
            snapshot.copy(tasks = snapshot.tasks.updateTaskStates(targetIds, targetState, message))
        }
    }

    @Synchronized
    private fun updateAndPersist(
        transform: (DownloadQueueSnapshot) -> DownloadQueueSnapshot,
    ) {
        publishAndPersist(transform(mutableState.value))
    }

    private fun publishAndPersist(transformed: DownloadQueueSnapshot, progressOnly: Boolean = false) {
        if (retired || transformed == mutableState.value) return
        val next = transformed.copy(tasks = transformed.tasks.cappedDownloadTasks())
        mutableState.value = next
        persist(next.tasks, progressOnly)
        onPublish(next)
    }

    private fun localizedText(resId: Int): String {
        val context = appContext ?: return ""
        val language = AppSettingsStorage(context).read().uiLanguage
        return context.localizedString(resId, language)
    }

    private companion object {
        // A delayed UI action for one profile must not address a new profile's first row.
        val nextId = AtomicLong(System.currentTimeMillis())
    }
}

// DownloadCenterFacade
object DownloadCenter {
    private val mutableState = MutableStateFlow(DownloadQueueSnapshot())
    val state = mutableState.asStateFlow()
    private val networkObserver = DownloadNetworkObserver()
    private val persistenceByProfile = mutableMapOf<Long?, DownloadQueuePersistence>()
    private var initialized = false
    @Volatile
    internal var controller = DownloadCenterController(onPublish = { mutableState.value = it })
        private set

    internal fun cancelTargets(target: DownloadRemoval, removedPlanIds: Set<String> = emptySet()) = controller.cancelTargets(target, removedPlanIds)

    // Include a former viewer's pending checkpoint until it reaches SharedPreferences.
    @Synchronized
    internal fun tasksAwaitingPersistence(): List<DownloadTaskUi> =
        persistenceByProfile.values.flatMap { it.pendingSnapshot().orEmpty() }

    @Synchronized
    fun initialize(context: Context) {
        if (!initialized) switchAccount(context, AuthStorage(context).readProfile()?.id)
    }

    @Synchronized
    internal fun switchAccount(context: Context, profileId: Long?): DownloadQueueSnapshot {
        val owner = profileId?.takeIf { it > 0L }
        if (initialized) {
            if (owner == controller.profileId) return controller.state.value
            controller.retire()
            DownloadService.commands.cancelForAccountChange()
        }
        val safeContext = context.applicationContext
        val storage = DownloadQueueStorage(safeContext, owner)
        val plans = DownloadPlanStorage(safeContext, owner)
        val persistence = persistenceByProfile.getOrPut(owner) { DownloadQueuePersistence(write = storage::write) }
        controller = DownloadCenterController(
            profileId = owner,
            appContext = safeContext,
            restored = persistence.pendingSnapshot() ?: storage.read(),
            onPublish = { mutableState.value = it },
            persist = persistence::submit,
            onPlanCancellation = { task -> persistence.persistCancellation(plans, task) },
        )
        initialized = true
        mutableState.value = controller.state.value
        networkObserver.register(safeContext) { resumeWaitingForAllowedNetwork(safeContext) }
        return mutableState.value
    }

    fun addTask(
        animeId: Long,
        videoId: Long?,
        title: String,
        episodeTitle: String,
        qualityTitle: String = PreferredQuality.Auto.title,
        groupKey: String = "",
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        planId: String = "",
        batchKey: String = "",
        batchTotal: Int = 0,
        batchCompleted: Int = 0,
        isBatchSummary: Boolean = false,
        existingTaskId: Long? = null,
    ): Long {
        return controller.addTask(
            DownloadTaskRequest(
                animeId = animeId,
                videoId = videoId,
                title = title,
                episodeTitle = episodeTitle,
                qualityTitle = qualityTitle,
                groupKey = groupKey,
                preferredQualityName = preferredQuality.name,
                planId = planId,
                batchKey = batchKey,
                batchTotal = batchTotal,
                batchCompleted = batchCompleted,
                isBatchSummary = isBatchSummary,
                existingTaskId = existingTaskId,
            ),
        )
    }

    fun updateTask(
        id: Long,
        title: String? = null,
        episodeTitle: String? = null,
        qualityTitle: String? = null,
        groupKey: String? = null,
        preferredQualityName: String? = null,
        planId: String? = null,
        batchKey: String? = null,
        batchTotal: Int? = null,
        batchCompleted: Int? = null,
        isBatchSummary: Boolean? = null,
        progress: Float? = null,
        downloadedBytes: Long? = null,
        totalBytes: Long? = null,
        bytesPerSecond: Long? = null,
        state: DownloadTaskState? = null,
        message: String? = null,
        waitingForUnmetered: Boolean? = null,
        attemptCount: Int? = null,
    ) {
        controller.updateTask(
            id,
            DownloadTaskUpdate(
                title = title,
                episodeTitle = episodeTitle,
                qualityTitle = qualityTitle,
                groupKey = groupKey,
                preferredQualityName = preferredQualityName,
                planId = planId,
                batchKey = batchKey,
                batchTotal = batchTotal,
                batchCompleted = batchCompleted,
                isBatchSummary = isBatchSummary,
                progress = progress,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                bytesPerSecond = bytesPerSecond,
                state = state,
                message = message,
                waitingForUnmetered = waitingForUnmetered,
                attemptCount = attemptCount,
            ),
        )
    }

    fun requestPause(id: Long) {
        controller.requestPause(id)
    }

    fun requestCancel(id: Long) {
        controller.requestCancel(id)
    }

    fun isCancelRequested(id: Long): Boolean = controller.isCancelRequested(id)

    fun isPauseRequested(id: Long): Boolean = controller.isPauseRequested(id)

    fun isStopRequested(id: Long): Boolean = controller.isStopRequested(id)

    fun clearStopRequest(id: Long) {
        controller.clearStopRequest(id)
    }

    fun resumeTask(context: Context, id: Long) {
        initialize(context)
        controller.resumeTask(context, id)
    }

    fun resumeWaitingForAllowedNetwork(context: Context, includeInterrupted: Boolean = false) {
        initialize(context)
        controller.resumeWaitingForAllowedNetwork(context, includeInterrupted)
    }

    fun clearFinished() {
        controller.clearFinished()
    }

    fun removeTask(id: Long) {
        controller.removeTask(id)
    }

    fun moveTaskToTop(id: Long) {
        controller.moveTaskToTop(id)
    }

    fun clearHistory() {
        controller.clearFinished()
    }

    fun clearAll() {
        controller.clearAll()
    }

    internal fun interruptActiveTasks() = controller.interruptActiveTasks()
}
