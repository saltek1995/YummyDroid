package me.yummydroid.app.ui

import java.io.IOException
import java.util.prefs.AbstractPreferences
import kotlin.test.assertFailsWith
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.AutoExportName
import me.yummydroid.app.exportOnce
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopExportFolderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val name = AutoExportName("Episode [abc].mp4", " [abc].mp4")

    @Test
    fun guestAndViewerRestoreOnlyTheirOwnSelection() = runBlocking {
        val store = MemoryPreferences()
        val guest = temporary.newFolder("guest")
        val viewer = temporary.newFolder("viewer")
        DesktopExportFolder(store, null).select(guest)
        DesktopExportFolder(store, 7L).select(viewer)
        assertNull(DesktopExportFolder(store, 8L).tree)
        val restored = DesktopExportFolder(store, 7L)
        assertEquals(viewer, restored.tree)
        assertEquals(viewer.name, restored.name)
        assertFailsWith<IllegalArgumentException> { restored.select(temporary.newFile()) }
        assertFailsWith<IllegalArgumentException> { restored.select(temporary.root.resolve("missing")) }
        assertEquals(viewer, restored.tree)
        restored.select(null)
        assertNull(DesktopExportFolder(store, 7L).tree)
        assertEquals(guest, DesktopExportFolder(store, null).tree)
    }

    @Test
    fun copiesViaPartialFileAndKeepsExportsWhenDisabled() = runBlocking {
        val folder = DesktopExportFolder(null, null)
        val target = temporary.newFolder()
        folder.select(target)
        val documents = folder.documents(checkNotNull(folder.tree))
        val source = temporary.newFile().apply { writeBytes(ByteArray(600_000) { it.toByte() }) }
        documents.exportOnce(name, { true }) { part ->
            folder.copy(source, part) { true }
            assertEquals("part", target.listFiles()!!.single().extension)
        }
        assertTrue(documents.contains(name.suffix.uppercase()))
        documents.exportOnce(name, { true }) { error("Repeated export") }
        folder.select(null)
        assertNull(folder.tree)
        val saved = target.listFiles()!!.single()
        assertEquals(name.name, saved.name)
        assertArrayEquals(source.readBytes(), saved.readBytes())
    }

    @Test
    fun publicationCannotReplaceAnExistingFile() {
        val target = temporary.newFolder()
        val documents = DesktopExportFolder(null, null).documents(target)
        val part = documents.createTemporary()
        val existing = target.resolve(name.name).apply { writeText("original") }
        assertFailsWith<IOException> { documents.publish(part, name.name) }
        assertEquals("original", existing.readText())
        assertTrue(documents.delete(part))
    }

    @Test
    fun staleOwnerAndCancellationRemoveThePartialFile() = runBlocking {
        val folder = DesktopExportFolder(null, 7L)
        val target = temporary.newFolder()
        val documents = folder.documents(target)
        val source = temporary.newFile().apply { writeBytes(ByteArray(600_000)) }
        assertFailsWith<IOException> {
            documents.exportOnce(name, { true }) { part ->
                var checks = 0
                folder.copy(source, part) { ++checks == 1 }
            }
        }
        assertTrue(target.listFiles()!!.isEmpty())
        val job = launch {
            documents.exportOnce(name, { true }) { part ->
                folder.copy(source, part) { cancel(); true }
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(target.listFiles()!!.isEmpty())
        assertEquals(600_000L, source.length())
    }

    private class MemoryPreferences : AbstractPreferences(null, "") {
        private val values = mutableMapOf<String, String>()

        override fun getSpi(key: String) = values[key]
        override fun putSpi(key: String, value: String) { values[key] = value }
        override fun removeSpi(key: String) { values.remove(key) }
        override fun keysSpi() = values.keys.toTypedArray()
        override fun childrenNamesSpi() = emptyArray<String>()
        override fun childSpi(name: String): AbstractPreferences = error("Unexpected child $name")
        override fun removeNodeSpi() = values.clear()
        override fun syncSpi() = Unit
        override fun flushSpi() = Unit
    }
}
