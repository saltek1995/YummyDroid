package me.yummydroid.app.data

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class AllohaArchiveCompatibilityTest {
    @Test fun savedPageAndBundleMatchTheSupportedProtocol() {
        val directory = File(checkNotNull(System.getProperty("alloha.archive")) {
            "Set YUMMY_ALLOHA_BOOTSTRAP_ARCHIVE and run the archive diagnostic through Gradle"
        })
        val page = parseAllohaBootstrapPage(directory.resolve("alloha.html").readText(), "https://alloha.yani.tv/")
        assertTrue(page.viewportSeed.isNotBlank())
        assertTrue(page.bundleUrl.startsWith("https://alloha.yani.tv/build/app."))
        // No assertion renders either the provider guard or page tokens on failure.
        assertTrue(extractAllohaBootstrapGuard(directory.resolve("alloha-app.js").readText()).isNotBlank())
    }
}
