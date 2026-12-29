package me.yummydroid.app.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.OfflineAccountActions
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.libraryTransferClient

@Composable
internal fun LibraryTransferDialog(
    repository: YummyAnimeRepository,
    profile: UserProfile,
    importBlocked: Boolean,
    onMarkChanged: (Long, Long, UserAnimeMark) -> Unit,
    onDismiss: (Boolean) -> Unit,
): Unit = key(repository, profile.id) {
    val context = LocalContext.current.applicationContext
    val queue = remember(context, repository) { OfflineAccountActions(context, repository) }
    LibraryTransferDialog(
        client = remember(repository) { repository.libraryTransferClient() },
        profile = profile,
        files = rememberLibraryTransferFiles(),
        onMarkChanged = onMarkChanged,
        onDismiss = onDismiss,
        importBlocked = importBlocked,
        hasPendingEdits = { queue.pending(it).isNotEmpty() },
        editNotice = { AccountEditNotice() },
    )
}

@Composable
private fun rememberLibraryTransferFiles(): LibraryTransferFiles {
    val resolver = LocalContext.current.contentResolver
    // Each viewer gets separate activity result registrations and a single outstanding picker.
    var pending by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    val complete: (Uri?) -> Unit = { pending?.complete(it) }
    val open = rememberLauncherForActivityResult(remember { ActivityResultContracts.OpenDocument() }, complete)
    val createXml = rememberLauncherForActivityResult(
        remember { ActivityResultContracts.CreateDocument("application/xml") }, complete,
    )
    val createJson = rememberLauncherForActivityResult(
        remember { ActivityResultContracts.CreateDocument("application/json") }, complete,
    )
    suspend fun pick(launch: () -> Unit): Uri? {
        check(pending == null)
        val result = CompletableDeferred<Uri?>()
        pending = result
        try {
            launch()
            return result.await()?.also { check(it.scheme == ContentResolver.SCHEME_CONTENT) }
        } finally {
            pending = null
        }
    }

    return remember(resolver, open, createXml, createJson) {
        object : LibraryTransferFiles {
            override suspend fun pickImport(): (() -> InputStream)? {
                val uri = pick { open.launch(arrayOf("*/*")) } ?: return null
                return { checkNotNull(resolver.openInputStream(uri)) }
            }

            override suspend fun pickExport(format: LibraryFormat, fileName: String): ((ByteArray) -> Unit)? {
                val create = when (format) {
                    LibraryFormat.MyAnimeList -> createXml
                    LibraryFormat.Shikimori -> createJson
                }
                val uri = pick { create.launch(fileName) } ?: return null
                return { bytes -> checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) } }
            }
        }
    }
}
