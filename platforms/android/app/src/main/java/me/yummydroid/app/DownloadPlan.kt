package me.yummydroid.app

import android.content.Context
import android.content.Intent
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.MAX_DOWNLOAD_PARALLELISM
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.clearCacheChildren
import me.yummydroid.app.data.readJsonOrNull
import me.yummydroid.app.data.writeJson

internal class DownloadPlanIntentProcessor(
    private val planStorage: DownloadPlanStorage,
    private val queue: DownloadCenterController,
    private val repository: YummyAnimeRepository,
    private val taskRuntime: DownloadTaskRuntime,
    private val videoProcessor: DownloadVideoProcessor,
    private val taskController: DownloadIntentTaskController,
) {
    private fun resolvePlan(intent: Intent): DownloadPlan? {
        if (queue.retired) return null
        val plan = planStorage.reconcile(intent.getStringExtra(DOWNLOAD_EXTRA_PLAN_ID).orEmpty(), queue.state.value.tasks)
        if (queue.retired) return null
        if (plan != null && plan.animeId == intent.getLongExtra(DOWNLOAD_EXTRA_ANIME_ID, 0L)) return plan
        val id = intent.getLongExtra(DOWNLOAD_EXTRA_TASK_ID, 0L)
        if (id > 0L) queue.updateTask(id, DownloadTaskUpdate(
            state = DownloadTaskState.Failed,
            message = taskRuntime.text(R.string.ui_download_plan_failed),
        ))
        return null
    }

    suspend fun process(intent: Intent) {
        val plan = resolvePlan(intent) ?: return
        val summaryTaskId = addSummaryTask(plan, intent)
        if (plan.items.isEmpty() && plan.results.size > 0) {
            finishPlan(summaryTaskId, plan.id, plan.pendingProgress())
            return
        }
        if (!taskController.canStart(summaryTaskId)) return
        markPlanPreparing(summaryTaskId)
        runCatching {
            processStartedPlan(summaryTaskId, plan, resuming = intent.getLongExtra(DOWNLOAD_EXTRA_TASK_ID, 0L) > 0L)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            taskController.handleStartFailure(summaryTaskId, throwable, R.string.ui_download_plan_failed)
        }
    }

    private suspend fun processStartedPlan(
        summaryTaskId: Long,
        plan: DownloadPlan,
        resuming: Boolean,
    ) {
        val (details, videos) = if (resuming) {
            repository.refreshDownloadTitle(plan.animeId, queue.profileId)
        } else repository.getAnimeWithVideos(plan.animeId).value
        if (taskRuntime.handleTaskInterruption(summaryTaskId, null, true, true)) return
        require(details.id == plan.animeId) { taskRuntime.text(R.string.ui_download_plan_failed) }
        val occupied = queue.state.value.tasks.reservedDownloadIds(plan.animeId, videos, resumingPlanId = plan.id)
        val execution = plan.resolveExecution(videos, occupied)
        val progress = execution.start()
        if (progress.total == 0) {
            completeEmptyPlan(summaryTaskId, plan, details, progress.status.value)
            return
        }
        initializePlanProgress(summaryTaskId, details.title, progress.status.value)
        processPlanTargets(summaryTaskId, details, execution.targets, progress)
        finishPlan(summaryTaskId, plan.id, progress)
    }

    private fun addSummaryTask(plan: DownloadPlan, intent: Intent): Long {
        val existingTaskId = intent.getLongExtra(DOWNLOAD_EXTRA_TASK_ID, 0L).takeIf { it > 0L }
        return queue.addTask(DownloadTaskRequest(
            animeId = plan.animeId,
            videoId = null,
            title = plan.animeTitle.ifBlank { taskRuntime.text(R.string.ui_loading) },
            episodeTitle = taskRuntime.text(R.string.ui_download_plan),
            qualityTitle = plan.downloadTaskSubtitle(),
            preferredQualityName = plan.preferredQuality.name,
            planId = plan.id,
            batchKey = plan.id,
            batchTotal = plan.total,
            batchCompleted = plan.results.completed.size,
            isBatchSummary = true,
            existingTaskId = existingTaskId,
        ))
    }

    private fun markPlanPreparing(summaryTaskId: Long) {
        queue.updateTask(summaryTaskId, DownloadTaskUpdate(
            state = DownloadTaskState.Running,
            downloadedBytes = 0L,
            totalBytes = -1L,
            bytesPerSecond = 0L,
            message = taskRuntime.text(R.string.ui_preparing_download_plan),
            waitingForUnmetered = false,
        ))
        taskRuntime.notifyChanged()
    }

    private fun completeEmptyPlan(
        summaryTaskId: Long,
        plan: DownloadPlan,
        details: AnimeDetails,
        result: DownloadBatchStatus,
    ) {
        if (taskRuntime.handleTaskInterruption(summaryTaskId, null, true, true)) return
        val completed = queue.updateTaskIfUnstopped(summaryTaskId, DownloadTaskUpdate(
            title = details.title,
            episodeTitle = taskRuntime.text(R.string.ui_download_plan),
            progress = result.fraction,
            downloadedBytes = 0L,
            totalBytes = 0L,
            bytesPerSecond = 0L,
            state = result.state,
            message = taskRuntime.text(R.string.ui_all_selected_episodes_are_already_downloaded),
            waitingForUnmetered = false,
            batchTotal = 0,
            batchCompleted = 0,
        ))
        if (completed && result.state.releasesDownload) planStorage.delete(plan.id)
        taskRuntime.notifyChanged()
    }

    private fun initializePlanProgress(summaryTaskId: Long, title: String, status: DownloadBatchStatus) {
        queue.moveTaskToTop(summaryTaskId)
        queue.updateTask(summaryTaskId, DownloadTaskUpdate(
            title = title,
            episodeTitle = taskRuntime.text(R.string.ui_download_notification_progress, status.completed, status.total),
            progress = status.fraction,
            state = DownloadTaskState.Running,
            message = taskRuntime.text(R.string.ui_download_plan_loading),
            batchTotal = status.total,
            batchCompleted = status.completed,
        ))
        taskRuntime.notifyChanged()
    }

    private suspend fun processPlanTargets(
        summaryTaskId: Long,
        details: AnimeDetails,
        targets: List<ResolvedDownloadPlanItem>,
        progress: DownloadPlanProgress,
    ) {
        val nextIndex = AtomicInteger()
        coroutineScope {
            repeat(MAX_DOWNLOAD_PARALLELISM) {
                launch {
                    processPlanWorker(summaryTaskId, details, targets, progress, nextIndex)
                }
            }
        }
    }

    private suspend fun processPlanWorker(
        summaryTaskId: Long,
        details: AnimeDetails,
        targets: List<ResolvedDownloadPlanItem>,
        progress: DownloadPlanProgress,
        nextIndex: AtomicInteger,
    ) {
        while (true) {
            if (queue.isStopRequested(summaryTaskId)) return
            val index = nextIndex.getAndIncrement()
            if (index >= targets.size) return
            val target = targets[index]
            val entry = progress.entry(index)
            val taskId = queue.addTask(checkNotNull(entry.member).request(
                video = target.video,
                quality = target.quality,
                title = details.title,
                completed = entry.status.value.completed,
                episodeTitle = taskRuntime.episodeTitle(target.video),
                qualityTitle = target.video.downloadTaskSubtitle(target.quality.title, target.item.voiceTitle),
            ))
            videoProcessor.process(
                taskId = taskId,
                detailsTitle = details.title,
                details = details,
                video = target.video,
                preferredQuality = target.quality,
                parentTaskId = summaryTaskId,
            )
            if (updatePlanChildResult(taskId, summaryTaskId, entry)) return
        }
    }

    private fun updatePlanChildResult(
        taskId: Long,
        summaryTaskId: Long,
        entry: DownloadPlanProgress.Entry,
    ): Boolean {
        if (queue.retired) return true
        val state = queue.task(taskId)?.state ?: DownloadTaskState.Failed
        if (state.releasesDownload) {
            val member = checkNotNull(entry.member)
            planStorage.record(member.planId, member.slot, state)
            queue.removeTask(taskId)
        }
        updateCompletedPlanChild(summaryTaskId, entry.record(state))
        return state == DownloadTaskState.Paused
    }

    private fun updateCompletedPlanChild(summaryTaskId: Long, progress: DownloadBatchStatus) {
        val done = progress.completed
        queue.updateTask(summaryTaskId, DownloadTaskUpdate(
            episodeTitle = taskRuntime.text(R.string.ui_download_notification_progress, done, progress.total),
            progress = progress.fraction,
            message = taskRuntime.text(R.string.ui_download_notification_progress, done, progress.total),
            batchCompleted = done,
        ))
        taskRuntime.notifyChanged()
    }

    private fun finishPlan(summaryTaskId: Long, planId: String, progress: DownloadPlanProgress) {
        val interruption = taskRuntime.taskInterruption(summaryTaskId, null)
        val result = progress.finish(interruption)
        val done = result.completed
        val state = result.state
        val waiting = if (state == DownloadTaskState.Paused && interruption == null) {
            networkPausedChild(planId)
        } else null
        queue.updateTask(summaryTaskId, DownloadTaskUpdate(
            progress = result.fraction,
            bytesPerSecond = 0L,
            state = state,
            message = waiting?.message ?: taskRuntime.planResultMessage(result),
            waitingForUnmetered = waiting != null,
            batchCompleted = done,
        ))
        val appliedState = queue.task(summaryTaskId)?.state
        if (appliedState?.releasesDownload == true) planStorage.delete(planId)
        taskRuntime.notifyChanged()
    }

    private fun networkPausedChild(planId: String): DownloadTaskUi? {
        val paused = queue.state.value.tasks.filter {
            it.planId == planId && !it.isBatchSummary && it.state == DownloadTaskState.Paused
        }
        return paused.firstOrNull()?.takeIf { paused.all(DownloadTaskUi::waitingForUnmetered) }
    }
}

internal fun DownloadTaskRuntime.planResultMessage(result: DownloadBatchStatus): String = with(result) {
    when {
        state == DownloadTaskState.Paused -> text(R.string.ui_paused)
        cancelled > 0 && failed > 0 -> text(R.string.ui_download_plan_finished_with_cancellations_and_errors, completed, cancelled, failed)
        cancelled > 0 -> text(R.string.ui_download_plan_finished_with_cancellations, completed, cancelled)
        state == DownloadTaskState.Cancelled -> text(R.string.ui_cancelled)
        failed > 0 -> text(R.string.ui_download_plan_completed_with_errors, completed, total, failed)
        else -> text(R.string.ui_download_plan_completed, completed, total)
    }
}

// DownloadPlanModels
internal fun DownloadPlan.downloadTaskSubtitle(): String {
    val voices = items.map { it.voiceTitle }.filter(String::isNotBlank).distinct().joinToString(", ")
    val sources = items.map { it.groupKey.substringBefore('|').cleanVideoSourceLabel() }
        .filter(String::isNotBlank).distinct().joinToString(", ")
    return listOf(voices, sources, qualityTitle).filter(String::isNotBlank).joinToString(" \u2022 ")
}

// DownloadPlanStorage
class DownloadPlanStorage internal constructor(private val directory: File) {
    internal constructor(context: Context, profileId: Long?) :
        this(File(context.filesDir, "download_plans/${profileId.downloadOwnerKey}"))

    fun save(plan: DownloadPlan): String = synchronized(lock) {
        directory.mkdirs()
        planFile(plan.id).writeJson(plan)
        return plan.id
    }

    fun read(id: String): DownloadPlan? = synchronized(lock) {
        val safeId = id.takeIf { it.isNotBlank() } ?: return null
        return planFile(safeId).readJsonOrNull<DownloadPlan>()?.takeIf { it.id == safeId }
    }

    fun delete(id: String) = synchronized(lock) {
        if (id.isNotBlank()) planFile(id).delete()
        Unit
    }

    // A stopped child may be cancelled when no worker is running. An immediate
    // retry must also see that result before the asynchronous queue write drains.
    internal fun reconcile(planId: String, tasks: List<DownloadTaskUi>): DownloadPlan? = synchronized(lock) {
        val plan = read(planId) ?: return@synchronized null
        val next = plan.reconcile(tasks)
        if (next == null) delete(planId) else if (next !== plan) save(next)
        next
    }

    internal fun record(planId: String, slot: DownloadPlanSlot, accepted: DownloadTaskState): DownloadPlan? = synchronized(lock) {
        val plan = read(planId) ?: return@synchronized null
        // Keep even the empty checkpoint until the summary has committed.
        // A pause between the last child and that commit must remain resumable.
        val next = plan.record(slot, accepted)
        if (next !== plan) save(next)
        next
    }

    internal fun removeTargets(target: DownloadRemoval): Set<String> = synchronized(lock) {
        val files = directory.listFiles { _, name -> name.endsWith(".json") }
        if (files == null) {
            if (directory.exists()) throw IOException("Cannot list download plans")
            return@synchronized emptySet()
        }
        files.mapNotNullTo(mutableSetOf()) { it.removeFromPlan(target) }
    }

    // Return the plan ID only when the entire plan was removed.
    private fun File.removeFromPlan(target: DownloadRemoval): String? {
        val plan = readJsonOrNull<DownloadPlan>() ?: return null
        if (plan.animeId != target.animeId) return null
        val next = plan.withoutTargets(target)
        if (next == null) {
            if (!delete() && exists()) throw IOException("Could not remove download plan")
            return plan.id
        }
        if (next !== plan) writeJson(next)
        return null
    }

    private fun DownloadPlan.withoutTargets(target: DownloadRemoval): DownloadPlan? {
        val ids = target.videoIds ?: return null
        val (removed, retained) = items.partition { it.videoId in ids || it.episodeKey in target.episodeKeys }
        // Empty checkpoints still own the results until the summary commits.
        if (removed.isEmpty()) return this
        if (retained.isEmpty()) return null
        val cancelled = results.cancelled.toMutableSet()
        for (item in removed) {
            if (item.slot !in results.completed) cancelled.add(item.slot)
        }
        return copy(items = retained, results = results.copy(cancelled = cancelled))
    }

    internal fun clear() = synchronized(lock) {
        directory.clearCacheChildren()
    }

    private companion object {
        val lock = Any()
    }

    private fun planFile(id: String): File {
        val safeName = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .ifBlank { "plan" }
        return File(directory, "$safeName.json")
    }
}
