package me.yummydroid.app.data

import java.security.KeyStoreException
import java.util.Base64
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Keep repository tests on the production encryption path without needing an Android Keystore.
private val testKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
internal fun AuthStorage(prefs: InMemoryPlaybackPreferences): AuthStorage =
    AuthStorage(prefs, AuthTokenCipher { testKey })

class AuthTokenStorageTest {
    private val prefs = InMemoryPlaybackPreferences()
    private val profile = UserProfile(42, "nickname", "")

    @Test
    fun readReceiptsRespectOwnershipAndNeverMakeTheBadgeNegative() {
        val storage = AuthStorage(prefs)
        storage.saveSession("session", profile.copy(unreadMessages = 3))
        storage.decreaseUnreadMessages(101, 2)
        storage.decreaseUnreadMessages(profile.id, -1)
        assertEquals(3, storage.readProfile()?.unreadMessages)
        storage.decreaseUnreadMessages(profile.id, 1)
        assertEquals(2, AuthStorage(prefs).readProfile()?.unreadMessages)
        storage.decreaseUnreadMessages(profile.id, 99)
        assertEquals(0, storage.readProfile()?.unreadMessages)
    }

    @Test
    fun writesUseFreshIvsAndCanBeReadAcrossInstances() {
        val storage = AuthStorage(prefs)
        storage.saveSession("session-secret", profile)
        val first = prefs.getString(ENCRYPTED, null)
        assertFalse(prefs.contains(LEGACY))
        assertFalse(prefs.all.values.contains("session-secret"))
        assertEquals("session-secret", AuthStorage(prefs).readToken())

        storage.saveSession("session-secret", profile)
        assertNotEquals(first, prefs.getString(ENCRYPTED, null))
        assertTrue(AuthStorage(prefs).refreshToken("session-secret", "rotated-secret"))
        assertFalse(prefs.all.values.contains("rotated-secret"))
        assertFalse(prefs.contains(LEGACY))
        assertEquals("rotated-secret", storage.readToken())
        assertEquals(profile, storage.readProfile())
    }

    @Test
    fun migrationReplacesTheLegacyTokenOnceAndPreservesProfile() {
        prefs.edit().putString(LEGACY, "old-session").putLong("profile_id", profile.id)
            .putString("profile_nickname", profile.nickname).apply()
        val before = prefs.editCalls
        val storage = AuthStorage(prefs)

        assertEquals("old-session", storage.tokenForProfile(profile.id))
        assertFalse(prefs.contains(LEGACY))
        assertTrue(prefs.contains(ENCRYPTED))
        assertEquals(profile, storage.readProfile())
        assertEquals("old-session", AuthStorage(prefs).readToken())
        assertEquals(before + 1, prefs.editCalls)
    }

    @Test
    fun failedMigrationLeavesLegacySessionForRetry() {
        prefs.edit().putString(LEGACY, "legacy-secret").apply()
        val unavailable = AuthStorage(prefs, AuthTokenCipher { create ->
            if (!create) throw KeyStoreException()
            testKey
        })
        assertNull(unavailable.readToken())
        assertFalse(unavailable.clearIfToken(null))
        assertEquals("legacy-secret", prefs.getString(LEGACY, null))
        assertFalse(prefs.contains(ENCRYPTED))

        assertEquals("legacy-secret", AuthStorage(prefs).readToken())
        assertFalse(prefs.contains(LEGACY))
    }

    @Test
    fun unavailableKeyCannotClearOrPublishOverStoredSession() {
        val storage = AuthStorage(prefs)
        storage.saveSession("original", profile)
        val before = prefs.all
        val requests = mutableListOf<Boolean>()
        val unavailable = AuthStorage(prefs, AuthTokenCipher { create ->
            requests += create
            throw KeyStoreException()
        })

        assertNull(unavailable.readToken())
        assertFalse(unavailable.clearIfToken(null))
        assertFalse(unavailable.withSession(null) { error("Published as anonymous") })
        assertFalse(unavailable.updateUnreadNotifications(profile.id, 12))
        assertTrue(requests.isNotEmpty())
        assertFalse(requests.any { it })
        assertEquals(before, prefs.all)
        assertEquals("original", storage.readToken())
        unavailable.clear()
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun failedLoginAndRotationNeverWritePlaintextOrReplaceExistingProfile() {
        AuthStorage(prefs).saveSession("current", profile)
        val before = prefs.all
        val storage = AuthStorage(prefs, AuthTokenCipher { create ->
            if (create) throw KeyStoreException()
            testKey
        })

        assertFailsWith<AuthTokenStorageException> { storage.saveSession("new", profile.copy(id = 7)) }
        assertFailsWith<AuthTokenStorageException> { storage.refreshToken("current", "new") }
        assertEquals(before, prefs.all)
        assertEquals("current", storage.readToken())
        assertEquals(profile, storage.readProfile())
    }

    @Test
    fun malformedOrUnauthenticatedCiphertextCannotFallBackToStaleLegacyToken() {
        val storage = AuthStorage(prefs)
        storage.saveSession("current", profile)
        val bytes = Base64.getDecoder().decode(prefs.getString(ENCRYPTED, null)!!)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        for (invalid in listOf("invalid!", "AA==", Base64.getEncoder().encodeToString(bytes))) {
            prefs.edit().putString(ENCRYPTED, invalid).putString(LEGACY, "stale").apply()
            assertNull(storage.readToken())
            assertFalse(storage.clearIfToken(null))
            assertEquals(invalid, prefs.getString(ENCRYPTED, null))
        }
        storage.saveSession("replacement", profile)
        assertEquals("replacement", storage.readToken())
        assertFalse(prefs.contains(LEGACY))
    }

    private companion object {
        const val LEGACY = "access_token"
        const val ENCRYPTED = "access_token_aes_gcm_v1"
    }
}
