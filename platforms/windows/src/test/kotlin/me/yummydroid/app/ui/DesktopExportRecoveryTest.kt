package me.yummydroid.app.ui

import java.awt.KeyboardFocusManager
import java.io.IOException
import java.nio.file.Files
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.AutoExportName
import me.yummydroid.app.exportOnce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopExportRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun backgroundRequestOpensTheConfiguredDirectoryPickerOnSwing() {
        val selected = temporary.newFolder("episodes")
        assertFalse(SwingUtilities.isEventDispatchThread())
        val result = chooseDesktopExportDirectory("Export MP4", temporary.root) { picker, owner ->
            assertTrue(SwingUtilities.isEventDispatchThread())
            assertSame(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow, owner)
            assertTrue(Files.isSameFile(temporary.root.toPath(), picker.currentDirectory.toPath()))
            assertEquals("Export MP4", picker.dialogTitle)
            assertEquals(JFileChooser.DIRECTORIES_ONLY, picker.fileSelectionMode)
            assertFalse(picker.isAcceptAllFileFilterUsed)
            picker.selectedFile = selected
            JFileChooser.APPROVE_OPTION
        }
        assertEquals(selected, result)
    }

    @Test
    fun cancelledPickerDiscardsItsHighlightedDirectoryAndAnEmptyApprovalFails() {
        val highlighted = temporary.newFolder("highlighted")
        SwingUtilities.invokeAndWait {
            val cancelled = chooseDesktopExportDirectory("Export", temporary.root) { picker, _ ->
                picker.selectedFile = highlighted
                JFileChooser.CANCEL_OPTION
            }
            assertNull(cancelled)
            assertFailsWith<IllegalStateException> {
                chooseDesktopExportDirectory("Export", temporary.root) { picker, _ ->
                    picker.selectedFile = null
                    JFileChooser.APPROVE_OPTION
                }
            }
        }
    }

    @Test
    fun pickerErrorReachesTheBackgroundCallerAndTheNextRequestCanSucceed() {
        val destination = temporary.newFolder("retry")
        val failure = assertFailsWith<Exception> {
            chooseDesktopExportDirectory("Export", temporary.root) { _, _ -> JFileChooser.ERROR_OPTION }
        }
        assertTrue((failure.cause ?: failure) is IOException)
        val result = chooseDesktopExportDirectory("Export", temporary.root) { picker, _ ->
            picker.selectedFile = destination
            JFileChooser.APPROVE_OPTION
        }
        assertEquals(destination, result)
    }

    @Test
    fun emptyOrTruncatedRecordingLeavesNoPartialExportAndCanBeRetried() = runBlocking {
        val folder = DesktopExportFolder(null, null)
        val destination = temporary.newFolder("exports")
        val documents = folder.documents(destination)
        val source = temporary.newFile("recording.mp4")
        val name = AutoExportName("Episode [42].mp4", " [42].mp4")
        suspend fun export(current: () -> Boolean) {
            documents.exportOnce(name, { true }) { part -> folder.copy(source, part, current) }
        }

        assertFailsWith<IOException> { export { true } }
        assertTrue(destination.listFiles()!!.isEmpty())

        source.writeText("complete recording")
        assertFailsWith<IOException> {
            export {
                // The copy has measured the source but has not read its first buffer yet.
                if (source.length() > 1L) source.writeText("x")
                true
            }
        }
        assertEquals("x", source.readText())
        assertTrue(destination.listFiles()!!.isEmpty())

        source.writeText("restored recording")
        export { true }
        val saved = destination.listFiles()!!.single()
        assertEquals(name.name, saved.name)
        assertEquals("restored recording", saved.readText())
    }

    @Test
    fun copyRejectsAReusedPartialFileBeforeOverwritingItsContents() = runBlocking {
        val folder = DesktopExportFolder(null, 7L)
        val source = temporary.newFile("recording.mp4").apply { writeText("download") }
        val part = temporary.newFile("existing.part").apply { writeText("previous attempt") }
        assertFailsWith<IOException> { folder.copy(source, part) { true } }
        assertEquals("previous attempt", part.readText())
        assertEquals("download", source.readText())
    }
}
