package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.ScheduleAnime

internal enum class ScheduleLoadPlan { Initial, Retain, Quiet }

internal fun scheduleLoadPlan(
    force: Boolean,
    cacheInitialized: Boolean,
    hasReadySchedule: Boolean,
    loadActive: Boolean,
    refreshDue: Boolean,
): ScheduleLoadPlan? = when {
    loadActive && !force -> null
    !hasReadySchedule -> ScheduleLoadPlan.Initial
    force -> ScheduleLoadPlan.Retain
    !cacheInitialized || refreshDue -> ScheduleLoadPlan.Quiet
    else -> null
}

/** A null replacement leaves the live rows (including local edits) and selection intact. */
data class ScheduleUpdate(
    val replacement: LoadState<List<ScheduleAnime>>? = null,
    val refreshing: Boolean = false,
    val refreshError: String? = null,
) {
    val loading get() = replacement is LoadState.Loading || refreshing
    val error get() = (replacement as? LoadState.Error)?.message ?: refreshError
}

/** One refresh clock and one outstanding request for the mounted schedule. */
class ClientScheduleLoader(
    private val scope: CoroutineScope,
    private val context: () -> ContentContext,
    private val clockMs: () -> Long,
    private val fetch: suspend () -> List<ScheduleAnime>,
    private val refreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
    private val marks: ClientCardMarks? = null,
) {
    private val operations = LatestStateOperationCoordinator(serializeExecution = false)
    private var owner: ContentContext? = null
    private var lastCheck: Long? = null

    fun clear() {
        operations.cancel()
        // A manual cache clear can leave the current calendar mounted. Keep
        // its owner so the next viewer cannot retain it by mistake.
        lastCheck = null
    }

    fun load(
        force: Boolean,
        hasReadySchedule: Boolean,
        errorMessage: (Throwable) -> String,
        publish: (ScheduleUpdate) -> Unit,
    ): Job? {
        val viewer = context()
        val changed = owner != null && viewer != owner
        if (changed) clear()
        owner = viewer
        val checked = lastCheck
        val plan = scheduleLoadPlan(
            force, checked != null, hasReadySchedule && !changed, operations.isActive,
            refreshDue = checked == null || clockMs() - checked >= refreshIntervalMs,
        ) ?: return null
        when (plan) {
            ScheduleLoadPlan.Initial -> publish(ScheduleUpdate(LoadState.Loading))
            ScheduleLoadPlan.Retain -> publish(ScheduleUpdate(refreshing = true))
            ScheduleLoadPlan.Quiet -> Unit
        }
        return operations.launchLatest(scope) { lease ->
            fun current() = lease.isCurrent && context() == viewer
            if (!current()) return@launchLatest
            lastCheck = clockMs()
            val update = try {
                val rows = if (viewer.offline) emptyList() else fetch()
                currentCoroutineContext().ensureActive()
                if (current() && plan == ScheduleLoadPlan.Retain && !viewer.offline && viewer.profileId != null) {
                    marks?.synchronize(refresh = true)
                    currentCoroutineContext().ensureActive()
                }
                ScheduleUpdate(LoadState.Ready(rows))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (!current()) return@launchLatest
                when (plan) {
                    ScheduleLoadPlan.Initial -> ScheduleUpdate(LoadState.Error(errorMessage(failure)))
                    ScheduleLoadPlan.Retain -> ScheduleUpdate(refreshError = errorMessage(failure))
                    ScheduleLoadPlan.Quiet -> return@launchLatest
                }
            }
            if (current()) publish(update)
        }
    }
}
