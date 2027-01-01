package me.yummydroid.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.core.os.BundleCompat
import java.io.File
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.withOfflineFile
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AutoExportLifecycleTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val tree = DocumentsContract.buildTreeDocumentUri("test.files", "movies")
    private lateinit var provider: ExportDocumentsProvider
    private val video = downloadPlanTestVideo(3L, "player", "voice", "1", 720).withOfflineFile(
        OfflineVideoFile("file:///offline/100/3_720p.mp4", bytes = 400_000),
    )

    @Before
    fun clearAutoExportSelection() {
        context.getSharedPreferences("auto_export_mp4", 0).edit().clear().commit()
        provider = Robolectric.buildContentProvider(ExportDocumentsProvider::class.java).create("test.files").get()
    }

    @Test
    fun pausedTaskDoesNotStartAutoExportOrResolveEpisodeTitle() = runBlocking {
        val queue = DownloadCenterController(profileId = 41L)
        val id = queue.addTask(DownloadTaskRequest(video.animeId, video.id, "Title", "Episode 1"))
        queue.requestPause(id)
        selectTree()

        assertNull(autoExportDownload(context, queue, id, video.animeId, "Title", video) {
            error("paused work must not resolve episode title")
        })
    }

    @Test
    fun retiredQueueDoesNotStartAutoExportForCompletedTask() = runBlocking {
        val queue = completedQueue()
        val id = queue.state.value.tasks.single().id
        queue.retire()
        selectTree()

        assertNull(autoExportDownload(context, queue, id, video.animeId, "Title", video) {
            error("retired queue must not resolve episode title")
        })
    }

    @Test
    fun duplicateFileIsDetectedCaseInsensitivelyBeforeCreatingTemporaryDocument() = runBlocking {
        grantTree()
        val file = requireNotNull(video.offlineFiles.single())
        val suffix = autoExportName(video.animeId, "Title", "Episode 1", file).suffix
        provider.children += "already${suffix.uppercase()}"
        val queue = completedQueue()
        val id = queue.state.value.tasks.single().id

        assertNull(autoExportDownload(context, queue, id, video.animeId, "Title", video) { "Episode 1" })
        assertEquals(0, provider.created)
    }

    @Test
    fun incompleteDirectoryListingReturnsWarningWithoutCreatingDocument() = runBlocking {
        grantTree()
        provider.loading = true
        val queue = completedQueue()
        val id = queue.state.value.tasks.single().id

        val result = autoExportDownload(context, queue, id, video.animeId, "Title", video) { "Episode 1" }

        assertEquals(R.string.auto_export_failed, result)
        assertEquals(0, provider.created)
    }

    @Test
    fun outputOpenFailureDeletesTemporaryDocument() = runBlocking {
        grantTree()
        provider.failOpen = true
        val queue = completedQueue()
        val id = queue.state.value.tasks.single().id

        val result = autoExportDownload(context, queue, id, video.animeId, "Title", video) { "Episode 1" }

        assertEquals(R.string.auto_export_failed, result)
        assertEquals(1, provider.created)
        assertEquals(1, provider.deleted)
    }

    private fun completedQueue(): DownloadCenterController {
        val queue = DownloadCenterController(profileId = 41L)
        val id = queue.addTask(DownloadTaskRequest(video.animeId, video.id, "Title", "Episode 1"))
        queue.updateTask(id, DownloadTaskUpdate(state = DownloadTaskState.Completed))
        return queue
    }

    private fun selectTree() {
        context.getSharedPreferences("auto_export_mp4", 0).edit()
            .putString("folder:profile_41", tree.toString())
            .commit()
    }

    private fun grantTree() {
        selectTree()
        context.contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }

    class ExportDocumentsProvider : ContentProvider() {
        val children = mutableListOf<String>()
        var loading = false
        var failOpen = false
        var created = 0
        var deleted = 0
        private val files = mutableMapOf<Uri, File>()

        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor = MatrixCursor(projection ?: CHILD_COLUMNS).apply {
            children.forEach { child -> addRow(arrayOf<Any?>(child)) }
            setExtras(Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, loading) })
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
            CREATE_DOCUMENT -> {
                val uri = DocumentsContract.buildDocumentUriUsingTree(
                    DocumentsContract.buildTreeDocumentUri("test.files", "movies"), "created-${++created}",
                )
                files[uri] = File.createTempFile("auto-export-test", ".part")
                Bundle().apply { putParcelable(EXTRA_URI, uri) }
            }
            RENAME_DOCUMENT -> {
                val uri = extras?.let { BundleCompat.getParcelable(it, EXTRA_URI, Uri::class.java) }
                children += extras?.getString(EXTRA_DISPLAY_NAME).orEmpty()
                Bundle().apply { putParcelable(EXTRA_URI, uri) }
            }
            DELETE_DOCUMENT -> {
                val uri = extras?.let { BundleCompat.getParcelable(it, EXTRA_URI, Uri::class.java) }
                files.remove(uri)?.delete()
                deleted++
                null
            }
            else -> null
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (failOpen) throw SecurityException("test output denied")
            return ParcelFileDescriptor.open(requireNotNull(files[uri]), ParcelFileDescriptor.MODE_READ_WRITE)
        }

        override fun insert(uri: Uri, values: ContentValues?) = error("not used")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 1

        private companion object {
            const val CREATE_DOCUMENT = "android:createDocument"
            const val RENAME_DOCUMENT = "android:renameDocument"
            const val DELETE_DOCUMENT = "android:deleteDocument"
            const val EXTRA_URI = "uri"
            const val EXTRA_DISPLAY_NAME = "displayName"
            val CHILD_COLUMNS = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        }
    }
}
