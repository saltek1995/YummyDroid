package me.yummydroid.app.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.tls.HeldCertificate

class TvPairingLifecycleTest {
    @Test
    fun dismissingPhoneConfirmationClosesBothEndsBeforeReadingTheSession() = runBlocking {
        val host = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
        val tv = identity()
        val phone = identity()
        val offer = CompletableDeferred<TvPairingOffer>()
        val displayed = CompletableDeferred<String>()
        val confirming = CompletableDeferred<String>()
        val connection = CompletableDeferred<Socket>()

        withTimeout(10_000) {
            // Only the phone takes the process-wide lock. The TV is the other device.
            val receiver = async(Dispatchers.IO) {
                assertFailsWith<IOException> {
                    receivePairingSession<Unit>(
                        host, tv, PairingDeadline { System.nanoTime() / 1_000_000L },
                        acceptsPeer = { it == host },
                        onReady = { offer.complete(it) },
                        onCode = { displayed.complete(it) },
                        save = { _, _ -> fail("A dismissed request cannot sign in") },
                    )
                }
            }
            val qr = offer.await().qr
            val pin = tv.certificate.pairingPin()
            val port = qr.substringBefore("/$pin").substringAfterLast(':').toInt()
            val target = TvPairingTarget(
                InetSocketAddress(host, port), pin, qr.substringAfterLast('/').hexToByteArray(),
            )
            val sender = launch {
                runTvPairing { deadline ->
                    sendPairingSession(
                        target, phone, deadline, profileId = 17,
                        bindSocket = {
                            it.bind(InetSocketAddress(host, 0))
                            connection.complete(it)
                        },
                        confirm = {
                            confirming.complete(it)
                            awaitCancellation()
                        },
                        readToken = { fail("A dismissed request cannot read the session") },
                    )
                }
            }
            assertEquals(displayed.await(), confirming.await())
            sender.cancelAndJoin()
            assertTrue(sender.isCancelled)
            assertTrue(connection.await().isClosed)
            receiver.await()
            assertTrue(target.ticket.all { it == 0.toByte() })
        }
    }

    @Test
    fun lateApprovalTimesOutAndReleasesThePairingLockForRetry() = runBlocking {
        var clock = 0L
        val timeout = assertFailsWith<SocketTimeoutException> {
            runTvPairing({ clock }) { deadline ->
                deadline.approve("123456") {
                    clock += TV_PAIRING_TIMEOUT_SECONDS * 1000L
                    true
                }
            }
        }
        assertEquals("TV pairing timed out", timeout.message)
        withTimeout(5_000) {
            assertTrue(runTvPairing({ clock }) { deadline -> deadline.approve("654321") { true } })
        }
    }

    @Test
    fun disconnectDuringAcknowledgementKeepsTheCommittedAccount() = runBlocking {
        val ticket = ByteArray(PAIRING_TICKET_BYTES) { it.toByte() }
        val frame = ByteArrayOutputStream()
        DataOutputStream(frame).use {
            it.write(ticket)
            it.writeLong(17)
            it.writeShort(1)
            it.writeByte('x'.code)
        }
        val events = mutableListOf<String>()
        val output = object : ByteArrayOutputStream() {
            override fun flush() {
                if (size() > Int.SIZE_BYTES) {
                    events += "disconnect"
                    throw IOException("Phone disconnected")
                }
                events += "ready"
            }
        }
        val saved = receiveConfirmedSession(
            DataInputStream(frame.toByteArray().inputStream()), DataOutputStream(output), ticket,
            showCode = { events += "display" },
        ) { id, _ ->
            events += "commit"
            id
        }
        assertEquals(17L, saved)
        assertEquals(listOf("display", "ready", "commit", "disconnect"), events)
    }

    private fun identity(): TvPairingIdentity {
        val held = HeldCertificate.Builder().ecdsa256().commonName("YummyDroid").build()
        return TvPairingIdentity(held.certificate, held.keyPair.private)
    }
}
