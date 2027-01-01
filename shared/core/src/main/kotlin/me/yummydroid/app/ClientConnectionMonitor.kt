package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ClientConnectionMonitor(
    private val appForeground: StateFlow<Boolean>,
    private val networkChanges: Flow<Unit>,
    private val isNetworkAvailable: () -> Boolean,
    private val isOffline: () -> Boolean,
    private val checkReachableSiteBaseUrl: suspend () -> String?,
    private val onOffline: () -> Unit,
    private val onReconnect: (String) -> Unit,
    private val onChecking: (checking: Boolean, available: Boolean) -> Unit,
    private val awaitOfflineConfirmation: suspend () -> Unit = defaultOfflineConfirmation,
) {
    private val manualChecks = MutableStateFlow(0L)

    fun start(scope: CoroutineScope): Job = scope.launch {
        // The initial retry counter also triggers the first check, even without a network event.
        val checks = merge(networkChanges, recoveryTicks(), manualChecks.map { Unit })
        combine(appForeground, checks) { foreground, _ -> foreground }.collectLatest { foreground ->
            if (foreground && appForeground.value) checkConnection()
        }
    }

    fun retryConnection() = manualChecks.update { it + 1 }

    private fun recoveryTicks(): Flow<Unit> = flow {
        while (true) {
            delay(RECOVERY_CHECK_INTERVAL_MS)
            emit(Unit)
        }
    }

    private suspend fun checkConnection() {
        val checking = isOffline()
        val available = isNetworkAvailable()
        if (checking) onChecking(true, available)
        try {
            if (!available && !networkRecovered()) return
            if (isOffline()) attemptReconnect()
        } finally {
            if (checking) onChecking(false, isNetworkAvailable())
        }
    }

    private suspend fun networkRecovered(): Boolean {
        awaitOfflineConfirmation()
        currentCoroutineContext().ensureActive()
        if (!appForeground.value) return false
        if (isNetworkAvailable()) return true
        if (!isOffline()) onOffline()
        return false
    }

    private suspend fun attemptReconnect() {
        val baseUrl = reachableSiteBaseUrl() ?: return
        currentCoroutineContext().ensureActive()
        if (appForeground.value && isNetworkAvailable() && isOffline()) onReconnect(baseUrl)
    }

    private suspend fun reachableSiteBaseUrl(): String? = try {
        checkReachableSiteBaseUrl()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val RECOVERY_CHECK_INTERVAL_MS = 30_000L
        val defaultOfflineConfirmation: suspend () -> Unit = { delay(1_500L) }
    }
}
