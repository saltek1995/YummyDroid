package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.ClientUpdateChecks
import me.yummydroid.app.R
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.GitHubUpdateChecker
import me.yummydroid.app.data.UpdatePackage

internal class DesktopUpdates(
    scope: CoroutineScope,
    version: String? = System.getProperty("jpackage.app-version")?.takeIf {
        it.isNotBlank() && !System.getProperty("jpackage.app-path").isNullOrBlank()
    },
    online: () -> Boolean = desktopPlatform::isNetworkAvailable,
    waitForRetry: suspend (Long) -> Unit = { delay(it) },
    latest: suspend () -> AppUpdateInfo = { GitHubUpdateChecker().latestRelease(UpdatePackage.WindowsX64) },
) {
    var state by mutableStateOf<UpdateCheck>(UpdateCheck.Idle)
        private set
    val prompt get() = state.prompt
    private val checks = ClientUpdateChecks(scope, version, latest, online, waitForRetry) { state = it }
    fun offline() = checks.offline()
    fun onReconnect() = checks.onReconnect()
    fun checkOnStartup(enabled: Boolean) = checks.checkOnStartup(enabled)
    fun checkManually() = checks.checkManually()
    fun dismissPrompt() = checks.dismissPrompt()
    fun closeManual() = checks.closeManual()
}

/** The dialog owns the prepared files until it hands them to the updater or is disposed. */
internal interface PendingDesktopUpdate : Closeable {
    fun installOnExit()
}

@Composable
internal fun DesktopUpdateDialog(
    updates: DesktopUpdates,
    close: () -> Unit,
    onDismiss: () -> Unit,
    modeless: Boolean = false,
    visible: Boolean = true,
    onRetry: (() -> Unit)? = null,
    prepare: suspend (AppUpdateInfo, (Int) -> Unit) -> PendingDesktopUpdate = ::prepareWindowsUpdate,
) {
    val language = LocalUiLanguage.current
    val scope = rememberCoroutineScope()
    var installation by remember { mutableStateOf<UpdateInstallation?>(null) }
    fun download(info: AppUpdateInfo) {
        if (installation != null && installation !is UpdateInstallation.Failed) return
        installation = UpdateInstallation.Downloading(0)
        scope.launch {
            try {
                val prepared = prepare(info) { percent ->
                    launch {
                        if (installation is UpdateInstallation.Downloading) {
                            installation = UpdateInstallation.Downloading(percent)
                        }
                    }
                }
                try {
                    // Keeping ownership in this coroutine also cleans up on Back or window disposal.
                    val confirmed = CompletableDeferred<Unit>()
                    installation = UpdateInstallation.Prepared { confirmed.complete(Unit) }
                    confirmed.await()
                    installation = UpdateInstallation.Restarting
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) { prepared.installOnExit() }
                        close()
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { prepared.close() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val message = if (installation == UpdateInstallation.Restarting) R.string.update_restart_failed
                    else R.string.update_prepare_failed
                installation = UpdateInstallation.Failed(desktopText(language, message))
            }
        }
    }
    // Keep an in-progress download and the prepared package alive behind other screens.
    if (!visible) return
    UpdateCheckDialog(
        updateState = updates.state,
        unpackagedMessage = R.string.update_windows_unpacked,
        packageUnavailableMessage = R.string.update_windows_unavailable,
        onInstallUpdate = ::download,
        onRetry = onRetry,
        onCloseManual = if (modeless) null else updates::closeManual,
        modeless = modeless,
        installation = installation,
        showCloseButton = true,
        onDismiss = onDismiss,
    )
}
