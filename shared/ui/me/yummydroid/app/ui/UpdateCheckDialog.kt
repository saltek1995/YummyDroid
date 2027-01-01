package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySizes

internal sealed interface UpdateInstallation {
    data class Downloading(val percent: Int) : UpdateInstallation
    class Prepared(val restart: () -> Unit) : UpdateInstallation
    data object Restarting : UpdateInstallation
    data class Failed(val message: String) : UpdateInstallation
}

@Composable
internal fun UpdateCheckDialog(
    updateState: UpdateCheck,
    onInstallUpdate: (AppUpdateInfo) -> Unit,
    onRetry: (() -> Unit)? = null,
    onCloseManual: (() -> Unit)? = null,
    unpackagedMessage: Int = R.string.update_incompatible,
    packageUnavailableMessage: Int = R.string.update_incompatible,
    formatNotes: ((String) -> String)? = null,
    installation: UpdateInstallation? = null,
    showCloseButton: Boolean = false,
    modeless: Boolean = false,
    onDismiss: () -> Unit,
) {
    // Back can remove the settings child without invoking the dialog's dismiss button.
    val closeManual = rememberUpdatedState(onCloseManual)
    DisposableEffect(Unit) { onDispose { closeManual.value?.invoke() } }
    val action = updateAction(updateState, installation, onRetry, onInstallUpdate)
    val restarting = installation == UpdateInstallation.Restarting
    ShelfDialog(
        maxPanelWidth = 480.dp,
        modeless = modeless,
        scrollBody = true,
        onDismissRequest = { if (!restarting) onDismiss() },
        paneTitle = uiText(R.string.ui_updates),
        text = {
            UpdateCheckContent(updateState, installation, formatNotes, unpackagedMessage, packageUnavailableMessage)
        },
        dismissButton = if (!showCloseButton || restarting) null else ({
            val cancel = installation is UpdateInstallation.Downloading || installation is UpdateInstallation.Prepared
            DialogActionButton(uiText(if (cancel) R.string.ui_cancel else R.string.ui_close), onDismiss)
        }),
        confirmButton = if (action == null) null else ({
            DialogActionButton(uiText(action.first), action.second, primary = true)
        }),
    )
}

@Composable
private fun UpdateCheckContent(
    updateState: UpdateCheck,
    installation: UpdateInstallation?,
    formatNotes: ((String) -> String)?,
    unpackagedMessage: Int,
    packageUnavailableMessage: Int,
) {
    when (updateState) {
        UpdateCheck.Idle -> Text(uiText(R.string.ui_the_update_check_has_not_been_run_yet))
        UpdateCheck.Checking -> LoadingPane(Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize))
        UpdateCheck.Current -> Text(uiText(R.string.ui_the_latest_version_is_installed))
        is UpdateCheck.Available -> UpdateDetails(updateState.info, installation, formatNotes)
        is UpdateCheck.Failure -> InlineErrorMessage(uiText(when (updateState) {
            UpdateCheck.Failure.Offline -> R.string.update_check_offline
            UpdateCheck.Failure.Unpackaged -> unpackagedMessage
            UpdateCheck.Failure.PackageUnavailable -> packageUnavailableMessage
            UpdateCheck.Failure.RequestFailed -> R.string.update_check_failed
        }))
    }
}

private fun updateAction(
    updateState: UpdateCheck,
    installation: UpdateInstallation?,
    onRetry: (() -> Unit)?,
    onInstallUpdate: (AppUpdateInfo) -> Unit,
): Pair<Int, () -> Unit>? {
    val update = (updateState as? UpdateCheck.Available)?.info
    return when {
        updateState is UpdateCheck.Failure && updateState != UpdateCheck.Failure.Unpackaged && onRetry != null ->
            R.string.ui_retry to onRetry
        installation is UpdateInstallation.Prepared -> R.string.update_restart to installation.restart
        installation is UpdateInstallation.Failed && update != null -> R.string.ui_retry to { onInstallUpdate(update) }
        installation == null && update != null -> R.string.update_download_and_install to { onInstallUpdate(update) }
        else -> null
    }
}

@Composable
private fun UpdateDetails(
    info: AppUpdateInfo,
    installation: UpdateInstallation?,
    formatNotes: ((String) -> String)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        Text(
            text = info.title.ifBlank { "YummyDroid ${info.version}" },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        when (installation) {
            null -> {
                info.apkSize?.let { Text(rememberByteSizeFormatter()(it)) }
                val notes = formatNotes?.invoke(info.body)
                if (!notes.isNullOrBlank()) Text(notes)
            }
            is UpdateInstallation.Downloading -> {
                val percent = installation.percent
                Text(if (percent == 100) uiText(R.string.update_verifying)
                    else "${uiText(R.string.ui_update_download_title)} · $percent%")
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            is UpdateInstallation.Prepared -> Text(uiText(R.string.update_restart_prompt))
            is UpdateInstallation.Restarting -> LoadingPane(Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize))
            is UpdateInstallation.Failed -> InlineErrorMessage(installation.message)
        }
    }
}
