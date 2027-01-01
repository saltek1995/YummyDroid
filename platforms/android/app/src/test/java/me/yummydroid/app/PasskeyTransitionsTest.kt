package me.yummydroid.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.credentials.Credential
import android.credentials.CredentialManager
import android.credentials.GetCredentialException
import android.credentials.GetCredentialRequest
import android.credentials.GetCredentialResponse
import android.os.CancellationSignal
import android.os.Looper
import android.os.OutcomeReceiver
import androidx.credentials.PasswordCredential
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.PasskeyUnavailableException
import me.yummydroid.app.data.SignInOfflineException
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PasskeyTransitionsTest {
    private val controller = Robolectric.buildActivity(CredentialHost::class.java).setup()
    private val activity = controller.get()
    private val login = PasskeyLogin(activity)
    private val certificate = "installed signer".encodeToByteArray()
    private val retired = "retired signer".encodeToByteArray()
    private var linkedCertificate = certificate
    private var connected: () -> Boolean = { true }
    private val requests = CopyOnWriteArrayList<String>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        requests += path
        val body = when (path) {
            LINKS -> {
                val fingerprint = sha256(linkedCertificate).joinToString(":") { "%02X".format(it) }
                """[{"relation":["delegate_permission/common.get_login_creds"],"target":{
                    "namespace":"android_app","package_name":"${activity.packageName}",
                    "sha256_cert_fingerprints":["$fingerprint"]}}]"""
            }
            CHALLENGE -> """{"response":{"id":12,"challenge":"$NONCE"}}"""
            AUTH -> """{"response":{"success":true,"token":"fixture"}}"""
            "/profile" -> """{"response":{"id":42,"nickname":"viewer"}}"""
            else -> error("Unexpected request to $path")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val repository = YummyAnimeRepository(api = YummyAnimeApi(client), isNetworkAvailable = { connected() })

    @After
    fun closeHost() {
        controller.close()
    }

    @Test
    @Config(sdk = [27])
    fun unsupportedAndroidVersionNeverRequestsAnAssociation() = runBlocking {
        assertFalse(login.isAvailable(repository))
        assertFailsWith<PasskeyUnavailableException> { login.signIn(repository) {} }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun missingOrAmbiguousSignerKeepsPasskeysUnavailableWithoutContactingTheSite() = runBlocking {
        val info = installedPackage()
        info.signingInfo = null
        assertFalse(login.isAvailable(repository))
        installSigners(certificate, retired)
        assertFalse(login.isAvailable(repository))
        assertFailsWith<PasskeyUnavailableException> { login.signIn(repository) {} }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun onlyTheCurrentSignerCanEnableLoginAndCheckingDoesNotRequestAChallenge() = runBlocking {
        val signing = installSigners(certificate)
        shadowOf(signing).setPastSigningCertificates(arrayOf(Signature(retired), Signature(certificate)))
        linkedCertificate = retired
        assertFalse(login.isAvailable(repository))
        linkedCertificate = certificate
        assertTrue(login.isAvailable(repository))
        assertEquals(listOf(LINKS, LINKS), requests.toList())
    }

    @Test
    fun offlineAndCancelledChecksCannotStartLogin() = runBlocking {
        installSigners(certificate)
        connected = { false }
        assertFalse(login.isAvailable(repository))
        assertFailsWith<SignInOfflineException> { login.signIn(repository) {} }
        connected = { throw CancellationException("Dialog dismissed") }
        assertFailsWith<CancellationException> { login.isAvailable(repository) }
        assertTrue(requests.isEmpty())
    }

    @Test
    @Config(shadows = [LocalCredentialProvider::class])
    fun finishingHostCancelsBeforeShowingTheCredentialPicker() = runBlocking {
        installSigners(certificate)
        assertTrue(login.isAvailable(repository))
        activity.finish()
        assertFailsWith<GetCredentialCancellationException> { signInWithPicker() }
        assertEquals(0, activity.prompts)
        assertEquals(listOf(LINKS, CHALLENGE), requests.toList())
    }

    @Test
    @Config(shadows = [LocalCredentialProvider::class])
    fun unexpectedCredentialIsNeverSubmittedAndRetryCanReturnTheVerifiedViewer() = runBlocking {
        installSigners(certificate)
        activity.reply = PasswordCredential("viewer", "unused")
        assertFailsWith<PasskeyUnavailableException> { signInWithPicker() }
        assertEquals(listOf(LINKS, CHALLENGE), requests.toList())
        activity.reply = PublicKeyCredential(assertion())
        val profile = signInWithPicker()
        assertEquals(42L, profile.id)
        assertEquals("viewer", profile.nickname)
        assertEquals(2, activity.prompts)
        assertEquals(listOf(LINKS, CHALLENGE, CHALLENGE, AUTH, "/profile"), requests.toList())
    }

    private fun installedPackage() = assertNotNull(
        shadowOf(activity.application.packageManager).getInternalMutablePackageInfo(activity.packageName),
    )

    private fun installSigners(vararg signers: ByteArray) = SigningInfo().also { signing ->
        shadowOf(signing).setSignatures(signers.map { Signature(it) }.toTypedArray())
        installedPackage().signingInfo = signing
    }

    // Login switches from IO to the Android main looper to present credentials.
    private suspend fun signInWithPicker() = supervisorScope {
        val result = async { login.signIn(repository) {} }
        withTimeout(10_000) {
            while (!result.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(1)
            }
        }
        result.await()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun assertion(): String {
        val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val origin = "android:apk-key-hash:${encoding.encode(sha256(certificate))}"
        val data = """{"type":"webauthn.get","challenge":"$NONCE","origin":"$origin"}"""
        val authenticator = sha256("api.yani.tv".encodeToByteArray()) + byteArrayOf(5, 0, 0, 0, 1)
        return """{"id":"aWQ","rawId":"aWQ","type":"public-key","response":{
            "userHandle":"aWQ","signature":"c2ln","clientDataJSON":"${encoding.encode(data.encodeToByteArray())}",
            "authenticatorData":"${encoding.encode(authenticator)}"}}"""
    }

    class CredentialHost : Activity() {
        lateinit var reply: androidx.credentials.Credential
        var prompts = 0
    }

    @Implements(CredentialManager::class)
    class LocalCredentialProvider {
        @Implementation
        fun getCredential(
            context: Context,
            request: GetCredentialRequest,
            cancellation: CancellationSignal?,
            executor: Executor,
            callback: OutcomeReceiver<GetCredentialResponse, GetCredentialException>,
        ) {
            cancellation?.throwIfCanceled()
            check(request.credentialOptions.single().type == PublicKeyCredential.TYPE_PUBLIC_KEY_CREDENTIAL)
            val host = context as CredentialHost
            host.prompts++
            val selected = host.reply
            executor.execute { callback.onResult(GetCredentialResponse(Credential(selected.type, selected.data))) }
        }
    }

    private companion object {
        const val LINKS = "/.well-known/assetlinks.json"
        const val CHALLENGE = "/profile/passkeys/challenge"
        const val AUTH = "/profile/passkeys/auth"
        const val NONCE = "AAECAwQFBgcICQoLDA0ODw"
    }
}
