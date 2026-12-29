package me.yummydroid.app.ui

import java.io.File
import com.sun.jna.platform.win32.Crypt32Util
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WindowsPlatformTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun windowsKeepsExistingUserDataAndDownloadLocations() {
        val local = File(folder.root, "Local Data")
        val host = WindowsDesktopPlatform(local.path, folder.root.path)

        assertEquals(File(local, "YummyDroid/shelf"), host.shelfDirectory)
        assertEquals(File(local, "YummyDroid/cache/images"), host.imageCacheDirectory)
        assertEquals(File(folder.root, "Downloads/YummyDroid"), host.downloadsDirectory)
        assertEquals("accounts.dpapi", host.accountProtection.vaultFileName)
        assertEquals("session.dpapi", host.accountProtection.legacyFileName)
    }

    @Test
    fun missingLocalAppDataFallsBackForShelfOnly() {
        for (local in listOf(null, "", "   ")) {
            val host = WindowsDesktopPlatform(local, folder.root.path)
            assertEquals(File(folder.root, "AppData/Local/YummyDroid/shelf"), host.shelfDirectory)
            assertNull(host.imageCacheDirectory)
        }
    }

    @Test
    fun windowsResolvesPackagedAndDevelopmentVlcWithoutLaunchingIt() {
        val install = File(folder.root, "Program Files/YummyDroid")
        assertEquals(File(install, "vlc"), windowsVlcDirectory(File(install, "YummyDroid.exe").path, null))
        assertEquals(File(folder.root, "VideoLAN/VLC"), windowsVlcDirectory(null, folder.root.path))
    }

    @Test
    fun rememberedTokenUsesCurrentWindowsUserAndCanBeForgotten() {
        val shelf = DesktopShelf(folder.root)
        val token = "test-only-private-session"
        assertNull(shelf.token())
        shelf.setSyncEnabled(91, true)
        shelf.saveToken(token)
        val file = folder.root.listFiles()!!.single { it.extension == "dpapi" }
        val encrypted = file.readBytes()
        assertFalse(encrypted.decodeToString().contains(token))
        assertEquals(token, Crypt32Util.cryptUnprotectData(encrypted).decodeToString())
        assertEquals(token, shelf.token())
        assertFalse(folder.root.listFiles()!!.filter { it.extension == "json" }.any { token in it.readText() })
        shelf.saveToken(null)
        assertFalse(file.exists())
        assertNull(shelf.token())
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(shelf.token())
        shelf.saveToken(" ")
        assertFalse(file.exists())
    }
}
