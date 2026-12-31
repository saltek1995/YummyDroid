package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.LibraryExportPreview
import me.yummydroid.app.LibraryImportPreview
import me.yummydroid.app.R
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.LibraryTransferClient
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.encode
import me.yummydroid.app.libraryExportPreview
import me.yummydroid.app.preview
import me.yummydroid.app.readLibraryFile

/** Pick on the UI thread, returning null on cancellation. Open the selected file only after checking the owner. */
internal interface LibraryTransferFiles {
    suspend fun pickImport(): (() -> InputStream)?
    suspend fun pickExport(format: LibraryFormat, fileName: String): ((ByteArray) -> Unit)?
}

private class PendingLibraryEdits : Exception()

@Composable
internal fun LibraryTransferDialog(
    client: LibraryTransferClient,
    profile: UserProfile,
    files: LibraryTransferFiles,
    onMarkChanged: (Long, Long, UserAnimeMark) -> Unit,
    onDismiss: (Boolean) -> Unit,
    importBlocked: Boolean = false,
    hasPendingEdits: suspend (Long) -> Boolean = { false },
    editNotice: @Composable () -> Unit = {},
): Unit = key(profile.id) {
    val blockedNow by rememberUpdatedState(importBlocked)
    val markChanged by rememberUpdatedState(onMarkChanged)
    val scope = rememberCoroutineScope()
    var incoming by remember { mutableStateOf<LibraryImportPreview?>(null) }
    var outgoing by remember { mutableStateOf<LibraryExportPreview?>(null) }
    var replace by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var applied by remember { mutableIntStateOf(0) }
    var skippedAfterPreview by remember { mutableIntStateOf(0) }
    var finished by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var stoppedForSync by remember { mutableStateOf(false) }
    var stopRequested by remember { mutableStateOf(false) }
    val close = {
        if (busy && incoming != null) stopRequested = true else onDismiss(applied > 0)
    }

    fun runTransfer(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PendingLibraryEdits) {
                stoppedForSync = true
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    fun importFile() = runTransfer {
        val open = files.pickImport() ?: return@runTransfer
        incoming = withContext(Dispatchers.IO) {
            check(client.isLibraryOwner(profile.id))
            currentCoroutineContext().ensureActive()
            val file = open().use(::readLibraryFile)
            file.preview(client.findLibraryEntries(profile.id, file.format, file.statuses.keys))
        }
    }

    fun saveFile(export: LibraryExportPreview) = runTransfer {
        val fileName = when (export.format) {
            LibraryFormat.MyAnimeList -> "MyAnimeList.xml"
            LibraryFormat.Shikimori -> "Shikimori.json"
        }
        val write = files.pickExport(export.format, fileName) ?: return@runTransfer
        withContext(Dispatchers.IO) {
            val bytes = export.encode().encodeToByteArray()
            check(client.isLibraryOwner(profile.id))
            currentCoroutineContext().ensureActive()
            write(bytes)
        }
        finished = true
    }

    val preview = incoming
    val export = outgoing
    val terminal = finished || failed || stoppedForSync
    ShelfDialog(
        maxPanelWidth = 540.dp,
        onDismissRequest = close,
        scrollBody = true,
        paneTitle = uiText(R.string.library_transfer),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(profile.nickname, style = MaterialTheme.typography.titleSmall)
                if (stoppedForSync || (importBlocked && !terminal && export == null)) {
                    Text(uiText(R.string.library_sync_required))
                    editNotice()
                }
                when {
                    stoppedForSync -> Text(uiText(R.string.library_applied_count, applied))
                    failed -> ProfileError(uiText(R.string.library_transfer_failed, applied))
                    finished && export != null -> Text(uiText(R.string.library_exported, export.entries.size))
                    finished && stopRequested -> Text(uiText(R.string.library_stopped, applied))
                    finished -> Text(uiText(R.string.library_imported, applied, skippedAfterPreview))
                    busy -> {
                        LoadingIndicator()
                        if (preview != null) Text(uiText(R.string.library_applied_count, applied))
                    }
                    preview != null -> LibraryImportSummary(preview, replace) { replace = it }
                    export != null -> {
                        Text(export.format.label())
                        Text(uiText(R.string.library_export_summary, export.entries.size, export.skipped))
                        Text(uiText(R.string.library_transfer_scope))
                    }
                    else -> {
                        Text(uiText(R.string.library_transfer_scope))
                        DialogActionButton(
                            text = uiText(R.string.library_import),
                            enabled = !importBlocked,
                            modifier = Modifier.fillMaxWidth().navigationEntryFocus(!importBlocked)
                                .semantics { if (importBlocked) disabled() },
                            onClick = ::importFile,
                        )
                        LibraryFormat.entries.forEach { format ->
                            DialogActionButton(
                                text = uiText(R.string.library_export, format.label()),
                                modifier = Modifier.fillMaxWidth()
                                    .navigationEntryFocus(importBlocked && format == LibraryFormat.MyAnimeList),
                                onClick = {
                                    runTransfer {
                                        outgoing = withContext(Dispatchers.IO) {
                                            libraryExportPreview(format, client.libraryForExport(profile.id, format))
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = if (terminal) null else ({
            DialogActionGroup {
                DialogActionButton(
                    text = when {
                        stopRequested -> uiText(R.string.library_stopping)
                        busy && preview != null -> uiText(R.string.library_stop)
                        else -> uiText(R.string.ui_cancel)
                    },
                    enabled = !stopRequested,
                    modifier = Modifier.navigationEntryFocus(busy || preview != null || export != null),
                    onClick = close,
                )
                if (!busy && preview != null) {
                    val changes = remember(preview, replace) { preview.changes(replace) }
                    DialogActionButton(
                        text = uiText(R.string.library_apply, changes.size),
                        enabled = !importBlocked && changes.isNotEmpty(),
                        modifier = Modifier.semantics { if (importBlocked || changes.isEmpty()) disabled() },
                        primary = true,
                        onClick = {
                            runTransfer {
                                skippedAfterPreview = client.applyLibraryChanges(
                                    profile.id, changes,
                                    beforeWrite = {
                                        // A queued edit can arrive after the preview, before the next PUT.
                                        if (blockedNow || hasPendingEdits(profile.id)) throw PendingLibraryEdits()
                                    },
                                    shouldStop = { stopRequested },
                                ) { animeId, mark ->
                                    withContext(Dispatchers.Main.immediate) {
                                        markChanged(profile.id, animeId, mark)
                                        applied++
                                    }
                                }
                                finished = true
                            }
                        },
                    )
                }
                if (!busy && export != null && export.entries.isNotEmpty()) {
                    DialogActionButton(
                        text = uiText(R.string.library_save_file),
                        primary = true,
                        onClick = { saveFile(export) },
                    )
                }
            }
        }),
    )
}

@Composable
private fun LibraryFormat.label() = uiText(
    when (this) {
        LibraryFormat.MyAnimeList -> R.string.library_mal_format
        LibraryFormat.Shikimori -> R.string.library_shikimori_format
    },
)

@Composable
private fun LibraryImportSummary(preview: LibraryImportPreview, replace: Boolean, setReplace: (Boolean) -> Unit) {
    Text(preview.format.label())
    Text(uiText(
        R.string.library_import_summary, preview.additions.size, preview.conflicts.size, preview.unchanged, preview.skipped,
    ))
    if (preview.skipped > 0) Text(uiText(R.string.library_skipped_reason))
    if (preview.conflicts.isNotEmpty()) {
        SettingsSwitchRow(uiText(R.string.library_replace), replace, setReplace)
        var visible by remember(preview) { mutableIntStateOf(10) }
        preview.conflicts.take(visible).forEach { (entry, requested) ->
            Text(
                uiText(
                    R.string.library_conflict, entry.title.ifBlank { "#${entry.animeId}" },
                    checkNotNull(entry.status).localizedTitle(), requested.localizedTitle(),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (preview.conflicts.size > visible) DialogActionButton(
            text = uiText(R.string.library_more_conflicts, minOf(10, preview.conflicts.size - visible)),
            onClick = { visible += 10 },
        )
    }
}
