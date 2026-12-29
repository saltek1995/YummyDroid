package me.yummydroid.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.UUID
import javax.security.auth.x500.X500Principal

private const val PAIRING_KEY_STORE = "AndroidKeyStore"
private const val PAIRING_KEY_PREFIX = "me.yummydroid.app.pairing.v1."

internal suspend fun <T> withTvPairingIdentity(block: suspend (TvPairingIdentity) -> T): T {
    val store = KeyStore.getInstance(PAIRING_KEY_STORE).apply { load(null) }
    val now = System.currentTimeMillis()
    // A killed process may leave an expired, non-exportable session key behind.
    for (name in store.aliases()) {
        if (!name.startsWith(PAIRING_KEY_PREFIX)) continue
        val expiry = name.removePrefix(PAIRING_KEY_PREFIX).substringBefore('.').toLongOrNull() ?: continue
        if (expiry <= now) store.deleteEntry(name)
    }
    val expiry = now + TV_PAIRING_TIMEOUT_SECONDS * 1000L
    val alias = "$PAIRING_KEY_PREFIX$expiry.${UUID.randomUUID()}"
    try {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PAIRING_KEY_STORE)
        generator.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                .setCertificateSubject(X500Principal("CN=YummyDroid"))
                .setCertificateNotBefore(Date(now - 120_000L))
                .setCertificateNotAfter(Date(expiry))
                .setKeyValidityEnd(Date(expiry))
                .build(),
        )
        val pair = generator.generateKeyPair()
        val certificate = store.getCertificate(alias) as X509Certificate
        certificate.verify(pair.public)
        return block(TvPairingIdentity(certificate, pair.private))
    } finally {
        store.deleteEntry(alias)
    }
}
