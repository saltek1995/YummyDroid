package me.yummydroid.app.data

import java.io.IOException
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class SavedAccountsTest {
    private val active = InMemoryPlaybackPreferences()
    private val auth = AuthStorage(active)
    private val prefs = InMemoryPlaybackPreferences()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AuthTokenCipher { key }
    private val vault = SavedAccounts(prefs, auth, cipher)
    private val first = UserProfile(1, "Alice", "", about = "private", unreadMessages = 3)
    private val second = UserProfile(2, "Bob", "")

    @Test
    fun rememberingRequiresExplicitCurrentViewerAndForgettingSurvivesRotation() {
        assertFalse(vault.rememberCurrent(first.id))
        auth.saveSession("secret-one", first)
        assertFalse(vault.refreshCurrent())
        assertFalse(vault.rememberCurrent(second.id))
        assertTrue(prefs.all.isEmpty())

        assertTrue(vault.rememberCurrent(first.id))
        assertEquals(listOf(UserProfile(1, "Alice", "")), vault.profiles())
        assertTrue(auth.refreshToken("secret-one", "rotated-secret"))
        assertTrue(vault.refreshCurrent())
        auth.saveSession("secret-two", second)
        assertTrue(vault.rememberCurrent(second.id))
        assertEquals(2, prefs.all.size)
        assertFalse(prefs.all.values.any { "secret" in it.toString() || "private" in it.toString() })
        val reopened = SavedAccounts(prefs, auth, cipher)
        assertEquals("rotated-secret", reopened.beginSwitch(first.id)?.token)
        assertNull(reopened.beginSwitch(second.id))

        assertTrue(reopened.forget(second.id))
        assertFalse(reopened.forget(second.id))
        assertFalse(vault.refreshCurrent())
        assertEquals("secret-two", auth.readToken())
        auth.clear()
        assertNull(vault.beginSwitch(second.id))
        assertEquals(listOf(first.id), vault.profiles().map { it.id })
    }

    @Test
    fun validatedSwitchRefreshesTheRememberedOutgoingTokenAndInvalidatesContentOnce() = runBlocking {
        rememberFirstAndSelectSecond()
        assertTrue(vault.rememberCurrent(second.id))
        assertTrue(auth.refreshToken("second-token", "second-rotated"))
        val requests = mutableListOf<Request>()
        val repository = repository { request ->
            requests += request
            assertEquals("second-rotated", auth.readToken())
            200 to """{"response":{"id":1,"nickname":"Alice updated","about":"current"}}"""
        }

        val result = repository.switchSavedAccount(vault, first.id)

        assertEquals("/profile", requests.single().url.encodedPath)
        assertEquals("Bearer first-token", requests.single().header("Authorization"))
        assertEquals(result, auth.readProfile())
        assertEquals("current", result.about)
        assertEquals("first-token", auth.readToken())
        assertEquals(1L, repository.accountContentChanges.value)
        assertEquals(listOf("Alice updated", "Bob"), vault.profiles().map { it.nickname })
        assertEquals("second-rotated", vault.beginSwitch(second.id)?.token)
    }

    @Test
    fun switchingFromAnUnsavedViewerNeverOptsThemIn() = runBlocking {
        rememberFirstAndSelectSecond()
        val repository = repository { 200 to validFirst }
        repository.switchSavedAccount(vault, first.id)
        assertEquals(listOf(first.id), vault.profiles().map { it.id })
        assertNull(vault.beginSwitch(second.id))
    }

    @Test
    fun rejectionOrIdentityMismatchRemovesOnlyTheInvalidCredential() = runBlocking {
        for (response in listOf(
            401 to """{"error":"expired"}""",
            200 to """{"response":{"id":9,"nickname":"Another viewer"}}""",
        )) {
            rememberFirstAndSelectSecond()
            assertTrue(vault.rememberCurrent(second.id))
            val repository = repository { response }
            val failure = assertFailsWith<IOException> { repository.switchSavedAccount(vault, first.id) }
            assertFalse(failure.isUnauthorizedApiError())
            assertEquals("second-token", auth.readToken())
            assertEquals(listOf(second.id), vault.profiles().map { it.id })
            assertEquals(0L, repository.accountContentChanges.value)
        }
    }

    @Test
    fun transientOrIncompleteResponsesPreserveTheCurrentAndSavedAccounts() = runBlocking {
        rememberFirstAndSelectSecond()
        val before = prefs.all
        for (response in listOf(
            403 to """{"error":"denied"}""",
            503 to """{"error":"offline"}""",
            200 to """{"response":{}}""",
        )) {
            val repository = repository { response }
            assertFailsWith<IOException> { repository.switchSavedAccount(vault, first.id) }
            assertEquals("second-token", auth.readToken())
            assertEquals(before, prefs.all)
            assertEquals(0L, repository.accountContentChanges.value)
        }
    }

    @Test
    fun temporaryLoginNeverRefreshesAnIndependentSavedTokenEvenAfterRestartOrSwitch() = runBlocking {
        rememberFirstAndSelectSecond()
        assertTrue(vault.rememberCurrent(second.id))
        val before = prefs.all
        val login = signInRepository { validFirst }
        login.login("Alice", "fixture", savedAccounts = vault, remember = false)
        assertEquals("new-token", auth.readToken())
        assertEquals(before, prefs.all)
        val reopened = SavedAccounts(prefs, AuthStorage(active), cipher)
        assertTrue(reopened.isTemporaryLogin())
        assertTrue(auth.refreshToken("new-token", "rotated-temporary"))
        assertFalse(reopened.refreshCurrent())
        assertEquals(before, prefs.all)
        val switch = repository { 200 to """{"response":{"id":2,"nickname":"Bob"}}""" }
        assertEquals(second.id, switch.switchSavedAccount(reopened, second.id).id)
        assertFalse(reopened.isTemporaryLogin())
        assertEquals("first-token", reopened.beginSwitch(first.id)?.token)
    }

    @Test
    fun userCanExplicitlySaveATemporaryLoginAndThenRefreshIt() = runBlocking {
        signInRepository { validFirst }.login("Alice", "fixture", savedAccounts = vault, remember = false)
        assertTrue(vault.profiles().isEmpty())
        assertFalse(vault.refreshCurrent())
        assertTrue(vault.isTemporaryLogin())
        assertTrue(vault.rememberCurrent(first.id))
        assertFalse(vault.isTemporaryLogin())
        assertTrue(auth.refreshToken("new-token", "rotated"))
        assertTrue(vault.refreshCurrent())
        auth.clear()
        assertEquals("rotated", vault.beginSwitch(first.id)?.token)
    }

    @Test
    fun captchaOnlySavesTheVerifiedSessionWithTheOriginalConsent() = runBlocking {
        for (remember in listOf(false, true)) {
            var attempts = 0
            val repository = repository { request ->
                when (request.url.encodedPath) {
                    "/profile/login" -> if (++attempts == 1) 420 to """{"error":"captcha"}""" else {
                        val payload = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                        assertTrue(payload.contains("recaptcha_response") && payload.contains("answer"))
                        200 to """{"response":{"success":true,"token":"login-secret"}}"""
                    }
                    "/profile" -> 200 to validFirst
                    else -> error("Unexpected endpoint")
                }
            }
            suspend fun submit() = repository.login("Alice", "unsaved-password", savedAccounts = vault, remember = remember)
            val challenge = assertFailsWith<CaptchaRequiredException> { submit() }
            assertNull(auth.readProfile())
            assertTrue(prefs.all.isEmpty())
            repository.submitCaptchaResponse(challenge, "answer")
            assertEquals(first.id, submit().id)
            assertEquals(2, attempts)
            assertEquals("login-secret", auth.readToken())
            assertEquals(remember, vault.profiles().isNotEmpty())
            assertFalse((active.all.values + prefs.all.values).any {
                "login-secret" in it.toString() || "unsaved-password" in it.toString()
            })
            auth.clear()
            assertEquals(if (remember) "login-secret" else null, vault.beginSwitch(first.id)?.token)
        }
    }

    @Test
    fun vaultEncryptionFailureCannotActivateOrRememberTheIncomingViewer() = runBlocking {
        rememberFirstAndSelectSecond()
        val before = prefs.all
        val unavailable = SavedAccounts(prefs, auth, AuthTokenCipher { throw KeyStoreException("locked") })
        val repository = signInRepository { validFirst }
        assertFailsWith<AuthTokenStorageException> {
            repository.login("Alice", "fixture", savedAccounts = unavailable, remember = true)
        }
        assertEquals("second-token", auth.readToken())
        assertEquals(before, prefs.all)
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun offlineSignInAndSwitchNeverSendRequestsOrDiscardEitherAccount() = runBlocking {
        rememberFirstAndSelectSecond()
        val before = prefs.all
        val repository = repository(online = false) { error("Offline login sent a request") }
        assertFailsWith<SignInOfflineException> { repository.login("fixture", "fixture", savedAccounts = vault, remember = true) }
        assertFailsWith<SignInOfflineException> { repository.switchSavedAccount(vault, first.id) }
        assertEquals(second, auth.readProfile())
        assertEquals(before, prefs.all)
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun incompleteProfileOrCancellationAtCommitLeavesTheCurrentViewerIntact() = runBlocking {
        rememberFirstAndSelectSecond()
        val before = prefs.all
        for (profile in listOf(
            """{"response":{"id":0,"nickname":"Alice"}}""",
            """{"response":{"id":1,"nickname":"  "}}""",
        )) {
            val repository = signInRepository { profile }
            assertFailsWith<IOException> { repository.login("fixture", "fixture", savedAccounts = vault, remember = true) }
            assertEquals(0L, repository.accountContentChanges.value)
        }
        val cancelled = signInRepository { validFirst }
        assertFailsWith<CancellationException> {
            cancelled.login("fixture", "fixture", savedAccounts = vault, remember = true) {
                throw CancellationException("Dismissed")
            }
        }
        assertEquals(0L, cancelled.accountContentChanges.value)
        assertEquals(second, auth.readProfile())
        assertEquals("second-token", auth.readToken())
        assertEquals(before, prefs.all)
    }

    @Test
    fun loginResponseCannotOverwriteALogoutOrAnotherSession() = runBlocking {
        rememberFirstAndSelectSecond()
        val loggedOut = signInRepository {
            auth.clear()
            validFirst
        }
        assertFailsWith<IOException> { loggedOut.login("fixture", "fixture", savedAccounts = vault, remember = true) }
        assertNull(auth.readProfile())
        assertEquals("first-token", vault.beginSwitch(first.id)?.token)

        val replaced = signInRepository {
            auth.saveSession("replacement", second)
            validFirst
        }
        assertFailsWith<IOException> { replaced.login("fixture", "fixture", savedAccounts = vault, remember = true) }
        assertEquals("replacement", auth.readToken())
        assertEquals("first-token", vault.beginSwitch(first.id)?.token)
        assertEquals(0L, replaced.accountContentChanges.value)

        val confirmed = signInRepository { validFirst }
        val signedIn = confirmed.login("fixture", "fixture")
        assertEquals(first.id, signedIn.id)
        assertEquals(signedIn, auth.readProfile())
        assertEquals("new-token", auth.readToken())
        assertEquals(1L, confirmed.accountContentChanges.value)
        assertEquals(listOf(first.id), vault.profiles().map { it.id })
    }

    @Test
    fun incompleteRestorationKeepsTheCachedViewerButADifferentIdentityEndsOnlyThatSession() = runBlocking {
        rememberFirstAndSelectSecond()
        assertTrue(vault.rememberCurrent(second.id))
        fun restoring(body: String) = repository { request ->
            when (request.url.encodedPath) {
                "/profile/token" -> 200 to """{"response":{"token":"refreshed"}}"""
                "/profile" -> 200 to body
                else -> error("Unexpected endpoint")
            }
        }

        assertEquals(second, restoring("""{"response":{}}""").restoreProfile())
        assertEquals(second, auth.readProfile())
        assertEquals("refreshed", auth.readToken())
        assertTrue(vault.refreshCurrent())
        assertFailsWith<SessionIdentityChangedException> { restoring(validFirst).restoreProfile(vault::forgetRejected) }
        assertNull(auth.readToken())
        assertNull(auth.readProfile())
        assertEquals(listOf(first.id), vault.profiles().map { it.id })
    }

    @Test
    fun lateRejectionCannotForgetTheReplacementSignIn() {
        rememberFirstAndSelectSecond()
        auth.clear()
        auth.saveSession("replacement", first)
        assertTrue(vault.refreshCurrent())
        auth.clear()
        vault.forgetRejected(RejectedSession(first.id, "first-token"))
        assertEquals("replacement", vault.beginSwitch(first.id)?.token)
    }

    @Test
    fun logoutOrForgetWhileValidatingPreventsPublishingAStaleSession() = runBlocking {
        rememberFirstAndSelectSecond()
        val logout = repository {
            auth.clear()
            200 to validFirst
        }
        assertFailsWith<IOException> { logout.switchSavedAccount(vault, first.id) }
        assertNull(auth.readProfile())
        assertEquals(0L, logout.accountContentChanges.value)

        auth.saveSession("second-token", second)
        val forget = repository {
            vault.forget(first.id)
            200 to validFirst
        }
        assertFailsWith<IOException> { forget.switchSavedAccount(vault, first.id) }
        assertEquals("second-token", auth.readToken())
        assertTrue(vault.profiles().isEmpty())
        assertEquals(0L, forget.accountContentChanges.value)
    }

    @Test
    fun staleValidationCannotPublishOrRejectAReplacedSavedCredential() {
        rememberFirstAndSelectSecond()
        val request = assertNotNull(vault.beginSwitch(first.id))
        auth.saveSession("replacement", first)
        assertTrue(vault.refreshCurrent())
        auth.saveSession("second-token", second)
        assertFalse(vault.rejectSwitch(request))
        assertFalse(vault.completeSwitch(request, first))
        assertEquals("replacement", vault.beginSwitch(first.id)?.token)
        assertEquals("second-token", auth.readToken())
    }

    @Test
    fun savedCredentialIsBoundToItsOwnAccountId() {
        rememberFirstAndSelectSecond()
        val record = prefs.all.values.single() as String
        prefs.edit().putString("account_3", record).apply()
        assertNull(vault.beginSwitch(3))
        assertEquals("first-token", vault.beginSwitch(first.id)?.token)
    }

    @Test
    fun damagedOrMisplacedEntriesNeverOptInAnUnsavedViewerDuringRefreshOrSwitch() = runBlocking {
        rememberFirstAndSelectSecond()
        val record = prefs.all.values.single() as String
        prefs.edit().putString("account_2", "invalid").apply()
        assertFalse(vault.refreshCurrent())
        prefs.edit().putString("account_2", record).apply()
        assertFalse(vault.refreshCurrent())
        repository { 200 to validFirst }.switchSavedAccount(vault, first.id)
        assertNull(vault.beginSwitch(second.id))
        assertEquals(record, prefs.getString("account_2", null))
    }

    @Test
    fun keystoreFailureCannotSavePlaintextOrEraseAnExistingLogin() {
        rememberFirstAndSelectSecond()
        assertTrue(vault.rememberCurrent(second.id))
        val before = prefs.all
        val unavailable = SavedAccounts(prefs, auth, AuthTokenCipher { throw KeyStoreException() })
        assertFalse(unavailable.refreshCurrent())
        assertFailsWith<AuthTokenStorageException> { unavailable.rememberCurrent(second.id) }
        assertFailsWith<AuthTokenStorageException> { unavailable.beginSwitch(first.id) }
        assertEquals(before, prefs.all)
        assertEquals("second-token", auth.readToken())
    }

    @Test
    fun cancellationDuringEncryptionPreventsSwitchButLateCancellationPublishesOnce() = runBlocking {
        rememberFirstAndSelectSecond()
        for (cancelDuringEncryption in listOf(true, false)) {
            val active = InMemoryPlaybackPreferences()
            val published = mutableListOf<UserProfile>()
            val attempt = launch {
                val operation = this
                val storage = AuthStorage(active, AuthTokenCipher { create ->
                    if (cancelDuringEncryption && create) operation.cancel()
                    key
                })
                val request = assertNotNull(vault.beginSwitch(first.id, storage))
                deliverSessionCommit({ published += it }, Dispatchers.Unconfined) { record ->
                    assertTrue(vault.completeSwitch(request, first, { operation.ensureActive() }, record))
                    operation.cancel()
                    first
                }
            }
            attempt.join()
            assertTrue(attempt.isCancelled)
            assertEquals(if (cancelDuringEncryption) emptyList() else listOf(first), published)
            assertEquals(if (cancelDuringEncryption) null else first, AuthStorage(active, cipher).readProfile())
        }
    }

    private fun rememberFirstAndSelectSecond() {
        auth.saveSession("first-token", first)
        assertTrue(vault.rememberCurrent(first.id))
        auth.saveSession("second-token", second)
    }

    private val validFirst = """{"response":{"id":1,"nickname":"Alice"}}"""

    private fun signInRepository(profile: () -> String) = repository { request ->
        when (request.url.encodedPath) {
            "/profile/login" -> 200 to """{"response":{"success":true,"token":"new-token"}}"""
            "/profile" -> 200 to profile()
            else -> error("Unexpected endpoint")
        }
    }

    private fun repository(
        online: Boolean = true,
        respond: (Request) -> Pair<Int, String>,
    ): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth, isNetworkAvailable = { online })
    }
}
