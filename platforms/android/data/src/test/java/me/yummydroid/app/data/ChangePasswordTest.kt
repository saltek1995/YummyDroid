package me.yummydroid.app.data

import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class ChangePasswordTest {
    private val profile = UserProfile(42, "user", "")
    private val prefs = InMemoryPlaybackPreferences()
    private val storage = AuthStorage(prefs).apply { saveSession("original", profile) }
    private var calls = 0

    @Test
    fun challengeRetryPreservesPasswordWhitespaceAndRotatesOnlyTheStoredToken() = runBlocking {
        val repo = repository { request ->
            assertEquals("PATCH", request.method)
            assertEquals("/profile/password", request.url.encodedPath)
            assertNull(request.url.query)
            assertEquals("Bearer original", request.header("Authorization"))
            val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
            assertEquals(
                buildJsonObject {
                    put("old_password", " current ")
                    put("new_password", " new ")
                    put("need_json", true)
                    if (calls > 1) put("recaptcha_response", "solved")
                },
                Json.parseToJsonElement(body),
            )
            if (calls == 1) 420 to """{"error":"captcha"}"""
            else 200 to """{"response":{"success":true,"token":"rotated"}}"""
        }
        assertFailsWith<CaptchaRequiredException> { repo.accountRequests(42).changePassword(" current ", " new ") }
        assertEquals("original", storage.readToken())
        assertEquals(ChangePasswordResult.Changed, repo.accountRequests(42).changePassword(" current ", " new ", "solved"))
        assertEquals(2, calls)
        assertEquals("rotated", AuthStorage(prefs).readToken())
        assertFalse(prefs.all.values.contains("rotated"))
        assertEquals(profile, storage.readProfile())
    }

    @Test
    fun invalidFieldsAndStaleProfileNeverSendAPassword() = runBlocking {
        val repo = repository { error("Unexpected request") }
        assertFailsWith<IllegalArgumentException> { repo.accountRequests(42).changePassword(" ", "new") }
        assertFailsWith<IllegalArgumentException> { repo.accountRequests(42).changePassword("old", " ") }
        assertFailsWith<IllegalArgumentException> { repo.accountRequests(42).changePassword("old", "old") }
        assertEquals(ChangePasswordResult.SessionUnavailable, repo.accountRequests(7).changePassword("old", "new"))
        storage.clear()
        assertEquals(ChangePasswordResult.SessionUnavailable, repo.accountRequests(42).changePassword("old", "new"))
        assertEquals(0, calls)
    }

    @Test
    fun rejectedChangeLeavesTheOriginalSessionAvailableForRetry() = runBlocking {
        val repo = repository {
            if (calls == 1) 200 to """{"response":{"success":false,"token":"ignored"}}"""
            else 200 to """{"response":{"success":true,"token":"replacement"}}"""
        }
        assertEquals(ChangePasswordResult.Rejected, repo.accountRequests(42).changePassword("wrong", "new"))
        assertEquals("original", storage.readToken())
        assertEquals(ChangePasswordResult.Changed, repo.accountRequests(42).changePassword("correct", "new"))
        assertEquals("replacement", storage.readToken())
    }

    @Test
    fun missingOrMalformedTokenAfterSuccessNeverRepeatsTheChange() = runBlocking {
        val responses = listOf(
            """{"success":true}""",
            """{"success":true,"token":" "}""",
            """{"success":true,"token":{}}""",
        )
        val repo = repository { 200 to """{"response":${responses[calls - 1]}}""" }
        val ended = mutableListOf<Long>()
        val requests = repo.accountRequests(42, onSessionEnded = { ended += it })
        for (i in responses.indices) {
            storage.saveSession("original", profile)
            assertEquals(ChangePasswordResult.ChangedSignInRequired, requests.changePassword("old", "new"))
            assertEquals(ChangePasswordResult.SessionUnavailable, requests.changePassword("old", "new"))
            assertEquals(i + 1, calls)
            assertNull(storage.readToken())
            assertNull(storage.readProfile())
        }
        assertEquals(List(responses.size) { 42L }, ended)
    }

    @Test
    fun onlyTheSameRememberedCredentialFollowsPasswordRotation() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val saved = SavedAccounts(InMemoryPlaybackPreferences(), storage, AuthTokenCipher { key })
        saved.rememberCurrent(profile.id)
        val repo = repository { 200 to """{"response":{"success":true,"token":"next"}}""" }
        val requests = repo.accountRequests(profile.id, saved)
        assertEquals(ChangePasswordResult.Changed, requests.changePassword("old", "new"))
        storage.clear()
        assertEquals("next", saved.beginSwitch(profile.id)?.token)
        storage.saveSession("temporary", profile)
        val missing = repository { 200 to """{"response":{"success":true}}""" }
        assertEquals(ChangePasswordResult.ChangedSignInRequired, missing.accountRequests(profile.id, saved).changePassword("new", "again"))
        assertNull(storage.readToken())
        assertEquals("next", saved.beginSwitch(profile.id)?.token)
    }

    @Test
    fun missingTokenCannotEndANewerSessionOfTheSameViewer() = runBlocking {
        val repo = repository {
            storage.saveSession("newer", profile)
            200 to """{"response":{"success":true}}"""
        }
        val requests = repo.accountRequests(profile.id, onSessionEnded = { error("New login was closed") })
        assertEquals(ChangePasswordResult.ChangedSignInRequired, requests.changePassword("before", "after"))
        assertEquals("newer", storage.readToken())
        assertEquals(profile, storage.readProfile())
    }

    @Test
    fun lateSuccessCannotOverwriteAnotherSessionOrRestoreALoggedOutUser() = runBlocking {
        val replacement = profile.copy(id = 73)
        val repo = repository {
            if (calls == 1) storage.saveSession("replacement", replacement) else storage.clear()
            200 to """{"response":{"success":true,"token":"late"}}"""
        }
        assertEquals(ChangePasswordResult.ChangedSignInRequired, repo.accountRequests(42).changePassword("old", "new"))
        assertEquals(replacement, storage.readProfile())
        assertEquals("replacement", storage.readToken())
        assertEquals(ChangePasswordResult.ChangedSignInRequired, repo.accountRequests(73).changePassword("old", "new"))
        assertNull(storage.readToken())
        assertNull(storage.readProfile())
    }

    @Test
    fun secureStorageFailureAfterSuccessRequiresSignInAndDoesNotResend() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var failWrites = false
        val auth = AuthStorage(InMemoryPlaybackPreferences(), AuthTokenCipher { create ->
            if (create && failWrites) throw KeyStoreException()
            key
        })
        auth.saveSession("original", profile)
        val repo = repository(auth) {
            failWrites = true
            200 to """{"response":{"success":true,"token":"rotated"}}"""
        }
        assertEquals(ChangePasswordResult.ChangedSignInRequired, repo.accountRequests(42).changePassword("old", "new"))
        assertEquals("original", auth.readToken())
        assertEquals(1, calls)
    }

    private fun repository(
        auth: AuthStorage = storage,
        respond: (Request) -> Pair<Int, String>,
    ): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls++
            val (code, body) = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
    }
}
