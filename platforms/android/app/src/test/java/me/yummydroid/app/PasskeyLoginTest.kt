package me.yummydroid.app

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.AbortError
import androidx.credentials.exceptions.domerrors.NotSupportedError
import androidx.credentials.exceptions.domerrors.TimeoutError
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.PasskeyExpiredException
import me.yummydroid.app.data.PasskeyUnavailableException

class PasskeyLoginTest {
    private fun message(failure: Throwable): String? = failure.passkeyErrorMessage { id ->
        when (id) {
            R.string.passkey_unavailable -> "unavailable"
            R.string.passkey_missing -> "missing"
            R.string.passkey_expired -> "expired"
            R.string.passkey_failed -> "failed"
            else -> error("Unexpected message")
        }
    }

    @Test
    fun providerCancellationLeavesTheLoginFormWithoutAnError() {
        assertNull(message(GetCredentialCancellationException()))
        assertNull(message(GetPublicKeyCredentialDomException(AbortError())))
    }

    @Test
    fun providerAndLocalTimeoutsOfferAFreshAttempt() {
        assertEquals("expired", message(GetPublicKeyCredentialDomException(TimeoutError())))
        assertEquals("expired", message(PasskeyExpiredException()))
    }

    @Test
    fun errorsAllowPasswordFallbackWithoutExposingProviderOrServerDetails() {
        assertEquals("missing", message(NoCredentialException("provider details")))
        assertEquals("unavailable", message(GetPublicKeyCredentialDomException(NotSupportedError())))
        assertEquals("unavailable", message(PasskeyUnavailableException()))
        assertEquals("failed", message(IOException("server details")))
    }
}
