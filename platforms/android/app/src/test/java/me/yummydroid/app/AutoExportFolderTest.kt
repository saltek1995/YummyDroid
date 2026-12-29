package me.yummydroid.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.withOfflineFile
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AutoExportFolderTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val grants = FakeGrants()
    private val movies = DocumentsContract.buildTreeDocumentUri("test.files", "movies")
    private val other = DocumentsContract.buildTreeDocumentUri("test.files", "other")

    @Test
    fun optInSurvivesReopeningAndIsIndependentForEveryProfileIncludingGuest() = runBlocking {
        val first = AutoExportFolder(context, 41L, grants)
        val second = AutoExportFolder(context, 42L, grants)
        val guest = AutoExportFolder(context, null, grants)
        assertNull(first.tree)
        first.select(movies)
        assertEquals(movies, AutoExportFolder(context, 41L, grants).tree)
        assertNull(second.tree)
        assertNull(guest.tree)
        second.select(movies)
        first.select(other)
        assertTrue(second.hasAccess(movies))
        assertEquals("other", first.name)
        second.select(null)
        assertFalse(second.hasAccess(movies))
        assertTrue(first.hasAccess(other))
        assertNull(AutoExportFolder(context, 42L, grants).tree)
    }

    @Test
    fun invalidOrTransientGrantLeavesExistingFolderIntactAndReleasesOnlyNewAccess() = runBlocking {
        val folder = AutoExportFolder(context, 41L, grants)
        folder.select(movies)
        assertFailsWith<IllegalArgumentException> { folder.select(Uri.parse("file:///private/movies")) }
        grants.persist = false
        assertFailsWith<IllegalStateException> { folder.select(other) }
        grants.persist = true
        grants.allowCreate = false
        assertFailsWith<IllegalStateException> { folder.select(other) }
        assertEquals(movies, folder.tree)
        assertEquals(0, grants.permissions(other))
        assertTrue(folder.hasAccess(movies))
    }

    @Test
    fun disablingExportRetainsAReadGrantAcquiredElsewhere() = runBlocking {
        val folder = AutoExportFolder(context, null, grants)
        grants.take(movies, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        folder.select(movies)
        assertTrue(folder.hasAccess(movies))
        folder.select(null)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, grants.permissions(movies))
        assertNull(folder.tree)
    }

    @Test
    fun onlyFinishedWorkForTheEnabledOwnerCanReachTheFolder() = runBlocking {
        val queue = DownloadCenterController(profileId = 41L)
        val id = queue.addTask(DownloadTaskRequest(100L, 3L, "Title", "Episode 1"))
        val download = downloadPlanTestVideo(3L, "player", "voice", "1", 720).withOfflineFile(
            OfflineVideoFile("file:///offline/100/3_720p.mp4", bytes = 400_000),
        )
        suspend fun export() = autoExportDownload(context, queue, id, 100L, "Title", download) { "Episode 1" }
        AutoExportFolder(context, 42L, grants).select(movies)
        assertNull(export())
        queue.updateTask(id, DownloadTaskUpdate(state = DownloadTaskState.Completed))
        assertNull(export())
        // A fake grant in preferences cannot authorize the real ContentResolver.
        AutoExportFolder(context, 41L, grants).select(movies)
        assertEquals(R.string.auto_export_folder_error, export())
        assertEquals(DownloadTaskState.Completed, queue.task(id)?.state)
        queue.retire()
        assertNull(export())
    }

    private class FakeGrants : AutoExportGrants {
        private val saved = mutableMapOf<Uri, Int>()
        var persist = true
        var allowCreate = true
        override fun permissions(uri: Uri): Int = saved[uri] ?: 0
        override fun take(uri: Uri, flags: Int) {
            if (persist) saved[uri] = permissions(uri) or flags
        }
        override fun release(uri: Uri, flags: Int) {
            saved[uri] = permissions(uri) and flags.inv()
        }
        override fun directoryName(uri: Uri): String {
            check(allowCreate)
            return DocumentsContract.getTreeDocumentId(uri)
        }
    }
}
