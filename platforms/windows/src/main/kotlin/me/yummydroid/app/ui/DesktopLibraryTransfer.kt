package me.yummydroid.app.ui

import androidx.compose.runtime.remember
import java.awt.FileDialog
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import me.yummydroid.app.R
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.LibraryTransferClient

internal fun DesktopState.libraryTransferAccess(): LibraryTransferAccess? {
    val user = profile ?: return null
    val session = token ?: return null
    val opening = context
    fun credential(id: Long) = session.takeIf { id == user.id && context == opening && token == session }
    return LibraryTransferAccess(opening, libraryPages) { dismiss ->
        val client = remember(opening, session) {
            LibraryTransferClient(catalog.api, ::credential) { owner, action -> action(checkNotNull(credential(owner))) }
        }
        LibraryTransferDialog(
            client = client,
            profile = user,
            files = DesktopLibraryFiles(uiText(R.string.library_import), uiText(R.string.library_save_file)),
            onMarkChanged = { owner, id, mark ->
                if (credential(owner) != null) markChanged(opening.sessionRevision, id, mark)
            },
            onDismiss = { imported ->
                if (imported && credential(user.id) != null) libraryChanged(opening.sessionRevision)
                dismiss(imported)
            },
        )
    }
}

private class DesktopLibraryFiles(private val openTitle: String, private val saveTitle: String) : LibraryTransferFiles {
    override suspend fun pickImport(): (() -> InputStream)? {
        val file = chooseDesktopFile(openTitle, "*.xml;*.xml.gz;*.gz;*.json") ?: return null
        return { file.inputStream() }
    }

    override suspend fun pickExport(format: LibraryFormat, fileName: String): ((ByteArray) -> Unit)? {
        val file = chooseDesktopFile(saveTitle, fileName, FileDialog.SAVE) ?: return null
        return { bytes -> saveLibraryExport(file.toPath(), bytes) }
    }
}

internal fun saveLibraryExport(target: Path, bytes: ByteArray) {
    val staged = Files.createTempFile(target.toAbsolutePath().parent, ".library-", ".tmp")
    try {
        Files.write(staged, bytes)
        replaceDesktopFile(staged, target)
    } finally {
        Files.deleteIfExists(staged)
    }
}
