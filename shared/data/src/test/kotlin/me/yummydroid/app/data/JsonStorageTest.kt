package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class JsonStorageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun successiveWritesReplaceTheDocumentWithoutLeavingTemporaryFiles() {
        val target = folder.root.resolve("viewer/state.json")
        target.writeJson(listOf(1, 2))
        target.writeJson(listOf(3))

        assertEquals(listOf(3), target.readJsonOrNull<List<Int>>())
        assertEquals(listOf(target.name), target.parentFile.list()!!.toList())
    }

    @Test
    fun transientWindowsDenialRetriesTheSameDocumentWithoutRemovingThePreviousOne() {
        val target = folder.newFile("state.json").apply { writeText("original") }
        val source = folder.newFile("staged").apply { writeText("updated") }
        var attempts = 0
        val staged = object : File(source.path) {
            override fun toPath(): Path {
                assertEquals("original", target.readText())
                if (++attempts == 1) throw AccessDeniedException(path)
                return super.toPath()
            }
        }

        if (File.separatorChar != '\\') {
            assertFailsWith<AccessDeniedException> { target.replaceAtomicallyWith(staged) }
            assertEquals(1, attempts)
            assertEquals("original", target.readText())
            assertEquals("updated", source.readText())
            return
        }
        target.replaceAtomicallyWith(staged)
        assertEquals(2, attempts)
        assertEquals("updated", target.readText())
        assertFalse(source.exists())
    }

    @Test
    fun failedReplacementRemovesOnlyTheTemporaryFile() {
        val target = folder.newFolder("state.json")
        val original = target.resolve("original").apply { writeText("keep") }

        assertFailsWith<IOException> { target.writeTextAtomically("replacement") }

        assertEquals("keep", original.readText())
        assertEquals(listOf(target.name), folder.root.list()!!.toList())
    }
}
