package me.yummydroid.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.yummydroid.app.AutoExportFolder
import me.yummydroid.app.DownloadCenter
import me.yummydroid.app.downloadOwnerKey

@Composable
internal fun AutoExportSettings() {
    val context = LocalContext.current
    val profileId = remember {
        DownloadCenter.state.map { it.profileId }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = DownloadCenter.controller.profileId).value
    val folder = remember(context, profileId) { AutoExportFolder(context, profileId) }
    ClientAutoExportSettings(folder, isCurrent = { DownloadCenter.controller.profileId == profileId }) { onResult ->
        rememberAutoExportPicker(profileId.downloadOwnerKey, onResult)
    }
}

@Composable
private fun rememberAutoExportPicker(owner: String, onResult: (Uri?) -> Unit): (Uri?) -> Unit {
    var pendingOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(remember { ActivityResultContracts.OpenDocumentTree() }) { uri ->
        val requestedBy = pendingOwner
        pendingOwner = null
        if (requestedBy == owner) onResult(uri)
    }
    return launch@{ initial ->
        if (pendingOwner != null) return@launch
        pendingOwner = owner
        try {
            picker.launch(initial)
        } catch (failure: Exception) {
            pendingOwner = null
            throw failure
        }
    }
}
