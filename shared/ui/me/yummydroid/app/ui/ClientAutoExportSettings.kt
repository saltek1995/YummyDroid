package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.ExportFolder
import me.yummydroid.app.R

@Composable
internal fun <T : Any> ClientAutoExportSettings(
    folder: ExportFolder<T>,
    isCurrent: () -> Boolean,
    picker: @Composable (onResult: (T?) -> Unit) -> (T?) -> Unit,
) {
    val scope = key(folder) { rememberCoroutineScope() }
    var selected by remember(folder) { mutableStateOf(folder.tree) }
    var folderName by remember(folder) { mutableStateOf(folder.name) }
    var error by remember(folder) { mutableStateOf<Int?>(null) }
    var busy by remember(folder) { mutableStateOf(false) }

    LaunchedEffect(folder, selected, busy) {
        val tree = selected ?: return@LaunchedEffect
        if (busy) return@LaunchedEffect
        val available = withContext(Dispatchers.IO) { runCatching { folder.hasAccess(tree) }.getOrDefault(false) }
        if (available || busy) return@LaunchedEffect
        if (selected == tree && error == null) error = R.string.auto_export_folder_error
    }

    fun select(uri: T?) {
        if (busy || !isCurrent()) return
        busy = true
        error = null
        scope.launch {
            try {
                if (!isCurrent()) return@launch
                folder.select(uri)
                selected = folder.tree
                folderName = folder.name
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.auto_export_folder_error
            } finally {
                busy = false
            }
        }
    }

    val launchPicker = picker { uri -> if (uri != null) select(uri) }
    fun chooseFolder() {
        if (busy || !isCurrent()) return
        try {
            launchPicker(selected)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = R.string.export_picker_error
        }
    }

    AutoExportFolderControls(selected != null, folderName, ::chooseFolder, onDisable = { select(null) })
    error?.let { InlineErrorMessage(uiText(it)) }
}

@Composable
private fun AutoExportFolderControls(
    selected: Boolean, folderName: String, chooseFolder: () -> Unit, onDisable: () -> Unit,
) {
    SettingsSwitchRow(
        title = uiText(R.string.auto_export_mp4),
        checked = selected,
        onCheckedChange = { enabled -> if (enabled) chooseFolder() else onDisable() },
    )
    if (selected) {
        SettingsActionRow(
            title = uiText(R.string.auto_export_folder),
            value = folderName,
            onClick = chooseFolder,
            isPicker = true,
        )
    }
}
