package me.yummydroid.app.data

import java.io.IOException
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class PasskeyUnavailableException : IOException()
class PasskeyExpiredException : IOException()

// The RP documented for /profile/passkeys/gen is the API host, independent of site mirrors.
private const val RP_ID = "api.yani.tv"
private const val ASSET_LINKS = "https://$RP_ID/.well-known/assetlinks.json"
private const val CREDENTIAL_RELATION = "delegate_permission/common.get_login_creds"
private const val ASSOCIATION_TTL_MS = 5 * 60_000L
private const val MAX_ASSET_LINKS_BYTES = 1_048_576L
private const val REQUEST_TIMEOUT_MS = 60_000L
private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
private val base64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

/** One dialog and one installed signing identity. Only a positive domain check can be reused. */
class PasskeySignIn(
    private val packageName: String,
    signingCertificate: ByteArray,
    private val elapsedRealtime: () -> Long,
) {
    private val certificateHash = sha256(signingCertificate)
    private val fingerprint = certificateHash.joinToString(":") { "%02X".format(it) }
    private val origin = "android:apk-key-hash:${base64Url.encode(certificateHash)}"
    private var associatedAt: Long? = null

    /** Check only the public association. Never issue a challenge until the user chooses the key. */
    suspend fun isAssociated(repository: YummyAnimeRepository): Boolean {
        if (!repository.isNetworkAvailable()) return false
        return try {
            checkAssociation(PasskeyApi(repository.api, repository.contentLanguage).client)
            true
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            false
        }
    }

    suspend fun signIn(
        repository: YummyAnimeRepository,
        beforeCommit: () -> Unit,
        getAssertion: suspend (requestJson: String) -> String,
    ): UserProfile = repository.repositorySignIn(beforeCommit) {
        val passkey = PasskeyApi(repository.api, repository.contentLanguage)
        checkAssociation(passkey.client)
        val challenge = passkey.challenge()
        val options = challenge.requestOptions()
        val started = elapsedRealtime()
        // The API supplies no lifetime. Bound the interactive exchange locally and never replay it.
        val token = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            val assertion = getAssertion(options.toString())
            currentCoroutineContext().ensureActive()
            if (elapsedRealtime() - started !in 0 until REQUEST_TIMEOUT_MS) throw PasskeyExpiredException()
            val body = assertion.authBody(options.string("challenge"), challenge.getValue("id"), origin)
            passkey.authenticate(body)
        } ?: throw PasskeyExpiredException()
        repository.api.authenticatedSession(token)
    }

    private suspend fun checkAssociation(client: OkHttpClient) {
        if (API_BASE_URL != "https://$RP_ID") throw PasskeyUnavailableException()
        if (associatedAt?.let { elapsedRealtime() - it in 0 until ASSOCIATION_TTL_MS } == true) return
        associatedAt = null
        val request = Request.Builder().url(ASSET_LINKS).header("Accept", "application/json").build()
        val linked = client.withCancellableResponse(request) { response ->
            response.assetLinkStatements(request).orEmpty().any(::grantsCredentialAccess)
        }
        if (!linked) throw PasskeyUnavailableException()
        associatedAt = elapsedRealtime()
    }

    private fun grantsCredentialAccess(statement: JsonElement): Boolean {
        val link = statement as? JsonObject ?: return false
        val target = link["target"] as? JsonObject ?: return false
        val relations = link["relation"] as? JsonArray ?: return false
        val fingerprints = target["sha256_cert_fingerprints"] as? JsonArray ?: return false
        return JsonPrimitive(CREDENTIAL_RELATION) in relations &&
            target["namespace"] == JsonPrimitive("android_app") &&
            target["package_name"] == JsonPrimitive(packageName) &&
            fingerprints.any { it is JsonPrimitive && it.isString && it.content.equals(fingerprint, true) }
    }
}

private fun Response.assetLinkStatements(expected: Request): JsonArray? {
    val type = body.contentType()
    if (code != 200 || request.url != expected.url || priorResponse != null ||
        type?.type != "application" || type.subtype != "json" || body.source().request(MAX_ASSET_LINKS_BYTES + 1)
    ) return null
    return try {
        YUMMY_ANIME_API_JSON.parseToJsonElement(body.string()) as? JsonArray
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun JsonObject.requireExpectedRelyingParty() {
    // Fail closed if the service starts specifying a different RP for authentication.
    val expected = JsonPrimitive(RP_ID)
    if ("rpId" in this && this["rpId"] != expected) throw PasskeyUnavailableException()
    if ("rp" in this && (this["rp"] as? JsonObject)?.get("id") != expected) throw PasskeyUnavailableException()
}

private fun JsonObject.requestOptions(): JsonObject {
    requireExpectedRelyingParty()
    val id = this["id"] as? JsonPrimitive
    require(id != null && !id.isString && (id.longOrNull ?: 0L) > 0L)
    val encoded = string("challenge")
    val challenge = if ('-' in encoded || '_' in encoded) base64Url.decode(encoded) else base64.decode(encoded)
    require(challenge.size >= 16)
    return buildJsonObject {
        put("rpId", RP_ID)
        put("challenge", base64Url.encode(challenge))
        put("timeout", REQUEST_TIMEOUT_MS)
        putJsonArray("allowCredentials") {}
    }
}

private fun String.authBody(
    challenge: String,
    challengeId: JsonElement,
    origin: String,
): JsonObject {
    val assertion = YUMMY_ANIME_API_JSON.parseToJsonElement(this).jsonObject
    require(assertion.string("type") == "public-key")
    val id = base64Url.decode(assertion.string("id"))
    require(base64Url.decode(assertion.string("rawId")).contentEquals(id))
    val response = assertion.getValue("response").jsonObject
    val clientBytes = base64Url.decode(response.string("clientDataJSON"))
    val client = YUMMY_ANIME_API_JSON.parseToJsonElement(clientBytes.decodeToString()).jsonObject
    require(client.string("type") == "webauthn.get" && client.string("challenge") == challenge)
    require(client.string("origin") == origin && ("crossOrigin" !in client || client["crossOrigin"] == JsonPrimitive(false)))
    val authenticator = base64Url.decode(response.string("authenticatorData"))
    require(authenticator.size >= 37 && authenticator.copyOfRange(0, 32).contentEquals(sha256(RP_ID.encodeToByteArray())))
    // Preserve the exact signed bytes. The API takes Base64, Credential Manager returns Base64URL.
    return buildJsonObject {
        put("need_json", true)
        put("challenge_id", challengeId)
        put("id", base64.encode(id))
        putJsonObject("response") {
            put("user_handle", base64.encode(base64Url.decode(response.string("userHandle"))))
            put("authenticator_data", base64.encode(authenticator))
            put("client_data_json", base64.encode(clientBytes))
            put("signature", base64.encode(base64Url.decode(response.string("signature"))))
        }
    }
}

private fun JsonObject.string(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
        ?: throw IOException("Incomplete passkey response")

private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
