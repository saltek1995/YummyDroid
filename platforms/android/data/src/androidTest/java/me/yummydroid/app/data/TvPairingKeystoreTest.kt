package me.yummydroid.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import java.security.cert.X509Certificate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TvPairingKeystoreTest {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Test
    fun temporaryKeyIsValidDuringPairingAndRemovedAfterSuccess() = runBlocking {
        val before = store.aliases().toList()
        val alias = withTvPairingIdentity {
            val name = (store.aliases().toList() - before.toSet()).single()
            assertTrue(store.isKeyEntry(name))
            val certificate = store.getCertificate(name) as X509Certificate
            certificate.checkValidity()
            certificate.verify(certificate.publicKey)
            name
        }
        assertFalse(store.containsAlias(alias))
    }

    @Test
    fun cancelledAttemptReleasesOnlyItsOwnKey() = runBlocking {
        withTvPairingIdentity {
            val active = store.aliases().toList().toSet()
            val cancellation = CancellationException("Pairing dialog dismissed")
            val result = runCatching {
                withTvPairingIdentity<Unit> {
                    assertEquals(1, (store.aliases().toList() - active).size)
                    throw cancellation
                }
            }
            assertSame(cancellation, result.exceptionOrNull())
            assertEquals(active, store.aliases().toList().toSet())
        }
    }
}
