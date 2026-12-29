package me.yummydroid.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.util.UUID
import me.yummydroid.app.data.VideoVariant

private class TreeDocuments(
    private val resolver: ContentResolver,
    private val tree: Uri,
) : AutoExportDocuments<Uri> {
    override fun contains(suffix: String): Boolean {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME)
        return checkNotNull(resolver.query(children, columns, null, null, null)).use { cursor ->
            // A partial directory listing cannot rule out a previous successful export.
            check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
            while (cursor.moveToNext()) {
                if (cursor.getString(0).orEmpty().endsWith(suffix, ignoreCase = true)) return@use true
            }
            false
        }
    }

    override fun createTemporary(): Uri = checkNotNull(
        DocumentsContract.createDocument(
            resolver, tree.treeDirectory(), "application/octet-stream", "YummyDroid-${UUID.randomUUID()}.part",
        ),
    )

    override fun publish(temporary: Uri, name: String) {
        checkNotNull(DocumentsContract.renameDocument(resolver, temporary, name))
    }

    override fun delete(temporary: Uri): Boolean = DocumentsContract.deleteDocument(resolver, temporary)
}

/** Runs only after the repository confirms a download, outside the transfer's network permit. */
internal suspend fun autoExportDownload(
    context: Context,
    queue: DownloadCenterController,
    taskId: Long,
    animeId: Long,
    title: String,
    video: VideoVariant,
    episodeTitle: () -> String,
): Int? {
    // A completed row may already have been evicted from a large queue.
    return exportCompletedDownload(
        folder = AutoExportFolder(context, queue.profileId),
        title = title, video = video, episodeTitle = episodeTitle,
        active = {
            !queue.retired && !queue.isStopRequested(taskId) &&
                (queue.task(taskId)?.state ?: DownloadTaskState.Completed) == DownloadTaskState.Completed
        },
        documents = { TreeDocuments(context.contentResolver, it) },
    ) { file, temporary, current ->
        writeOfflineDocument(context, animeId, file, temporary, progress = {
            if (!current()) throw ExportFailure(ExportProblem.Destination)
        })
    }
}
