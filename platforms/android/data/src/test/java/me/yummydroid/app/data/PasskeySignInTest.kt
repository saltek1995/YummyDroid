package me.yummydroid.app.data

import java.io.IOException
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class PasskeySignInTest {
    private val urlEncoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    private val certificate = "test signing certificate".encodeToByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(certificate)
    private val fingerprint = digest.joinToString(":") { "%02X".format(it) }
    private val packageName = "me.yummydroid.app"
    private val validLink = """{"relation":["delegate_permission/common.get_login_creds"],"target":{
        "namespace":"android_app","package_name":"$packageName","sha256_cert_fingerprints":["$fingerprint"]}}"""
    private var links = "[$validLink]"
    private var linkStatus = 200
    private var linkType = "application/json"
    private var now = 100L
    private val challenge = ByteArray(32) { -1 }
    private var options = """{"id":123,"challenge":"${Base64.encode(challenge)}"}"""
    private var authResult = """{"success":true,"token":"new-session"}"""
    private var profileResult = """{"id":42,"nickname":"viewer"}"""
    private val credentials = PasskeySignIn(packageName, certificate) { now }
    private val storage = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("old-session", UserProfile(1, "original", ""))
    }
    private val requests = mutableListOf<Request>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        assertEquals("https", request.url.scheme)
        assertEquals("api.yani.tv", request.url.host)
        val isLink = request.url.encodedPath == "/.well-known/assetlinks.json"
        val body = when (request.url.encodedPath) {
            "/.well-known/assetlinks.json" -> links
            "/profile/passkeys/challenge" -> """{"response":$options}"""
            "/profile/passkeys/auth" -> """{"response":$authResult}"""
            "/profile" -> """{"response":$profileResult}"""
            else -> error("Unexpected endpoint")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (isLink) linkStatus else 200).message("OK")
            .apply { if (isLink && linkStatus == 302) header("Location", "https://example.invalid/") }
            .body(body.toResponseBody((if (isLink) linkType else "application/json").toMediaType())).build()
    }.build()
    private val repository = YummyAnimeRepository(YummyAnimeApi(client), authStorage = storage)
    private val origin = "android:apk-key-hash:${urlEncoding.encode(digest)}"
    private val clientData = """{ "type":"webauthn.get", "challenge":"${urlEncoding.encode(challenge)}", "origin":"$origin" }"""
    private fun authenticator(rpId: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(rpId.encodeToByteArray()) + byteArrayOf(5, 0, 0, 0, 1)

    private fun assertion(data: String = clientData, rpId: String = "api.yani.tv") =
        """{"id":"-_8","rawId":"-_8","type":"public-key","response":{
            "userHandle":"aWQ","signature":"-_8","clientDataJSON":"${urlEncoding.encode(data.encodeToByteArray())}",
            "authenticatorData":"${urlEncoding.encode(authenticator(rpId))}"}}"""

    @Test
    fun missingLinkDoesNotOfferPasskeysAndARepairedAssociationIsRecheckedWithoutIssuingAChallenge() = runBlocking {
        linkStatus = 404
        assertEquals(false, credentials.isAssociated(repository))
        linkStatus = 200
        assertTrue(credentials.isAssociated(repository))
        assertTrue(credentials.isAssociated(repository))
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.url.encodedPath == "/.well-known/assetlinks.json" })
        assertEquals("old-session", storage.readToken())
        now += 300_000
        links = "[]"
        assertEquals(false, credentials.isAssociated(repository))
        assertEquals(3, requests.size)
    }

    @Test
    fun onlyACompletePositiveLinkCanStartTheChallenge() = runBlocking {
        val wrongApp = validLink.replace(packageName, "other")
        val wrongKey = validLink.replace(fingerprint, "00")
        for (invalid in listOf(
            "[]", "bad json", "[$wrongApp,$wrongKey]", "[${validLink.replace("get_login_creds", "handle_all_urls")}]",
            "[${validLink.replace("android_app", "web")}]",
        )) {
            links = invalid
            assertFailsWith<PasskeyUnavailableException> { credentials.signIn(repository, {}) { error("No prompt") } }
        }
        links = "[$validLink]"
        linkStatus = 302
        assertFailsWith<PasskeyUnavailableException> { credentials.signIn(repository, {}) { error("No prompt") } }
        linkStatus = 200
        linkType = "text/html"
        assertFailsWith<PasskeyUnavailableException> { credentials.signIn(repository, {}) { error("No prompt") } }
        assertEquals(7, requests.size)
        assertTrue(requests.all { it.url.encodedPath == "/.well-known/assetlinks.json" })
        assertEquals("old-session", storage.readToken())
    }

    @Test
    fun signedBytesArePreservedAndOnlyTheVerifiedProfileIsCommitted() = runBlocking {
        var commits = 0
        val profile = credentials.signIn(repository, { commits++ }) { request ->
            val json = Json.parseToJsonElement(request).jsonObject
            assertEquals(JsonPrimitive("api.yani.tv"), json["rpId"])
            assertEquals(JsonPrimitive(urlEncoding.encode(challenge)), json["challenge"])
            assertNull(json["origin"])
            assertEquals("old-session", storage.readToken())
            assertion()
        }
        assertEquals(42L, profile.id)
        assertEquals(1, commits)
        assertEquals("new-session", storage.readToken())
        assertEquals(profile, storage.readProfile())
        assertEquals(listOf("GET", "GET", "POST", "GET"), requests.map { it.method })
        assertTrue(requests.dropLast(1).all { it.header("Authorization") == null })
        assertEquals("Bearer new-session", requests.last().header("Authorization"))
        val rawBody = Buffer().also { checkNotNull(requests[2].body).writeTo(it) }.readUtf8()
        val body = Json.parseToJsonElement(rawBody).jsonObject
        assertEquals(JsonPrimitive(true), body["need_json"])
        assertEquals(JsonPrimitive(123), body["challenge_id"])
        assertEquals(JsonPrimitive("+/8="), body["id"])
        val response = body.getValue("response").jsonObject
        assertEquals(JsonPrimitive("aWQ="), response["user_handle"])
        assertEquals(JsonPrimitive("+/8="), response["signature"])
        assertEquals(JsonPrimitive(Base64.encode(clientData.encodeToByteArray())), response["client_data_json"])
        assertEquals(JsonPrimitive(Base64.encode(authenticator("api.yani.tv"))), response["authenticator_data"])
    }

    @Test
    fun cancellationAndTimeoutNeverReplayAnAssertionOrCacheTheChallenge() = runBlocking {
        assertFailsWith<CancellationException> { credentials.signIn(repository, {}) { throw CancellationException() } }
        assertFailsWith<PasskeyExpiredException> {
            credentials.signIn(repository, {}) {
                now += 60_001L
                assertion()
            }
        }
        assertEquals(2, requests.count { it.url.encodedPath == "/profile/passkeys/challenge" })
        assertEquals(3, requests.size)
        now += 300_000L
        links = "[]"
        assertFailsWith<PasskeyUnavailableException> { credentials.signIn(repository, {}) { error("No prompt") } }
        assertEquals("/.well-known/assetlinks.json", requests.last().url.encodedPath)
        assertEquals("old-session", storage.readToken())
    }

    @Test
    fun anIncompatibleRpOrInvalidChallengeNeverOpensThePrompt() = runBlocking {
        val original = options
        for (invalid in listOf(
            """"rpId":"other.example"""",
            """"rpId":"api.yani.tv","rp":{"id":"other.example"}""",
            """"rpId":null,"rp":{"id":"api.yani.tv"}""",
            """"rp":{}""",
            """"rp":null""",
        )) {
            options = original.replaceFirst("{", "{$invalid,")
            assertFailsWith<PasskeyUnavailableException> { credentials.signIn(repository, {}) { error("No prompt") } }
        }
        options = """{"id":0,"challenge":"${Base64.encode(challenge)}"}"""
        assertFailsWith<IllegalArgumentException> { credentials.signIn(repository, {}) { error("No prompt") } }
        options = """{"id":2,"challenge":"short"}"""
        assertFailsWith<IllegalArgumentException> { credentials.signIn(repository, {}) { error("No prompt") } }
        assertTrue(requests.none { it.method == "POST" })
    }

    @Test
    fun anAssertionForAnotherAppRpOrChallengeNeverLeavesTheDevice() = runBlocking {
        for (invalid in listOf(
            assertion(clientData.replace(origin, "https://api.yani.tv")),
            assertion(clientData.replace(urlEncoding.encode(challenge), "unrelated")),
            assertion(rpId = "other.example"),
            assertion().replace("public-key", "other"),
        )) {
            assertFailsWith<IllegalArgumentException> { credentials.signIn(repository, {}) { invalid } }
        }
        assertTrue(requests.none { it.method == "POST" })
        assertEquals("old-session", storage.readToken())
    }

    @Test
    fun aConcurrentViewerChangeOrLateDismissalCannotOverwriteTheSavedSession() = runBlocking {
        assertFailsWith<IOException> {
            credentials.signIn(repository, {}) {
                storage.saveSession("replacement", UserProfile(9, "other", ""))
                assertion()
            }
        }
        assertFailsWith<CancellationException> {
            credentials.signIn(repository, { throw CancellationException() }) { assertion() }
        }
        assertEquals("replacement", storage.readToken())
        assertEquals(9L, storage.readProfile()?.id)
    }

    @Test
    fun aMissingTokenOrInvalidProfileDoesNotCommit() = runBlocking {
        authResult = """{"success":true}"""
        assertFailsWith<IOException> { credentials.signIn(repository, {}) { assertion() } }
        assertTrue(requests.none { it.url.encodedPath == "/profile" })
        authResult = """{"success":true,"token":"new-session"}"""
        profileResult = """{"id":0,"nickname":"invalid"}"""
        assertFailsWith<IOException> { credentials.signIn(repository, {}) { assertion() } }
        assertEquals("old-session", storage.readToken())
    }
}
