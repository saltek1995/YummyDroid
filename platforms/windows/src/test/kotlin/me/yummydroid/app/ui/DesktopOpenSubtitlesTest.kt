package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.OpenSubtitleException
import me.yummydroid.app.data.OpenSubtitleFailure
import me.yummydroid.app.data.OpenSubtitlesClient
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopOpenSubtitlesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun encryptedKeySurvivesRestartAndCanBeForgottenWithoutAffectingAccounts() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val shelf = DesktopShelf(folder.root)
        shelf.saveToken("account-token")
        val service = OpenSubtitlesClient(DesktopOpenSubtitleKeyStore(folder.root), "1.2")
        assertFalse(service.hasKey())
        service.saveKey("user-secret")
        val file = File(folder.root, "opensubtitles.dpapi")
        assertFalse("user-secret" in file.readBytes().decodeToString())
        val restarted = DesktopOpenSubtitleKeyStore(folder.root)
        assertEquals("opensubtitles:v1:user-secret", restarted.read())
        assertTrue(restarted.contains())
        service.forgetKey()
        assertFalse(file.exists())
        assertNull(restarted.read())
        assertEquals("account-token", shelf.token())
    }

    @Test
    fun unavailableProtectionDoesNotWritePlaintext() = runBlocking {
        val unavailable = object : DesktopAccountProtection by desktopPlatform.accountProtection {
            override fun protect(plaintext: ByteArray): ByteArray = throw IOException()
        }
        val service = OpenSubtitlesClient(DesktopOpenSubtitleKeyStore(folder.root, unavailable), "1.2")
        assertEquals(OpenSubtitleFailure.Storage, assertFailsWith<OpenSubtitleException> {
            service.saveKey("user-secret")
        }.failure)
        assertFalse(service.hasKey())
        assertTrue(checkNotNull(folder.root.list()).all { it == ".lock" })
    }
}
