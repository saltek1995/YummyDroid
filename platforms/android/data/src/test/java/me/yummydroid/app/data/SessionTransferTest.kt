package me.yummydroid.app.data

import java.io.IOException
import java.nio.ByteBuffer
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.SessionTransferException.Reason
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class SessionTransferTest {
    private val auth = AuthStorage(InMemoryPlaybackPreferences())
    private val state = InMemoryPlaybackPreferences()
    private val store = FakeStore()
    private val transfer = SessionTransfer(store, state)
    private val alice = UserProfile(1, "Alice", "", about = "private")
    private val bob = UserProfile(2, "Bob", "")
    private val valid = """{"response":{"id":1,"nickname":"Alice updated"}}"""

    @Test
    fun profileAndNotificationRejectionsRemoveOnlyTheCurrentViewersCopies() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val saved = SavedAccounts(InMemoryPlaybackPreferences(), auth, AuthTokenCipher { key })
        auth.saveSession("other", bob)
        assertTrue(saved.rememberCurrent(bob.id))
        for (endpoint in listOf("profile", "mismatch", "notifications")) {
            auth.saveSession("fixture", alice)
            assertTrue(saved.rememberCurrent(alice.id))
            val repository = repository {
                if (endpoint == "mismatch") 200 to """{"response":{"id":2,"nickname":"Bob"}}"""
                else 401 to """{"error":"expired"}"""
            }
            transfer.save(repository, alice.id)
            repository.withRejectedSessionCleanup(saved, transfer) { reject ->
                if (endpoint == "notifications") {
                    repository.synchronizeProfileNotifications(
                        onNotifications = { _, _ -> error("Rejected notifications were published") },
                        onUnauthorized = reject,
                    )
                } else {
                    repository.verifyProfileSession(alice.id, reject)
                }
            }
            assertNull(auth.readToken())
            assertNull(auth.readProfile())
            assertNull(store.bytes)
            assertEquals(listOf(bob), saved.profiles())
            assertEquals(1L, repository.accountContentChanges.value)
        }
    }

    @Test
    fun aTemporaryLoginCannotRevokeAnIndependentSavedLoginOrTransferForTheSameViewer() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val saved = SavedAccounts(InMemoryPlaybackPreferences(), auth, AuthTokenCipher { key })
        val repository = repository { 401 to """{"error":"expired"}""" }
        auth.saveSession("kept", alice)
        assertTrue(saved.rememberCurrent(alice.id))
        transfer.save(repository, alice.id)
        auth.saveSession("expired", alice)
        repository.withRejectedSessionCleanup(saved, transfer) { reject ->
            repository.verifyProfileSession(alice.id, reject)
        }
        assertNull(auth.readProfile())
        assertEquals("kept", saved.beginSwitch(alice.id)?.token)
        assertTrue(entry(alice.id, "kept").contentEquals(store.bytes))
    }

    @Test
    fun rejectionAfterRotationRemovesMatchingUnrotatedCopies() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val saved = SavedAccounts(InMemoryPlaybackPreferences(), auth, AuthTokenCipher { key })
        val repository = repository { request ->
            if (request.url.encodedPath == "/profile/token") 200 to """{"response":{"token":"new"}}"""
            else 401 to """{"error":"expired"}"""
        }
        auth.saveSession("old", alice)
        assertTrue(saved.rememberCurrent(alice.id))
        transfer.save(repository, alice.id)
        assertFailsWith<ApiHttpException> {
            repository.withRejectedSessionCleanup(saved, transfer) { reject -> repository.restoreProfile(reject) }
        }
        assertNull(auth.readToken())
        assertTrue(saved.profiles().isEmpty())
        assertNull(store.bytes)
    }

    @Test
    fun delayedRejectionCleanupKeepsANewTransferForTheSameViewer() = runBlocking {
        val repository = repository()
        auth.saveSession("replacement", alice)
        transfer.save(repository, alice.id)
        transfer.invalidate(alice.id, unlessActiveIn = repository)
        assertTrue(entry(alice.id, "replacement").contentEquals(store.bytes))
        assertEquals("replacement", auth.readToken())
    }

    @Test
    fun signOutWithoutOptInDoesNotCallGoogleAndAlsoBlocksAnUnseenTransferredCopy() = runBlocking {
        store.bytes = entry(alice.id)
        transfer.invalidate(alice.id)
        assertTrue(store.calls.isEmpty())
        assertFailure(Reason.Expired) { SessionTransfer(store, state).findProfileId() }
        assertNull(store.bytes)
    }

    @Test
    fun classifiedServiceFailuresAndDeadlinesAreNotReportedAsAnEmptyStore() = runBlocking {
        for (reason in listOf(Reason.ServicesMissing, Reason.ServicesDisabled, Reason.ServicesOutdated, Reason.Timeout)) {
            val failing = object : SessionTransferStore by store {
                override suspend fun read(): ByteArray? {
                    if (reason == Reason.Timeout) withTimeout(0L) { error("Deadline should have elapsed") }
                    throw SessionTransferException(reason)
                }
            }
            assertFailure(reason) { SessionTransfer(failing, state).findProfileId() }
            assertTrue(state.all.isEmpty())
        }
        assertFailure(Reason.Missing) { transfer.findProfileId() }
    }

    @Test
    fun disabledProtectionOrMissingServicesNeverReadOrWriteCredentials() = runBlocking {
        auth.saveSession("fixture", alice)
        val repository = repository()
        for (available in listOf(false, null)) {
            store.protected = available
            val reason = if (available == false) Reason.ScreenLockRequired else Reason.Unavailable
            assertFailure(reason) { transfer.save(repository, alice.id) }
            assertFailure(reason) { transfer.findProfileId() }
        }
        assertEquals(listOf("check", "check", "check", "check"), store.calls)
        assertNull(store.bytes)
        assertTrue(state.all.isEmpty())
        assertEquals(alice, auth.readProfile())
    }

    @Test
    fun transferStoresOnlyTheSelectedSessionAndCommitsOnlyAfterServerValidation() = runBlocking {
        auth.saveSession("fixture", alice)
        val repository = repository { request ->
            assertEquals("/profile", request.url.encodedPath)
            assertEquals("Bearer fixture", request.header("Authorization"))
            assertNull(auth.readProfile())
            200 to valid
        }
        assertFailure(Reason.Changed) { transfer.save(repository, bob.id) }
        assertNull(store.bytes)
        transfer.save(repository, alice.id)
        assertTrue(entry(alice.id).contentEquals(store.bytes))
        assertFalse(state.all.toString().contains("fixture"))
        auth.clear()
        val onNewDevice = SessionTransfer(store, InMemoryPlaybackPreferences())
        val id = onNewDevice.findProfileId()
        assertEquals(alice.id, id)
        assertNull(auth.readToken())
        assertFailure(Reason.Changed) { onNewDevice.restore(repository, bob.id) }
        val result = onNewDevice.restore(repository, id)
        assertEquals("Alice updated", result.nickname)
        assertEquals(result, auth.readProfile())
        assertEquals("fixture", auth.readToken())
        assertEquals(1L, repository.accountContentChanges.value)
        onNewDevice.invalidate(bob.id)
        assertNotNull(store.bytes)
        onNewDevice.invalidate(alice.id)
        assertNull(store.bytes)
    }

    @Test
    fun failedMarkerCommitPreventsWritingANewTransferButStillAllowsDeletion() = runBlocking {
        val transfer = SessionTransfer(store, CommitPreferences(state) {
            store.calls += "commit"
            false
        })
        auth.saveSession("fixture", alice)
        assertFailsWith<IllegalStateException> { transfer.save(repository(), alice.id) }
        assertEquals(listOf("check", "commit"), store.calls)
        store.bytes = entry(alice.id)
        assertTrue(transfer.clear())
        assertEquals(listOf("check", "commit", "commit", "delete"), store.calls)
        assertNull(store.bytes)
    }

    @Test
    fun failedDeletionRetriesAnUnwrittenMarkerBeforeTheNextLookup() = runBlocking {
        store.bytes = entry(alice.id)
        store.deleteFails = true
        var commits = 0
        val transfer = SessionTransfer(store, CommitPreferences(state) {
            store.calls += "commit"
            ++commits > 1
        })
        assertFailure(Reason.Unavailable) { transfer.clear() }
        assertEquals(listOf("commit", "delete", "commit"), store.calls)
        store.deleteFails = false
        assertFailure(Reason.Missing) { SessionTransfer(store, state).findProfileId() }
        assertEquals(listOf("commit", "delete", "commit", "check", "delete"), store.calls)
        assertNull(store.bytes)
        assertTrue(state.all.isEmpty())
    }

    @Test
    fun persistentDiskFailureKeepsTheDeletionErrorAndReportsTheFailedRetry() = runBlocking {
        store.bytes = entry(alice.id)
        store.deleteFails = true
        val transfer = SessionTransfer(store, CommitPreferences(state) {
            store.calls += "commit"
            false
        })
        val failure = assertFailsWith<SessionTransferException> { transfer.clear() }
        assertEquals(Reason.Unavailable, failure.reason)
        assertTrue(failure.suppressed.single() is IOException)
        assertEquals(listOf("commit", "delete", "commit"), store.calls)
        assertContentEquals(entry(alice.id), store.bytes)
    }

    @Test
    fun logoutFailureBlocksRestorationAndRetriesDeletionEvenWithScreenLockOff() = runBlocking {
        auth.saveSession("fixture", alice)
        transfer.save(repository(), alice.id)
        auth.clear()
        store.deleteFails = true
        transfer.invalidate(alice.id)
        assertNotNull(store.bytes)
        val reopened = SessionTransfer(store, state)
        assertFailure(Reason.Missing) { reopened.restore(repository(), alice.id) }
        assertFalse(store.calls.contains("read"))
        assertNull(auth.readProfile())
        store.deleteFails = false
        store.protected = false
        assertTrue(reopened.clear())
        assertFalse(reopened.clear())
        assertNull(store.bytes)
    }

    @Test
    fun rejectedSessionOrMismatchedServerIdentityDeletesOnlyTheTransferCopy() = runBlocking {
        for (response in listOf(
            401 to """{"error":"expired"}""",
            200 to """{"response":{"id":2,"nickname":"Bob"}}""",
        )) {
            store.bytes = entry(alice.id)
            val repository = repository { response }
            assertFailure(Reason.Expired) { transfer.restore(repository, alice.id) }
            assertNull(auth.readProfile())
            assertNull(store.bytes)
            assertEquals(0L, repository.accountContentChanges.value)
        }
    }

    @Test
    fun malformedEmptyOrOversizedCopiesAreNeverSentToTheServer() = runBlocking {
        assertFailure(Reason.Missing) { transfer.findProfileId() }
        for (bytes in listOf(ByteArray(8), ByteArray(1025), entry(-1L), entry(1, "bad\nheader"))) {
            store.bytes = bytes
            assertFailure(Reason.Expired) { transfer.restore(repository(), alice.id) }
            assertNull(store.bytes)
        }
        auth.saveSession("a".repeat(1025), alice)
        assertFailsWith<IllegalArgumentException> { transfer.save(repository(), alice.id) }
        assertNull(store.bytes)
    }

    @Test
    fun transientFailuresKeepTransferForRetryAndNeverOverwriteAnotherSession() = runBlocking {
        store.bytes = entry(alice.id)
        assertFailsWith<SignInOfflineException> { transfer.restore(repository(online = false), alice.id) }
        assertTrue(store.calls.isEmpty())
        for (response in listOf(
            403 to """{"error":"forbidden"}""",
            503 to """{"error":"offline"}""",
            200 to """{"response":{}}""",
        )) {
            val repository = repository { response }
            assertFailsWith<IOException> { transfer.restore(repository, alice.id) }
            assertNotNull(store.bytes)
            assertNull(auth.readProfile())
        }
        val raced = repository {
            auth.saveSession("another", bob)
            200 to valid
        }
        assertFailure(Reason.Changed) { transfer.restore(raced, alice.id) }
        assertFailure(Reason.Changed) { transfer.restore(repository(), alice.id) }
        assertEquals(bob, auth.readProfile())
        assertEquals("another", auth.readToken())
        assertEquals(0L, raced.accountContentChanges.value)
    }

    @Test
    fun aLateWriteCannotLeaveASignedOutOrCancelledCredentialBehind() = runBlocking {
        auth.saveSession("fixture", alice)
        store.onWrite = { auth.clear() }
        assertFailure(Reason.Changed) { transfer.save(repository(), alice.id) }
        assertNull(store.bytes)
        auth.saveSession("next", bob)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.onWrite = {
            started.complete(Unit)
            release.await()
        }
        val save = launch { transfer.save(repository(), bob.id) }
        started.await()
        save.cancel()
        release.complete(Unit)
        save.cancelAndJoin()
        assertNull(store.bytes)
        assertEquals(bob, auth.readProfile())
    }

    private suspend fun assertFailure(reason: Reason, action: suspend () -> Unit) {
        val failure = assertFailsWith<SessionTransferException> { action() }
        assertEquals(reason, failure.reason)
        assertFalse(failure.toString().contains("fixture"))
    }

    private fun entry(id: Long, token: String = "fixture"): ByteArray =
        ByteBuffer.allocate(Long.SIZE_BYTES).putLong(id).array() + token.encodeToByteArray()

    private fun repository(
        online: Boolean = true,
        respond: (Request) -> Pair<Int, String> = { error("Unexpected API request") },
    ): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth, isNetworkAvailable = { online })
    }

    private class FakeStore : SessionTransferStore {
        val calls = mutableListOf<String>()
        var protected: Boolean? = true
        var bytes: ByteArray? = null
        var deleteFails = false
        var onWrite: suspend () -> Unit = {}

        override suspend fun isProtected(): Boolean {
            calls += "check"
            return protected ?: error("No Play services")
        }

        override suspend fun write(bytes: ByteArray): Int {
            calls += "write"
            this.bytes = bytes.copyOf()
            onWrite()
            return bytes.size
        }

        override suspend fun read(): ByteArray? {
            calls += "read"
            return bytes?.copyOf()
        }

        override suspend fun delete(): Boolean {
            calls += "delete"
            if (deleteFails) error("Play services unavailable")
            val present = bytes != null
            bytes = null
            return present
        }
    }
}
