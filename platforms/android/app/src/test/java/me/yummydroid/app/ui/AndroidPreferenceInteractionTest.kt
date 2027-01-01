package me.yummydroid.app.ui

import android.app.Activity
import android.app.appfunctions.AppFunctionManager
import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.ConnectivityManager
import android.net.Uri
import android.os.OutcomeReceiver
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.edit
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.Executor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.APP_FUNCTION_CONTINUE
import me.yummydroid.app.AppFunctionHistory
import me.yummydroid.app.AutoExportFolder
import me.yummydroid.app.BuildConfig
import me.yummydroid.app.DownloadCenter
import me.yummydroid.app.UpdatePrefetchWorker
import me.yummydroid.app.updatePrefetchPreference
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowServiceManager
import org.robolectric.shadows.ShadowToast

@Config(qualifiers = "w360dp-h720dp-mdpi")
class AndroidPreferenceInteractionTest : RobolectricComposeFixture() {
    private val app get() = RuntimeEnvironment.getApplication()
    private val picker = TreePicker()
    private val export = "Automatically export new downloads to MP4"
    private val assistants = "System assistants"

    @Test
    fun guestCanCancelOrRejectAReplacementWithoutLosingAccessToTheSelectedFolder() {
        showExport()
        val folder = AutoExportFolder(app, null)
        val movies = tree("Movies")
        val toggle = compose.onNodeWithText(export)
        toggle.assertIsOff().performClick()
        toggle.performClick()
        assertNull(picker.initialFolders.single())
        compose.runOnIdle { picker.finish(movies) }
        awaitDisplayedText("Movies")
        toggle.assertIsOn()
        assertTrue(folder.hasAccess(movies))

        val change = compose.onNodeWithText("MP4 folder")
        change.performClick()
        assertEquals(movies, picker.initialFolders.last())
        compose.runOnIdle { picker.finish(null) }
        compose.onNodeWithText("Movies").assertIsDisplayed()
        assertEquals(movies, folder.tree)

        val readOnly = tree("Read-only")
        change.performClick()
        compose.runOnIdle { picker.finish(readOnly) }
        awaitDisplayedText("Permanent access to this folder is unavailable. Choose a writable folder.")
        assertEquals(movies, folder.tree)
        assertTrue(folder.hasAccess(movies))
        assertFalse(folder.hasAccess(readOnly))
        toggle.performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("MP4 folder").fetchSemanticsNodes().isEmpty() }
        toggle.assertIsOff()
        assertNull(folder.tree)
        assertFalse(folder.hasAccess(movies))
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun tvPickerRetriesAfterLaunchFailureAndIgnoresGuestResultAfterViewerChange() {
        val mode = showExport()
        val viewer = AutoExportFolder(app, 42L)
        val saved = tree("Series")
        runBlocking { viewer.select(saved) }
        val toggle = compose.onNodeWithText(export)
        picker.unavailable = true
        compose.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        toggle.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        toggle.performKeyInput { pressKey(Key.Enter) }
        awaitDisplayedText("The document picker is unavailable. Install or enable a file manager that supports saving documents.")
        picker.unavailable = false
        toggle.performClick()
        assertEquals(2, picker.initialFolders.size)

        compose.runOnIdle { DownloadCenter.switchAccount(app, 42L) }
        awaitDisplayedText("Series")
        compose.runOnIdle { picker.finish(tree("Guest")) }
        compose.onNodeWithText("MP4 folder").performClick()
        assertEquals(listOf(null, null, saved), picker.initialFolders)
        compose.runOnIdle { picker.finish(null) }
        assertEquals(saved, viewer.tree)
        assertNull(AutoExportFolder(app, null).tree)
        assertFalse(viewer.hasAccess(tree("Guest")))
    }

    @Test
    fun offlineAboutRestoresThePrefetchChoiceAfterBackAndCancelsScheduledWorkOnOptOut() {
        shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java))).clearAllNetworks()
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val visible = mutableStateOf(true)
        setEnglishContent {
            if (visible.value) AboutAppDialog(
                autoCheckUpdates = false,
                onAutoCheckChange = { error("Unexpected startup preference change") },
                onCheckForUpdates = null,
                onDismiss = { visible.value = false },
            )
        }
        val toggle = compose.onNodeWithText("Download updates in advance")
        if (BuildConfig.UI_PREVIEW) {
            toggle.assertDoesNotExist()
            return
        }
        compose.onNodeWithText("Go online to check for updates", substring = true).performScrollTo().assertIsDisplayed()
        toggle.performScrollTo().assertIsOff().performClick().assertIsOn()
        assertTrue(app.updatePrefetchPreference().enabled)
        val work = prefetchWork().single { !it.state.isFinished }
        assertEquals(WorkInfo.State.ENQUEUED, work.state)
        assertEquals(NetworkType.UNMETERED, work.constraints.requiredNetworkType)
        assertTrue(work.constraints.requiresStorageNotLow())

        compose.runOnIdle { pressDialogBack() }
        toggle.assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        toggle.performScrollTo().assertIsOn().performClick().assertIsOff()
        assertFalse(app.updatePrefetchPreference().enabled)
        assertEquals(WorkInfo.State.CANCELLED, prefetchWork().single { it.id == work.id }.state)
    }

    @Test
    @Config(sdk = [36], shadows = [AssistantRequests::class])
    fun assistantConsentWaitsForConfirmationButIsWithdrawnBeforeTheSystemReplies() {
        val requests = showAssistants()
        val history = AppFunctionHistory(app)
        val toggle = compose.onNodeWithText(assistants)
        toggle.assertIsOff().performClick().assertIsNotEnabled()
        assertEquals(AppFunctionManager.APP_FUNCTION_STATE_ENABLED, requests.state)
        assertFalse(history.enabledFor(0L))
        requests.finish()
        toggle.assertIsEnabled().assertIsOn()
        assertTrue(history.enabledFor(0L))

        toggle.performClick().assertIsNotEnabled().assertIsOff()
        assertEquals(AppFunctionManager.APP_FUNCTION_STATE_DISABLED, requests.state)
        assertFalse(history.enabledFor(0L))
        requests.finish(SecurityException("Access denied"))
        toggle.assertIsEnabled().assertIsOff()
        assertEquals("Could not update Android assistant access", ShadowToast.getTextOfLatestToast())
        assertFalse(history.enabledFor(0L))
    }

    @Test
    @Config(sdk = [36], shadows = [AssistantRequests::class], qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun assistantServiceFailureAllowsRetryAndLateGuestApprovalCannotGrantAnotherViewerAccess() {
        val requests = showAssistants()
        val toggle = compose.onNodeWithText(assistants)
        requests.unavailable = true
        toggle.performClick().assertIsEnabled().assertIsOff()
        assertEquals("Could not update Android assistant access", ShadowToast.getTextOfLatestToast())
        requests.unavailable = false
        toggle.performClick().assertIsNotEnabled()
        app.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).edit {
            putLong("profile_id", 9L)
            putString("profile_nickname", "Nine")
        }
        requests.finish()
        toggle.assertIsEnabled().assertIsOff()
        assertEquals(2, ShadowToast.shownToastCount())
        val history = AppFunctionHistory(app)
        assertEquals(9L, history.viewer())
        assertFalse(history.enabledFor(0L))
        assertFalse(history.enabledFor(9L))
    }

    private fun prefetchWork(): List<WorkInfo> {
        val query = WorkManager.getInstance(app).getWorkInfosByTag(UpdatePrefetchWorker::class.java.name)
        compose.waitUntil(5_000) { query.isDone }
        return query.get()
    }

    private fun showAssistants(): AssistantRequests {
        ShadowServiceManager.setServiceAvailability(Context.APP_FUNCTION_SERVICE, true)
        val manager = checkNotNull(app.getSystemService(AppFunctionManager::class.java))
        setEnglishContent { AppFunctionHistorySetting() }
        awaitDisplayedText(assistants)
        return Shadow.extract(manager)
    }

    @Implements(AppFunctionManager::class)
    class AssistantRequests {
        var state: Int? = null
        var unavailable = false
        private var reply: ((Exception?) -> Unit)? = null

        @Implementation
        fun setAppFunctionEnabled(id: String, state: Int, executor: Executor, receiver: OutcomeReceiver<Void?, Exception>) {
            assertEquals(APP_FUNCTION_CONTINUE, id)
            assertNull(reply)
            if (unavailable) throw SecurityException("Service unavailable")
            this.state = state
            reply = { error ->
                executor.execute { if (error == null) receiver.onResult(null) else receiver.onError(error) }
            }
        }

        fun finish(error: Exception? = null) {
            checkNotNull(reply)(error)
            reply = null
        }
    }

    private fun tree(name: String): Uri = DocumentsContract.buildTreeDocumentUri("exports.invalid", name)

    private fun showExport(): InputModeManager {
        Robolectric.buildContentProvider(ExportProvider::class.java).create("exports.invalid")
        DownloadCenter.switchAccount(app, null)
        lateinit var mode: InputModeManager
        setEnglishContent(LocalActivityResultRegistryOwner provides picker) {
            mode = LocalInputModeManager.current
            Column { AutoExportSettings() }
        }
        awaitDisplayedText(export)
        return mode
    }

    private class TreePicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        val initialFolders = mutableListOf<Uri?>()
        var unavailable = false
        private var code = 0

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val intent = contract.createIntent(RuntimeEnvironment.getApplication(), input)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
            initialFolders += intent.getParcelableExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri::class.java)
            if (unavailable) throw ActivityNotFoundException()
            code = requestCode
        }

        fun finish(uri: Uri?) {
            val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            assertTrue(dispatchResult(code, result, Intent().setData(uri)))
        }
    }

    class ExportProvider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = Document.MIME_TYPE_DIR
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor = MatrixCursor(checkNotNull(projection)).apply {
            val name = DocumentsContract.getDocumentId(uri)
            val flags = if (name == "Read-only") 0 else Document.FLAG_DIR_SUPPORTS_CREATE
            addRow(arrayOf<Any>(Document.MIME_TYPE_DIR, flags, name))
        }

        override fun insert(uri: Uri, values: ContentValues?) = error("Unexpected insert")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
