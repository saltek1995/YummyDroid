package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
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
    private val publish: (UpdateCheck) -> Unit,
) {
    private val operations = LatestStateOperationCoordinator(serializeExecution = false)
    private var startupPending = true
    private var manual = false

    fun checkOnStartup(enabled: Boolean): Job? {
        if (!startupPending) return null
        startupPending = false
        if (!enabled) return null
        return check(automatic = true)
    }

    fun checkManually() {
        startupPending = false
        check(automatic = false)
    }

    fun dismissPrompt() {
        if (!manual) clear()
    }

    fun closeManual() {
        if (manual) clear()
    }

    fun offline() {
        operations.cancel()
        publish(if (manual) UpdateCheck.Failure.Offline else UpdateCheck.Idle)
    }

    private fun clear() {
        operations.cancel()
        manual = false
        publish(UpdateCheck.Idle)
    }

    private fun check(automatic: Boolean): Job? {
        manual = !automatic
        val version = installedVersion
        if (version.isNullOrBlank() || !online()) {
            operations.cancel()
            if (!automatic) publish(
                if (version.isNullOrBlank()) UpdateCheck.Failure.Unpackaged else UpdateCheck.Failure.Offline,
            )
            return null
        }
        if (!automatic) publish(UpdateCheck.Checking)
        return operations.launchLatest(scope) { lease ->
            val result = try {
                if (!online()) UpdateCheck.Failure.Offline else {
                    val release = latest()
                    when {
                        release.apkUrl.isBlank() -> UpdateCheck.Failure.PackageUnavailable
                        release.isNewerThanVersion(version) -> UpdateCheck.Available(release, automatic)
                        else -> UpdateCheck.Current
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: UpdatePackageUnavailableException) {
                UpdateCheck.Failure.PackageUnavailable
            } catch (_: Exception) {
                UpdateCheck.Failure.RequestFailed
            }
            currentCoroutineContext().ensureActive()
            if (!lease.isCurrent) return@launchLatest
            val current = if (online()) result else UpdateCheck.Failure.Offline
            if (!automatic || current is UpdateCheck.Available) publish(current)
        }
    }
}
