package me.yummydroid.app.data

import java.net.SocketTimeoutException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvPairingTest {
    @Test
    fun expiryDuringKeystoreEncryptionCannotSignInOrReplaceAnotherAccount() = runBlocking {
        var clock = 0L
        val deadline = PairingDeadline { clock }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val auth = AuthStorage(InMemoryPlaybackPreferences(), AuthTokenCipher {
            clock = TV_PAIRING_TIMEOUT_SECONDS * 1000L
            key
        })
        val profile = UserProfile(1, "TV", "")
        clock = TV_PAIRING_TIMEOUT_SECONDS * 1000L - 1
        assertEquals(1, deadline.remainingMillis())
        assertFailsWith<SocketTimeoutException> { auth.savePairedSession("fixture", profile, deadline) }
        assertNull(auth.readToken())
        assertNull(auth.readProfile())
        val owner = UserProfile(2, "Other", "")
        auth.saveSession("other", owner)
        assertFailsWith<IllegalStateException> {
            auth.savePairedSession("fixture", profile, PairingDeadline { 0L })
        }
        assertEquals("other", auth.readToken())
        assertEquals(owner, auth.readProfile())
    }

    @Test
    fun cancellationBeforeCommitLeavesGuestAndCancellationAfterCommitStillPublishesOnce() = runBlocking {
        val published = mutableListOf<UserProfile>()
        val profile = UserProfile(1, "TV", "")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        for (cancelDuringEncryption in listOf(true, false)) {
            val prefs = InMemoryPlaybackPreferences()
            val attempt = launch {
                val operation = this
                val auth = AuthStorage(prefs, AuthTokenCipher {
                    if (cancelDuringEncryption) operation.cancel()
                    key
                })
                deliverSessionCommit({ published += it }, Dispatchers.Unconfined) { committed ->
                    auth.savePairedSession("fixture", profile, PairingDeadline { 0L })
                    committed(profile)
                    operation.cancel()
                    profile
                }
            }
            attempt.join()
            assertTrue(attempt.isCancelled)
            val stored = AuthStorage(prefs, AuthTokenCipher { key })
            assertEquals(if (cancelDuringEncryption) null else profile, stored.readProfile())
            assertEquals(if (cancelDuringEncryption) emptyList() else listOf(profile), published)
        }
    }
}
