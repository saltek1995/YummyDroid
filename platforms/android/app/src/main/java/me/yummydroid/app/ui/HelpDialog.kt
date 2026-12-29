package me.yummydroid.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.localizedString

@Composable
internal fun HelpDialog(onDismiss: () -> Unit) {
    ClientHelpDialog(
        build = androidBuildInfo,
        recording = SettingsToggle(troubleshooting.enabled, troubleshooting::record),
        diagnostics = { onSaved -> rememberDiagnostics(onSaved) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun rememberDiagnostics(onSaved: (Boolean) -> Unit): ClientDiagnostics {
    val context = LocalContext.current
    val language = LocalUiLanguage.current
    val labels = remember(context, language) {
        TroubleshootingEvent.entries.associateWith { context.localizedString(it.label, language) }
    }
    val events = troubleshooting.entries
    val lines = remember(events, labels) { events.map { it.line(labels.getValue(it.event)) } }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val snapshot = pending
        if (uri == null || snapshot == null) {
            pending = null
        } else {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                            it.write(snapshot)
                        }
                    }
                    onSaved(true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    onSaved(false)
                } finally {
                    pending = null
                }
            }
        }
    }
    return ClientDiagnostics(
        lines = lines,
        saving = pending != null,
        save = { report ->
            pending = report
            try {
                save.launch("YummyDroid-diagnostics.txt")
            } catch (_: RuntimeException) {
                pending = null
                onSaved(false)
            }
        },
        copy = { report ->
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText("YummyDroid", report))
        },
        clear = troubleshooting::clear,
    )
}
