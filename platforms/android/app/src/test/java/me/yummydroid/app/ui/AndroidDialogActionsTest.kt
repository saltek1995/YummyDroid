package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.ExportProblem
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.localizedString
import org.junit.After
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

class AndroidDialogActionsTest : RobolectricComposeFixture() {
    private val picker = DocumentPicker()
    private val reportUri = Uri.parse("content://reports.invalid/diagnostics")
    private val choice = OfflineExportChoice(42, "file:///missing/episode.mp4", 1024, "Episode 1.mp4")
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var clipboard: ClipboardManager

    @After
    fun stopRecording() {
        troubleshooting.record(false)
    }

    @Test
    fun savingFreezesTheReportWhileCopyingIncludesNewEventsAndClearErasesThem() {
        val saved = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(reportUri, saved)
        openDiagnostics()
        tap("Save report")
        picker.assertDocument("text/plain", "YummyDroid-diagnostics.txt")
        node("Copy report").assertIsNotEnabled()
        compose.runOnIdle {
            troubleshooting.observe(YummyDroidUiState(networkUnavailable = true))
            pressDialogBack()
        }
        node("Record events").assertIsOn()
        compose.runOnIdle { picker.finish(reportUri) }
        awaitText("Report saved")
        val heading = "YummyDroid ${androidBuildInfo.version}  ·  ${androidBuildInfo.system}"
        val snapshot = "$heading\n+00:00  Recording started"
        assertEquals(snapshot, saved.toString(Charsets.UTF_8.name()))

        tap("Copy report")
        awaitText("Report copied")
        val clip = compose.runOnIdle { checkNotNull(clipboard.primaryClip) }
        assertEquals("YummyDroid", clip.description.label.toString())
        val latest = troubleshooting.entries.last().line("Network unavailable")
        assertEquals("$snapshot\n$latest", clip.getItemAt(0).text.toString())
        tap("Clear")
        awaitText("No new events yet")
        node("Copy report").assertIsNotEnabled()
        node("Save report").assertIsNotEnabled()
        tap("Record events")
        node("Save report").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        node("Diagnostics").assertHasClickAction()
    }

    @Test
    fun diagnosticsCanRetryAfterCancellationPickerFailureAndDeniedWrite() {
        val attempts = AtomicInteger()
        shadowOf(app.contentResolver).registerOutputStreamSupplier(reportUri) {
            attempts.incrementAndGet()
            throw SecurityException("No write permission")
        }
        openDiagnostics()
        tap("Save report")
        compose.runOnIdle { picker.finish(null) }
        node("Copy report").assertIsEnabled()
        val failure = "Could not save the report. Try copying it."
        node(failure).assertDoesNotExist()
        picker.unavailable = true
        tap("Save report")
        awaitText(failure)
        picker.unavailable = false
        tap("Save report")
        node(failure).assertDoesNotExist()
        compose.runOnIdle { picker.finish(reportUri) }
        awaitText(failure)
        assertEquals(1, attempts.get())
        node("Report saved").assertDoesNotExist()
        node("Save report").assertIsEnabled()
        assertTrue(troubleshooting.entries.isNotEmpty())
    }

    @Test
    fun exportWaitsForOnePickerAndCancellationAllowsAnotherChoice() {
        val model = showExport()
        node("Export episode").performClick().performClick()
        picker.assertDocument("video/mp4", choice.name)
        assertEquals(1, picker.launches)
        compose.runOnIdle { picker.finish(null) }
        assertNull(model.status.value)
        picker.unavailable = true
        node("Export episode").performClick()
        assertEquals(2, picker.launches)
        assertExportError(model, ExportProblem.Picker, R.string.export_picker_error)
        picker.unavailable = false
        node("Export episode").performClick()
        assertEquals(3, picker.launches)
        compose.runOnIdle { picker.finish(null) }
        assertNull(model.status.value)
    }

    @Test
    fun aRevokedDocumentGrantReportsTheDestinationAndLeavesTheDownloadAlone() {
        val provider = Robolectric.buildContentProvider(RevokedDocument::class.java).create("exports.invalid").get()
        val destination = Uri.parse("content://exports.invalid/document/episode")
        val model = showExport()
        node("Export episode").performClick()
        compose.runOnIdle { picker.finish(destination) }
        assertExportError(model, ExportProblem.Destination, R.string.export_destination_error)
        assertEquals(destination to "rw", provider.request)
        assertFalse(provider.deleted)
    }

    @Test
    fun onlyAProgressDialogOffersCancelAndEachTerminalResultCanBeDismissed() {
        val model = showExport()
        compose.runOnIdle { model.status.value = OfflineExportStatus(choice.name, percent = 42) }
        awaitDisplayedText("42%")
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.42f, 0f..1f))).assertExists()
        node("Cancel").assertHasClickAction()
        compose.runOnIdle { model.status.value = OfflineExportStatus(choice.name) }
        awaitDisplayedText("Video saved")
        node("Cancel").assertDoesNotExist()
        dismissExport(model)
        for ((problem, label) in listOf(
            ExportProblem.Source to R.string.export_source_error,
            ExportProblem.Unsupported to R.string.export_format_error,
            ExportProblem.Incomplete to R.string.export_incomplete,
        )) {
            compose.runOnIdle { model.status.value = OfflineExportStatus(choice.name, problem = problem) }
            assertExportError(model, problem, label)
        }
    }

    private fun openDiagnostics() {
        setEnglishContent(LocalActivityResultRegistryOwner provides picker) {
            clipboard = checkNotNull(LocalContext.current.getSystemService(ClipboardManager::class.java))
            HelpDialog { error("Back must dismiss diagnostics before Help") }
        }
        tap("Diagnostics")
        node("Record events").assertIsOff()
        tap("Record events")
        awaitText("+00:00  Recording started")
    }

    private fun showExport(): OfflineExportViewModel {
        val model = OfflineExportViewModel()
        setEnglishContent(LocalActivityResultRegistryOwner provides picker) {
            OfflineExportHost(model) { export ->
                DialogActionButton("Export episode", { export(choice) })
            }
        }
        return model
    }

    private fun assertExportError(model: OfflineExportViewModel, problem: ExportProblem, label: Int) {
        awaitText(app.localizedString(label, ContentLanguage.English))
        assertEquals(OfflineExportStatus(choice.name, problem = problem), model.status.value)
        node(choice.name).assertExists()
        node("Video saved").assertDoesNotExist()
        node("Cancel").assertDoesNotExist()
        dismissExport(model)
    }

    private fun dismissExport(model: OfflineExportViewModel) {
        compose.runOnIdle { pressDialogBack() }
        node(choice.name).assertDoesNotExist()
        assertNull(model.status.value)
    }

    private fun node(text: String) = compose.onNodeWithText(text)
    private fun tap(text: String) = node(text).performScrollTo().performClick()

    private class DocumentPicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var unavailable = false
        var launches = 0
        private var code = 0
        private lateinit var intent: Intent

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launches++
            if (unavailable) throw ActivityNotFoundException()
            code = requestCode
            intent = contract.createIntent(RuntimeEnvironment.getApplication(), input)
        }

        fun assertDocument(type: String, title: String) {
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
            assertEquals(type, intent.type)
            assertEquals(title, intent.getStringExtra(Intent.EXTRA_TITLE))
        }

        fun finish(uri: Uri?) {
            val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            assertTrue(dispatchResult(code, result, Intent().setData(uri)))
        }
    }

    class RevokedDocument : ContentProvider() {
        var request: Pair<Uri, String>? = null
        var deleted = false

        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/mp4"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            request = uri to mode
            throw SecurityException("Write grant revoked")
        }

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor? = null

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deleted = true
            return 0
        }
    }
}
