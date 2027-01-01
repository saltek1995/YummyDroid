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
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class TvPairingTest {
    @Test
    fun publishesOnlyTheVerifiedProfileAfterDurableCommit() = runBlocking {
        val auth = pairingStorage()
        val repository = receiver(auth)
        val events = mutableListOf<UserProfile>()
        val profile = repository.commitTvPairing(42, "fixture", PairingDeadline { 0L }) {
            assertEquals(it, auth.readProfile())
            assertEquals("fixture", auth.readToken())
            events += it
        }
        assertEquals(42L, profile.id)
        assertEquals("Verified viewer", profile.nickname)
        assertEquals(listOf(profile), events)
        assertEquals(1L, repository.accountContentChanges.value)
    }

    @Test
    fun aPeerClaimingAnotherIdentityCannotStartASession() = runBlocking {
        val auth = pairingStorage()
        val repository = receiver(auth)
        assertFailsWith<SessionIdentityChangedException> {
            repository.commitTvPairing(7, "fixture", PairingDeadline { 0L }) { error("Unexpected commit") }
        }
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun aNewLoginDuringVerificationWinsOverTheIncomingProfile() = runBlocking {
        val auth = pairingStorage()
        val owner = UserProfile(7, "Local viewer", "")
        val repository = receiver(auth) { auth.saveSession("local", owner) }
        val published = mutableListOf<UserProfile>()
        assertFailsWith<IllegalStateException> {
            repository.commitTvPairing(42, "fixture", PairingDeadline { 0L }) { published += it }
        }
        assertTrue(published.isEmpty())
        assertEquals(owner, auth.readProfile())
        assertEquals("local", auth.readToken())
        assertEquals(0L, repository.accountContentChanges.value)
    }

    private fun pairingStorage(): AuthStorage {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AuthStorage(InMemoryPlaybackPreferences(), AuthTokenCipher { key })
    }

    private fun receiver(auth: AuthStorage, beforeResponse: () -> Unit = {}): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("/profile", chain.request().url.encodedPath)
            beforeResponse()
            val response = """{"response":{"id":42,"nickname":"Verified viewer"}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
    }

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
