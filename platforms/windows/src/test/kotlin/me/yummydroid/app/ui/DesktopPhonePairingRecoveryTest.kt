package me.yummydroid.app.ui

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.R
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.UserProfile

class DesktopPhonePairingRecoveryTest {
    private val viewer = UserProfile(42, "Alice", "")
    private val network = DesktopPairingNetwork(
        InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)) as Inet4Address, 24,
    )
    private val confirmed: DesktopPairingExchange = { _, offer, compare, submit ->
        offer(TvPairingOffer("offline-offer"))
        compare("012345")
        submit(viewer.id, "test-token")
    }

    @Test
    fun unsupportedNetworkPrefixShowsTheNetworkAccessMessage() = runBlocking(Dispatchers.Swing) {
        // The shared receiver rejects a host-only prefix before creating a listener.
        val pairing = DesktopPhonePairing(
            this,
            resolve = { throw AssertionError("Unexpected lookup") },
            save = { _, _, _ -> throw AssertionError("Unexpected save") },
            networks = { listOf(network.copy(prefix = 32)) },
        )
        pairing.start()
        val failure = assertIs<PairingReceiverPage.Failure>(pairing.result())
        assertEquals(PairingReceiverError.NetworkAccess, failure.reason)
        assertEquals(R.string.client_pairing_network_access, failure.message)
        assertNull(failure.detail)
    }

    @Test
    fun differentViewerGetsTheAccountMismatchMessageWithoutSaving() = runBlocking(Dispatchers.Swing) {
        val pairing = DesktopPhonePairing(
            this,
            resolve = { viewer.copy(id = viewer.id + 1) },
            save = { _, _, _ -> throw AssertionError("A different viewer cannot be saved") },
            networks = { listOf(network) },
            exchange = confirmed,
        )
        pairing.start(remember = true)
        val failure = assertIs<PairingReceiverPage.Failure>(pairing.result())
        assertEquals(PairingReceiverError.AccountMismatch, failure.reason)
        assertEquals(R.string.client_pairing_account_mismatch, failure.message)
        assertNull(failure.detail)
    }

    @Test
    fun retryRetainsRememberChoiceAndOnlyShowsSafeStorageErrors() = runBlocking(Dispatchers.Swing) {
        val storageMessage = russianText(R.string.session_storage_open_failed)
        var attempts = 0
        val pairing = DesktopPhonePairing(
            this,
            resolve = { viewer },
            save = { user, token, remember ->
                assertEquals(viewer, user)
                assertTrue(remember)
                when (++attempts) {
                    1 -> throw DesktopAccountProblem(storageMessage)
                    2 -> throw IOException("Private storage details for $token")
                    else -> assertEquals("test-token", token)
                }
            },
            networks = { listOf(network) },
            exchange = confirmed,
        )
        pairing.start(remember = true)
        val known = assertIs<PairingReceiverPage.Failure>(pairing.result())
        assertEquals(PairingReceiverError.Verification, known.reason)
        assertEquals(storageMessage, known.detail)

        pairing.start()
        val unknown = assertIs<PairingReceiverPage.Failure>(pairing.result())
        assertEquals(PairingReceiverError.Verification, unknown.reason)
        assertEquals(R.string.client_pairing_verification_failed, unknown.message)
        assertNull(unknown.detail)

        pairing.start()
        assertEquals(PairingReceiverPage.Complete, pairing.result())
        assertEquals(3, attempts)
    }

    private suspend fun DesktopPhonePairing.result(): PairingReceiverPage = withTimeout(5_000) {
        while (page !is PairingReceiverPage.Failure && page != PairingReceiverPage.Complete) yield()
        page
    }
}
