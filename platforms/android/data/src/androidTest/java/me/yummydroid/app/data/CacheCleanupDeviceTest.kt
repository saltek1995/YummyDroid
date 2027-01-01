package me.yummydroid.app.data

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CacheCleanupDeviceTest {
    @Test
    fun cleanupRemovesLinksWithoutFollowingThemOutsideTheCache() = withDirectories { root, outside ->
        val content = outside.resolve("saved").apply { writeText("keep") }
        val nested = root.resolve("nested").apply { mkdir() }
        val managed = root.resolve("managed").apply { mkdir() }
        managed.resolve("new").writeText("new")
        nested.resolve("expired").writeText("old")
        Os.symlink(outside.path, nested.resolve("link").path)
        Os.symlink(outside.resolve("missing").path, root.resolve("dangling").path)
        root.clearCacheChildren(setOf(managed))
        assertEquals("keep", content.readText())
        assertEquals("new", managed.resolve("new").readText())
        assertEquals(listOf(managed), root.listFiles()!!.toList())
    }

    @Test
    fun cleanupRefusesALinkInPlaceOfTheCacheDirectory() = withDirectories { root, outside ->
        val content = outside.resolve("saved").apply { writeText("keep") }
        val link = root.resolve("link")
        Os.symlink(outside.path, link.path)
        assertThrows(IOException::class.java) { link.clearCacheChildren() }
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals("keep", content.readText())
    }

    private fun withDirectories(test: (File, File) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val fixture = Files.createTempDirectory(cache.toPath(), "cleanup-").toFile()
        val root = fixture.resolve("cache").apply { check(mkdir()) }
        val outside = fixture.resolve("other").apply { check(mkdir()) }
        try {
            test(root, outside)
        } finally {
            // Only our private fixture is removed. Unlink test entries before recursive cleanup.
            root.resolve("link").delete()
            root.resolve("nested/link").delete()
            root.resolve("dangling").delete()
            fixture.deleteRecursively()
        }
    }
}
