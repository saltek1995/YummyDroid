package me.yummydroid.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
private const val ACCESS = READ or WRITE
private const val FOLDER_PREFIX = "folder:"
private val grantLock = Any()

internal interface AutoExportGrants {
    fun permissions(uri: Uri): Int
    fun take(uri: Uri, flags: Int)
    fun release(uri: Uri, flags: Int)
    fun directoryName(uri: Uri): String
}

private class DocumentTreeGrants(private val resolver: ContentResolver) : AutoExportGrants {
    override fun permissions(uri: Uri): Int {
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return 0
        return (if (grant.isReadPermission) READ else 0) or (if (grant.isWritePermission) WRITE else 0)
    }

    override fun take(uri: Uri, flags: Int) = resolver.takePersistableUriPermission(uri, flags)
    override fun release(uri: Uri, flags: Int) = resolver.releasePersistableUriPermission(uri, flags)

    override fun directoryName(uri: Uri): String {
        val columns = arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_DISPLAY_NAME)
        return checkNotNull(resolver.query(uri.treeDirectory(), columns, null, null, null)).use {
            check(it.moveToFirst() && it.getString(0) == Document.MIME_TYPE_DIR)
            check(it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
            it.getString(2).orEmpty().ifBlank { DocumentsContract.getTreeDocumentId(uri) }
        }
    }
}

internal fun Uri.treeDirectory(): Uri =
    DocumentsContract.buildDocumentUriUsingTree(this, DocumentsContract.getTreeDocumentId(this))

/** A saved tree is the opt-in. The system grant belongs to the app and can be shared by profiles. */
internal class AutoExportFolder(
    context: Context,
    profileId: Long?,
    private val grants: AutoExportGrants = DocumentTreeGrants(context.contentResolver),
) : ExportFolder<Uri> {
    private val preferences = context.getSharedPreferences("auto_export_mp4", Context.MODE_PRIVATE)
    private val key = FOLDER_PREFIX + profileId.downloadOwnerKey
    private val nameKey = "name:" + profileId.downloadOwnerKey

    override val tree: Uri? get() = preferences.getString(key, null)?.let(Uri::parse)
    override val name: String get() = preferences.getString(nameKey, null).orEmpty()

    override fun hasAccess(uri: Uri): Boolean = grants.permissions(uri) == ACCESS

    override suspend fun select(uri: Uri?) = withContext(Dispatchers.IO) {
        val previous = synchronized(grantLock) {
            val old = tree
            if (uri == null) {
                preferences.edit {
                    remove(key)
                    remove(nameKey)
                }
            } else {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank())
                require(DocumentsContract.isTreeUri(uri))
                val missing = ACCESS and grants.permissions(uri).inv()
                try {
                    if (missing != 0) grants.take(uri, missing)
                    check(hasAccess(uri))
                    val name = grants.directoryName(uri)
                    val owned = preferences.getInt("grant:$uri", 0) or missing
                    preferences.edit {
                        putString(key, uri.toString())
                        putString(nameKey, name)
                        putInt("grant:$uri", owned)
                    }
                } catch (failure: Exception) {
                    if (missing != 0) runCatching { grants.release(uri, missing) }
                    throw failure
                }
            }
            old
        }
        // Stop publishing immediately, but retain access until the writer has removed its .part file.
        if (previous != null && previous != uri) withContext(NonCancellable) {
            autoExportMutex.withLock {
                synchronized(grantLock) {
                    val shared = preferences.all.any { (key, value) ->
                        key.startsWith(FOLDER_PREFIX) && value == previous.toString()
                    }
                    if (!shared) {
                        val owned = preferences.getInt("grant:$previous", 0)
                        if (owned != 0) runCatching { grants.release(previous, owned) }
                        preferences.edit { remove("grant:$previous") }
                    }
                }
            }
        }
    }
}
