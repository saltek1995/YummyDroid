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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.LibraryExportPreview
import me.yummydroid.app.LibraryImportPreview
import me.yummydroid.app.R
import me.yummydroid.app.data.LibraryChange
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
    val state = remember { LibraryTransferState() }
    val transfer = LibraryTransferOperations(
        state, rememberCoroutineScope(), client, profile, files, hasPendingEdits, { blockedNow },
        { animeId, mark -> markChanged(profile.id, animeId, mark) },
    )
    val close = {
        if (state.busy && state.incoming != null) state.stopRequested = true else onDismiss(state.applied > 0)
    }
    val preview = state.incoming
    val export = state.outgoing
    val terminal = state.terminal
    val awaitingImport = !terminal && export == null
    ShelfDialog(
        maxPanelWidth = 540.dp,
        onDismissRequest = close,
        scrollBody = true,
        paneTitle = uiText(R.string.library_transfer),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(profile.nickname, style = MaterialTheme.typography.titleSmall)
                if (state.stoppedForSync || (importBlocked && awaitingImport)) {
                    Text(uiText(R.string.library_sync_required))
                    editNotice()
                }
                LibraryTransferContent(transfer, preview, export, importBlocked)
            }
        },
        confirmButton = if (terminal) null else ({
            LibraryTransferButtons(transfer, preview, export, importBlocked, close)
        }),
    )
}

private class LibraryTransferState {
    var incoming by mutableStateOf<LibraryImportPreview?>(null)
    var outgoing by mutableStateOf<LibraryExportPreview?>(null)
    var replace by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var applied by mutableIntStateOf(0)
    var skippedAfterPreview by mutableIntStateOf(0)
    var finished by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var stoppedForSync by mutableStateOf(false)
    var stopRequested by mutableStateOf(false)
    val terminal get() = finished || failed || stoppedForSync
}

private class LibraryTransferOperations(
    val state: LibraryTransferState,
    private val scope: CoroutineScope,
    private val client: LibraryTransferClient,
    private val profile: UserProfile,
    private val files: LibraryTransferFiles,
    private val hasPendingEdits: suspend (Long) -> Boolean,
    private val blocked: () -> Boolean,
    private val markChanged: (Long, UserAnimeMark) -> Unit,
) {
    private fun runTransfer(operation: suspend () -> Unit) {
        if (state.busy) return
        state.busy = true
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PendingLibraryEdits) {
                state.stoppedForSync = true
            } catch (_: Exception) {
                state.failed = true
            } finally {
                state.busy = false
            }
        }
    }

    fun importFile() = runTransfer {
        val open = files.pickImport() ?: return@runTransfer
        state.incoming = withContext(Dispatchers.IO) {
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
        state.finished = true
    }

    fun export(format: LibraryFormat) = runTransfer {
        state.outgoing = withContext(Dispatchers.IO) {
            libraryExportPreview(format, client.libraryForExport(profile.id, format))
        }
    }

    fun applyChanges(changes: List<LibraryChange>) = runTransfer {
        state.skippedAfterPreview = client.applyLibraryChanges(
            profile.id, changes,
            beforeWrite = {
                // A queued edit can arrive after the preview, before the next PUT.
                if (blocked() || hasPendingEdits(profile.id)) throw PendingLibraryEdits()
            },
            shouldStop = { state.stopRequested },
        ) { animeId, mark ->
            withContext(Dispatchers.Main.immediate) {
                markChanged(animeId, mark)
                state.applied++
            }
        }
        state.finished = true
    }
}

@Composable
private fun LibraryTransferContent(
    transfer: LibraryTransferOperations, preview: LibraryImportPreview?, export: LibraryExportPreview?, importBlocked: Boolean,
) {
    val state = transfer.state
    when {
        state.terminal -> LibraryTransferResult(state, export)
        state.busy -> {
            LoadingIndicator()
            if (preview != null) Text(uiText(R.string.library_applied_count, state.applied))
        }
        preview != null -> LibraryImportSummary(preview, state.replace) { state.replace = it }
        export != null -> {
            Text(export.format.label())
            Text(uiText(R.string.library_export_summary, export.entries.size, export.skipped))
            Text(uiText(R.string.library_transfer_scope))
        }
        else -> LibraryTransferMenu(transfer, importBlocked)
    }
}

@Composable
private fun LibraryTransferResult(state: LibraryTransferState, export: LibraryExportPreview?) {
    when {
        state.stoppedForSync -> Text(uiText(R.string.library_applied_count, state.applied))
        state.failed -> ProfileError(uiText(R.string.library_transfer_failed, state.applied))
        export != null -> Text(uiText(R.string.library_exported, export.entries.size))
        state.stopRequested -> Text(uiText(R.string.library_stopped, state.applied))
        else -> Text(uiText(R.string.library_imported, state.applied, state.skippedAfterPreview))
    }
}

@Composable
private fun LibraryTransferMenu(transfer: LibraryTransferOperations, importBlocked: Boolean) {
    Text(uiText(R.string.library_transfer_scope))
    DialogActionButton(
        text = uiText(R.string.library_import),
        enabled = !importBlocked,
        modifier = Modifier.fillMaxWidth().navigationEntryFocus(!importBlocked)
            .semantics { if (importBlocked) disabled() },
        onClick = transfer::importFile,
    )
    LibraryFormat.entries.forEach { format ->
        DialogActionButton(
            text = uiText(R.string.library_export, format.label()),
            modifier = Modifier.fillMaxWidth()
                .navigationEntryFocus(importBlocked && format == LibraryFormat.MyAnimeList),
            onClick = { transfer.export(format) },
        )
    }
}

@Composable
private fun LibraryTransferButtons(
    transfer: LibraryTransferOperations, preview: LibraryImportPreview?, export: LibraryExportPreview?,
    importBlocked: Boolean, close: () -> Unit,
) {
    val state = transfer.state
    DialogActionGroup {
        LibraryTransferClose(state, preview, export, close)
        if (!state.busy && preview != null) {
            val changes = remember(preview, state.replace) { preview.changes(state.replace) }
            val available = !importBlocked && changes.isNotEmpty()
            DialogActionButton(
                text = uiText(R.string.library_apply, changes.size),
                enabled = available,
                modifier = Modifier.semantics { if (!available) disabled() },
                primary = true,
                onClick = { transfer.applyChanges(changes) },
            )
        }
        if (!state.busy && export != null && export.entries.isNotEmpty()) {
            DialogActionButton(
                text = uiText(R.string.library_save_file),
                primary = true,
                onClick = { transfer.saveFile(export) },
            )
        }
    }
}

@Composable
private fun LibraryTransferClose(
    state: LibraryTransferState, preview: LibraryImportPreview?, export: LibraryExportPreview?, close: () -> Unit,
) {
    DialogActionButton(
        text = when {
            state.stopRequested -> uiText(R.string.library_stopping)
            state.busy && preview != null -> uiText(R.string.library_stop)
            else -> uiText(R.string.ui_cancel)
        },
        enabled = !state.stopRequested,
        modifier = Modifier.navigationEntryFocus(state.busy || preview != null || export != null),
        onClick = close,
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
