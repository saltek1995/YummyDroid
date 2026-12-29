package me.yummydroid.app.ui

import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertTrue
import me.yummydroid.app.data.YummyAnimeApi

class DesktopBytecodeTest {
    // Load every generated screen without running initializers. An invalid Compose method may
    // otherwise go undetected until the first visit to a rarely used dialog in a packaged build.
    @Test
    fun allApplicationClassesCanBeLoadedAndLinked() {
        assertLinked(DesktopState::class.java)
    }

    @Test
    fun sharedDataLinksOnJvmWithoutAnAndroidRuntime() {
        assertLinked(YummyAnimeApi::class.java)
    }

    private fun assertLinked(host: Class<*>) {
        val code = File(host.protectionDomain.codeSource.location.toURI())
        val entries = if (code.isDirectory) {
            code.walkTopDown().filter { it.isFile }.map { it.relativeTo(code).invariantSeparatorsPath }.toList()
        } else {
            ZipFile(code).use { jar -> jar.entries().asSequence().map { it.name }.toList() }
        }
        val classes = entries.filter { it.startsWith("me/yummydroid/") && it.endsWith(".class") }
        assertTrue(host.name.replace('.', '/') + ".class" in classes)
        for (entry in classes) {
            val name = entry.removeSuffix(".class").replace('/', '.')
            val loaded = Class.forName(name, false, host.classLoader)
            loaded.declaredMethods
            loaded.declaredConstructors
            loaded.declaredFields
        }
    }
}
