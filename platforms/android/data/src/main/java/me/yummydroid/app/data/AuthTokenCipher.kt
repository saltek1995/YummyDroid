package me.yummydroid.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.KeyStore
import java.security.KeyStoreException
import kotlin.io.encoding.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class AuthTokenStorageException(cause: Exception) :
    IOException("Unable to access secure session storage.", cause)

internal class AuthTokenCipher(
    private val loadKey: (createIfMissing: Boolean) -> SecretKey = ::androidAuthTokenKey,
) {
    // The preference name versions this format: provider-generated IV followed by ciphertext and tag.
    fun encrypt(token: String): String = secureOperation {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, loadKey(true))
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        Base64.encode(iv + cipher.doFinal(token.toByteArray()))
    }

    fun decrypt(encoded: String): String = secureOperation {
        val bytes = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(encoded)
        require(bytes.size >= IV_BYTES + TAG_BITS / 8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, loadKey(false), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
    }

    private inline fun <T> secureOperation(action: () -> T): T = try {
        action()
    } catch (failure: Exception) {
        // Keystore providers can also report temporary failures through runtime exceptions.
        throw AuthTokenStorageException(failure)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

private const val KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "me.yummydroid.app.auth.token.v1"

private fun androidAuthTokenKey(createIfMissing: Boolean): SecretKey {
    val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    val key = store.getKey(KEY_ALIAS, null)
    if (key is SecretKey) return key
    // A read must never replace a missing or temporarily unavailable key.
    if (!createIfMissing || store.containsAlias(KEY_ALIAS)) throw KeyStoreException("Session key unavailable")
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
    generator.init(
        KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build(),
    )
    return generator.generateKey()
}
