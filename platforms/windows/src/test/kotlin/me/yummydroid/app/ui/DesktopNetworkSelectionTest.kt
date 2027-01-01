package me.yummydroid.app.ui

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class DesktopNetworkSelectionTest {
    @Test
    fun localAdapterSnapshotOnlyOffersDistinctPrivateNetworks() = runBlocking(Dispatchers.Swing) {
        // Inspect the OS adapter table once. Never open a listener or include host addresses in failures.
        val available = withContext(Dispatchers.IO) { desktopPairingNetworks() }
        assertTrue(available.all { it.address.isSiteLocalAddress && it.prefix in 8..30 })
        assertTrue(available.distinctBy { it.address }.size == available.size)

        val selection = Selection(this) { available }
        assertTrue(selection.attempt() == available.firstOrNull())
        assertEquals(available.size > 1, selection.receiver.multipleNetworks)
    }

    @Test
    fun retryTracksTheSameAdapterAndNextWrapsOrReplacesADisconnectedAdapter() = runBlocking(Dispatchers.Swing) {
        val first = network(1)
        val second = network(2)
        val third = network(3)
        val available = AtomicReference(listOf(first, second, third))
        val selection = Selection(this, available::get)
        assertEquals(first, selection.attempt())
        assertTrue(selection.receiver.multipleNetworks)

        available.set(listOf(second, third, first))
        assertEquals(first, selection.attempt())
        assertEquals(second, selection.attempt(advance = true))
        available.set(listOf(third, first))
        assertEquals(third, selection.attempt(advance = true))
        available.set(listOf(first))
        assertEquals(first, selection.attempt())
        assertFalse(selection.receiver.multipleNetworks)

        available.set(emptyList())
        assertNull(selection.attempt())
        assertFalse(selection.receiver.multipleNetworks)
        available.set(listOf(third))
        assertEquals(third, selection.attempt())
    }

    private fun network(subnet: Byte) = DesktopPairingNetwork(
        InetAddress.getByAddress(byteArrayOf(10, 0, subnet, 1)) as Inet4Address, 24,
    )

    private class Selection(scope: CoroutineScope, networks: () -> List<DesktopPairingNetwork>) {
        private val chosen = AtomicReference<DesktopPairingNetwork?>()
        val receiver = DesktopPhonePairing(
            scope,
            resolve = { throw AssertionError("Unexpected profile lookup") },
            save = { _, _, _ -> throw AssertionError("Unexpected credentials") },
            networks = networks,
            exchange = { network, _, _, _ ->
                chosen.set(network)
                throw IOException("Simulated listener failure")
            },
        )

        suspend fun attempt(advance: Boolean = false): DesktopPairingNetwork? {
            chosen.set(null)
            if (advance) receiver.nextNetwork() else receiver.start()
            withTimeout(5_000) {
                while (receiver.page !is PairingReceiverPage.Failure) delay(1)
            }
            val selected = chosen.get()
            val expected = if (selected == null) PairingReceiverError.NoNetwork else PairingReceiverError.NetworkAccess
            assertEquals(expected, (receiver.page as PairingReceiverPage.Failure).reason)
            return selected
        }
    }
}
