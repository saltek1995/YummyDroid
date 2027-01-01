package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ExportFolder
import me.yummydroid.app.R

class DesktopStorageActionsTest {
    @Test
    fun cacheWaitsForSizeAndKeepsTheDialogOpenDuringClearAndRetry() {
        val size = CompletableDeferred<String>()
        val firstClear = CompletableDeferred<Unit>()
        var attempts = 0
        var dismissed = 0
        val cache = SettingsMenu.ImageCache(size = { size.await() }, clear = {
            if (++attempts == 1) firstClear.await()
        })
        withSettingsWindow({ ImageCacheSettings("Кэш", cache) { dismissed++ } }) {
            assertTrue(shows(R.string.settings_cache_computing))
            assertTrue(disabled(R.string.ui_clear_cache))
            size.complete("12 МБ")
            settle()
            assertTrue(shows("Кэш изображений занимает 12 МБ."))
            activate(R.string.ui_clear_cache)
            assertEquals(1, attempts)
            assertTrue(disabled(R.string.ui_cancel))
            assertTrue(disabled(R.string.ui_clear_cache))
            press(Key.Escape)
            assertEquals(0, dismissed)

            firstClear.completeExceptionally(IOException("Busy"))
            settle()
            assertTrue(shows(R.string.settings_cache_clear_failed))
            activate(R.string.ui_clear_cache)
            assertEquals(2, attempts)
            assertTrue(shows(R.string.settings_cache_cleared))
            assertFalse(shows(R.string.settings_cache_clear_failed))
            assertFalse(shows(R.string.ui_clear_cache))
            focus(action(R.string.ui_done))
            press(Key.Enter)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun aFailedSizeReadStillAllowsCancellationWithoutClearing() {
        var dismissed = false
        var cleared = false
        val cache = SettingsMenu.ImageCache(size = { throw IOException("Unreadable") }, clear = { cleared = true })
        withSettingsWindow({ ImageCacheSettings("Кэш", cache) { dismissed = true } }) {
            assertTrue(shows(R.string.settings_cache_size_failed))
            assertTrue(shows(R.string.ui_clear_cache))
            assertFalse(disabled(R.string.ui_clear_cache))
            focus(action(R.string.ui_cancel))
            press(Key.Enter)
            assertTrue(dismissed)
            assertFalse(cleared)
        }
    }

    @Test
    fun folderCancellationAndLatePickerResultsCannotReplaceTheCurrentDestination() {
        val folder = TestFolder("Original")
        withSettingsWindow({ folder.Controls() }) {
            assertTrue(shows("Original"))
            activate(R.string.auto_export_folder)
            assertEquals("Original", folder.opened.single())
            folder.result(null)
            settle()
            assertTrue(shows("Original"))
            assertTrue(folder.changes.isEmpty())

            activate(R.string.auto_export_folder)
            folder.current = false
            folder.result("Stale")
            settle()
            activate(R.string.auto_export_folder)
            activate(R.string.auto_export_mp4)
            assertEquals(2, folder.opened.size)
            assertTrue(folder.changes.isEmpty())
            assertEquals("Original", folder.tree)
            assertTrue(shows("Original"))
        }
    }

    @Test
    fun lostFolderAccessCanBeRepairedAndDisablingDoesNotOpenThePicker() {
        val folder = TestFolder("Expired")
        withSettingsWindow({ folder.Controls() }) {
            withTimeout(5_000) {
                while (!shows(R.string.auto_export_folder_error)) {
                    delay(5)
                    settle()
                }
            }
            activate(R.string.auto_export_folder)
            folder.result("Writable")
            settle()
            assertFalse(shows(R.string.auto_export_folder_error))
            assertTrue(shows("Writable"))
            activate(R.string.auto_export_mp4)
            assertFalse(shows(R.string.auto_export_folder))
            assertNull(folder.tree)
            assertEquals(listOf("Writable", null), folder.changes)
            assertEquals("Expired", folder.opened.single())
        }
    }

    @Test
    fun enablingExportRequiresAnAccessibleSelectionAndSurvivesPickerFailure() {
        val folder = TestFolder(null)
        withSettingsWindow({ folder.Controls() }) {
            assertFalse(shows(R.string.auto_export_folder))
            folder.pickerUnavailable = true
            activate(R.string.auto_export_mp4)
            assertTrue(shows(R.string.export_picker_error))
            assertNull(folder.tree)
            folder.pickerUnavailable = false
            activate(R.string.auto_export_mp4)
            folder.result("Denied")
            settle()
            assertTrue(shows(R.string.auto_export_folder_error))
            assertNull(folder.tree)
            assertFalse(shows(R.string.auto_export_folder))
            activate(R.string.auto_export_mp4)
            folder.result("Writable")
            settle()
            assertFalse(shows(R.string.auto_export_folder_error))
            assertTrue(shows("Writable"))
            assertEquals("Writable", folder.changes.single())
        }
    }

    private class TestFolder(override var tree: String?) : ExportFolder<String> {
        override val name get() = tree.orEmpty()
        val changes = mutableListOf<String?>()
        val opened = mutableListOf<String?>()
        var current = true
        var pickerUnavailable = false
        lateinit var result: (String?) -> Unit

        override fun hasAccess(uri: String) = uri != "Expired" && uri != "Denied"

        override suspend fun select(uri: String?) {
            if (uri != null && !hasAccess(uri)) throw SecurityException("No permission")
            changes += uri
            tree = uri
        }

        @Composable
        fun Controls() {
            Column {
                ClientAutoExportSettings(this@TestFolder, { current }) { onResult ->
                    { initial ->
                        if (pickerUnavailable) throw IOException("No picker")
                        opened += initial
                        result = onResult
                    }
                }
            }
        }
    }
}
