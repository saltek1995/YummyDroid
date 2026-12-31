package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.UpdatePackageUnavailableException
import me.yummydroid.app.data.isNewerThanVersion

sealed interface UpdateCheck {
    data object Idle : UpdateCheck
    data object Checking : UpdateCheck
    data object Current : UpdateCheck
    data class Available(val info: AppUpdateInfo, val automatic: Boolean) : UpdateCheck
    enum class Failure : UpdateCheck { Offline, Unpackaged, PackageUnavailable, RequestFailed }

    val prompt: AppUpdateInfo? get() = (this as? Available)?.takeIf { it.automatic }?.info
}

/** One check per application, independent of the current viewer. Commands run on the UI scope. */
class ClientUpdateChecks(
    private val scope: CoroutineScope,
    private val installedVersion: String?,
    private val latest: suspend () -> AppUpdateInfo,
    private val online: () -> Boolean = { true },
    private val waitForRetry: suspend (Long) -> Unit = { delay(it) },
    private val publish: (UpdateCheck) -> Unit,
) {
    // Automatic covers both an unfinished check and an offer still awaiting the user's decision.
    private enum class Mode { NotStarted, WaitingForNetwork, Automatic, Manual, Finished }

    private val operations = LatestStateOperationCoordinator(serializeExecution = false)
    private var mode = Mode.NotStarted
    private var retries = 0

    fun checkOnStartup(enabled: Boolean): Job? {
        if (mode != Mode.NotStarted) return null
        mode = if (enabled && !installedVersion.isNullOrBlank()) Mode.WaitingForNetwork else Mode.Finished
        return onReconnect()
    }

    fun onReconnect(): Job? {
        if (mode != Mode.WaitingForNetwork || !online()) return null
        mode = Mode.Automatic
        return check(checkNotNull(installedVersion), automatic = true)
    }

    fun checkManually() {
        mode = Mode.Manual
        val version = installedVersion
        if (version.isNullOrBlank() || !online()) {
            operations.cancel()
            publish(if (version.isNullOrBlank()) UpdateCheck.Failure.Unpackaged else UpdateCheck.Failure.Offline)
            return
        }
        publish(UpdateCheck.Checking)
        check(version, automatic = false)
    }

    fun dismissPrompt() {
        if (mode != Mode.Manual) clear()
    }

    fun closeManual() {
        if (mode == Mode.Manual) clear()
    }

    fun offline() {
        if (mode == Mode.Automatic) mode = Mode.WaitingForNetwork
        operations.cancel()
        publish(if (mode == Mode.Manual) UpdateCheck.Failure.Offline else UpdateCheck.Idle)
    }

    private fun clear() {
        mode = Mode.Finished
        operations.cancel()
        publish(UpdateCheck.Idle)
    }

    private fun check(version: String, automatic: Boolean): Job =
        operations.launchLatest(scope) { lease ->
            val result = checkRelease(version, automatic)
            currentCoroutineContext().ensureActive()
            if (!lease.isCurrent) return@launchLatest
            when {
                !automatic || result is UpdateCheck.Available -> publish(result)
                result == UpdateCheck.Failure.Offline -> mode = Mode.WaitingForNetwork
                else -> mode = Mode.Finished
            }
        }

    private suspend fun checkRelease(version: String, automatic: Boolean): UpdateCheck {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!online()) return UpdateCheck.Failure.Offline
            val result = request(version, automatic)
            currentCoroutineContext().ensureActive()
            if (!online()) return UpdateCheck.Failure.Offline
            if (!automatic || result != UpdateCheck.Failure.RequestFailed) return result
            val pause = retryDelays.getOrNull(retries) ?: return result
            retries++
            waitForRetry(pause)
        }
    }

    private suspend fun request(version: String, automatic: Boolean): UpdateCheck = try {
        val release = latest()
        when {
            release.apkUrl.isBlank() -> UpdateCheck.Failure.PackageUnavailable
            release.isNewerThanVersion(version) -> UpdateCheck.Available(release, automatic)
            else -> UpdateCheck.Current
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: UpdatePackageUnavailableException) {
        UpdateCheck.Failure.PackageUnavailable
    } catch (_: Exception) {
        UpdateCheck.Failure.RequestFailed
    }

    private companion object {
        val retryDelays = longArrayOf(5_000L, 30_000L)
    }
}
