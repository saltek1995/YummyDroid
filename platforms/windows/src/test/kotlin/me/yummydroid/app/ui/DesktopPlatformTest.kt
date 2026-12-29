package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.assertFailsWith
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopPlatformTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun unavailableProtectionClearsPlaintextAndDoesNotSaveCredentials() {
        lateinit var buffer: ByteArray
        val unavailable = object : DesktopAccountProtection by desktopPlatform.accountProtection {
            override fun protect(plaintext: ByteArray): ByteArray {
                buffer = plaintext
                throw IOException("Protection unavailable")
            }
        }
        val vault = DesktopAccountVault(DesktopShelf(folder.root), folder.root, unavailable)

        assertFailsWith<IOException> {
            vault.update { DesktopVaultState(listOf(DesktopSavedLogin(1, "Sample", "test-token")), activeId = 1) }
        }
        assertTrue(buffer.isNotEmpty() && buffer.all { it == 0.toByte() })
        assertTrue(checkNotNull(folder.root.list()).all { it == ".lock" })
    }
}
