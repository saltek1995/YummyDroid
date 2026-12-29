package me.yummydroid.app.data

import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AndroidOpenSubtitlesTest {
    @Test
    fun existingEncryptedKeySurvivesRestartAndUnavailableKeystore() = runBlocking {
        val prefs = InMemoryPlaybackPreferences()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = AuthTokenCipher { key }
        val keys = AndroidOpenSubtitleKeyStore(prefs, cipher)
        val service = OpenSubtitlesClient(keys, "1.2")
        prefs.edit().putString("consumer_key_v1", cipher.encrypt("opensubtitles:v1:previous")).commit()
        assertTrue(service.hasKey())
        assertEquals("opensubtitles:v1:previous", keys.read())
        service.saveKey("user-secret")
        val encrypted = prefs.all.values.single().toString()
        assertFalse("user-secret" in encrypted)
        val locked = AndroidOpenSubtitleKeyStore(prefs, AuthTokenCipher { throw KeyStoreException() })
        assertFailsWith<AuthTokenStorageException> { locked.read() }
        assertEquals(OpenSubtitleFailure.Storage, assertFailsWith<OpenSubtitleException> {
            OpenSubtitlesClient(locked, "1.2").saveKey("other")
        }.failure)
        assertEquals(encrypted, prefs.all.values.single())
        assertEquals("opensubtitles:v1:user-secret", AndroidOpenSubtitleKeyStore(prefs, cipher).read())
        service.forgetKey()
        assertFalse(service.hasKey())
    }
}
