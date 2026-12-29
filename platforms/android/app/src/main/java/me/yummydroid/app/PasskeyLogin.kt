package me.yummydroid.app

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.AbortError
import androidx.credentials.exceptions.domerrors.TimeoutError
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.data.PasskeyExpiredException
import me.yummydroid.app.data.PasskeySignIn
import me.yummydroid.app.data.PasskeyUnavailableException
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository

class PasskeyLogin internal constructor(activity: Activity) {
    private val host = WeakReference(activity)
    private val identity by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw PasskeyUnavailableException()
        val context = host.get()?.applicationContext ?: throw GetCredentialCancellationException()
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        // A past signing certificate in the rotation history cannot authorize the installed build.
        val signer = info.signingInfo?.apkContentsSigners?.singleOrNull() ?: throw PasskeyUnavailableException()
        PasskeySignIn(context.packageName, signer.toByteArray(), SystemClock::elapsedRealtime)
    }

    internal suspend fun isAvailable(repository: YummyAnimeRepository): Boolean = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(5_000L) { identity.isAssociated(repository) } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing signer or package must not interrupt password sign-in.
            false
        }
    }

    internal suspend fun signIn(repository: YummyAnimeRepository, beforeCommit: () -> Unit): UserProfile =
        withContext(Dispatchers.IO) {
            identity.signIn(repository, beforeCommit) { options ->
                withContext(Dispatchers.Main.immediate) {
                    val activity = host.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                        ?: throw GetCredentialCancellationException()
                    val request = GetCredentialRequest(listOf(GetPublicKeyCredentialOption(options)))
                    // Credential Manager sets the Android origin from the installed package.
                    val result = CredentialManager.create(activity).getCredential(activity, request)
                    (result.credential as? PublicKeyCredential)?.authenticationResponseJson
                        ?: throw PasskeyUnavailableException()
                }
            }
        }
}

internal fun Throwable.passkeyErrorMessage(localize: (Int) -> String): String? = when (this) {
    is GetCredentialCancellationException -> null
    is GetPublicKeyCredentialDomException -> when (domError) {
        is AbortError -> null
        is TimeoutError -> localize(R.string.passkey_expired)
        else -> localize(R.string.passkey_unavailable)
    }
    is PasskeyExpiredException -> localize(R.string.passkey_expired)
    is NoCredentialException -> localize(R.string.passkey_missing)
    is PasskeyUnavailableException, is GetCredentialException -> localize(R.string.passkey_unavailable)
    else -> localize(R.string.passkey_failed)
}
