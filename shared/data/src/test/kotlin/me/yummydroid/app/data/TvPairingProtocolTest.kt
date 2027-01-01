package me.yummydroid.app.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import okhttp3.tls.HeldCertificate

class TvPairingProtocolTest {
    @Test
    fun offersAreStrictIpv4LiteralsAndQrPinsCannotBeSilentlyDropped() {
        val local = address(192, 168, 1, 21)
        val pin = "ab".repeat(32)
        val ticket = ByteArray(16) { 0x7f }
        val offer = tvPairingOffer(local, 33333, pin, ticket)
        val address = "192.168.1.21:33333"
        assertEquals("yummydroid-pair://$address/$pin/${ticket.toHexString()}", offer.qr)
        val parsed = parseTvPairingTarget(offer.qr)
        assertEquals(pin, parsed.pin)
        assertTrue(ticket.contentEquals(parsed.ticket))
        assertTrue(isValidTvPairingTarget(offer.qr))
        assertFalse(isValidTvPairingTarget(address))
        assertFalse(isValidTvPairingTarget(offer.qr.substringBeforeLast('/')))
        assertEquals(local, parsed.endpoint.address)
        for (invalid in listOf(
            "127.0.0.1:8080", "0.0.0.0:8080", "169.254.1.1:8080", "8.8.8.8:8080", "example.com:8080",
            "192.168.1.012:8080", "192.168.1.111:65536", "192.168.1.1:443", "192.168.1.1:0",
            "https://$address", "$address/$pin", "${offer.qr}?x", offer.qr.dropLast(1),
            offer.qr.substringBeforeLast('/'), offer.qr.replace("/$pin", "/extra/$pin"), " ".repeat(129),
        )) {
            assertFalse(isValidTvPairingTarget(invalid))
            assertFalse(isValidTvPairingTarget(offer.qr.replace(address, invalid)))
        }
        assertTrue(onPairingSubnet(local, 24, address(192, 168, 1, 22)))
        assertFalse(onPairingSubnet(local, 24, address(192, 168, 2, 22)))
        assertFalse(onPairingSubnet(local, 24, address(192, 168, 1, 0)))
        assertFalse(onPairingSubnet(local, 24, address(192, 168, 1, 255)))
        assertFalse(onPairingSubnet(local, 24, local))
        assertFalse(onPairingSubnet(local, 0, address(192, 168, 1, 22)))
    }

    @Test
    fun qrSessionShowsSameSixDigitsAndOnlyPhoneApproves() = runBlocking {
        exerciseLoopback(PairingCase.Pinned)
    }

    @Test
    fun wrongTicketAndPhoneDeclineNeverTransferAccountData() = runBlocking {
        exerciseLoopback(PairingCase.WrongTicket)
        exerciseLoopback(PairingCase.Declined)
    }

    @Test
    fun wrongTvCertificateCannotReachConfirmationOrReadACredential() = runBlocking {
        exerciseLoopback(PairingCase.WrongPin)
    }

    @Test
    fun receiverRejectsPeersOutsideTheLanBeforeConfirmation() = runBlocking {
        exerciseLoopback(PairingCase.OffSubnet)
    }

    @Test
    fun receiverNeverAcknowledgesAFailedCommit() = runBlocking {
        exerciseLoopback(PairingCase.FailedCommit)
    }

    private enum class PairingCase { Pinned, WrongTicket, Declined, WrongPin, OffSubnet, FailedCommit }

    private suspend fun exerciseLoopback(scenario: PairingCase) = coroutineScope {
        val loopback = PairingLoopback(scenario)
        val tvResult = async { loopback.receive() }
        val (port, ticket) = loopback.awaitOffer()
        if (scenario == PairingCase.WrongTicket) ticket[0] = ticket[0].inc()

        val phoneResult = loopback.send(port, ticket)
        val received = withTimeout(5_000) { tvResult.await() }
        loopback.assertOutcome(phoneResult, received, ticket)
    }

    private inner class PairingLoopback(private val scenario: PairingCase) {
        private val tv = identity()
        private val phone = identity()
        private val host = address(127, 0, 0, 1)
        private val tvPin = tv.certificate.pairingPin()
        private val ready = CompletableDeferred<TvPairingOffer>()
        private val displayed = CompletableDeferred<String>()
        private val phoneCode = CompletableDeferred<String>()
        private var tokenRead = false

        suspend fun receive() = runCatching {
            runTvPairing { deadline ->
                receivePairingSession(
                    host, tv, deadline,
                    acceptsPeer = { it == host && scenario != PairingCase.OffSubnet },
                    onReady = { ready.complete(it) },
                    onCode = { displayed.complete(it) },
                ) { id, token ->
                    if (scenario == PairingCase.FailedCommit) throw IOException("synthetic commit failure")
                    id to token
                }
            }
        }

        suspend fun awaitOffer(): Pair<Int, ByteArray> {
            val offer = withTimeout(5_000) { ready.await() }
            val port = offer.qr.substringBefore("/$tvPin").substringAfterLast(':').toInt()
            val ticket = offer.qr.substringAfterLast('/').hexToByteArray()
            assertEquals(tvPairingOffer(host, port, tvPin, ticket).qr, offer.qr)
            return port to ticket
        }

        suspend fun send(port: Int, ticket: ByteArray): Result<Unit> {
            val pin = if (scenario == PairingCase.WrongPin) phone.certificate.pairingPin() else tvPin
            val target = TvPairingTarget(InetSocketAddress(host, port), pin, ticket)
            // The receiver in this JVM already owns the process-wide pairing lock.
            return withTimeout(5_000) {
                withContext(Dispatchers.IO) { runCatching { sendFromPhone(target) } }
            }
        }

        private suspend fun sendFromPhone(target: TvPairingTarget) {
            sendPairingSession(
                target, phone, PairingDeadline { System.nanoTime() / 1_000_000L }, profileId = 17,
                bindSocket = { it.bind(InetSocketAddress(host, 0)) },
                confirm = { code ->
                    assertTrue(displayed.isCompleted)
                    phoneCode.complete(code)
                    scenario != PairingCase.Declined
                },
                readToken = {
                    assertTrue(displayed.isCompleted && phoneCode.isCompleted)
                    tokenRead = true
                    "session-fixture"
                },
            )
        }

        suspend fun assertOutcome(phoneResult: Result<Unit>, received: Result<Pair<Long, String>>, ticket: ByteArray) {
            if (scenario !in listOf(PairingCase.Pinned, PairingCase.FailedCommit)) {
                assertFalse(tokenRead)
                assertTrue(phoneResult.isFailure)
                assertTrue(received.isFailure)
                assertEquals(scenario == PairingCase.Declined, phoneCode.isCompleted)
                assertEquals(scenario == PairingCase.Declined, displayed.isCompleted)
                return
            }
            if (scenario == PairingCase.FailedCommit) {
                assertTrue(phoneResult.exceptionOrNull() is IOException)
                assertEquals("TV pairing failed", received.exceptionOrNull()?.message)
            } else {
                phoneResult.getOrThrow()
                assertEquals(17L to "session-fixture", received.getOrThrow())
            }
            assertTrue(displayed.isCompleted && phoneCode.isCompleted)
            assertEquals(displayed.await(), phoneCode.await())
            assertTrue(displayed.await().matches(Regex("[0-9]{6}")))
            assertTrue(ticket.all { it == 0.toByte() })
        }
    }

    @Test
    fun publicReceiverRejectsWildcardLoopbackPublicAddressesAndInvalidPrefixesBeforeListening() = runBlocking {
        val identity = HeldCertificate.Builder().ecdsa256().commonName("YummyDroid").build()
        for ((host, prefix) in listOf(
            address(0, 0, 0, 0) to 24,
            address(127, 0, 0, 1) to 24,
            address(203, 0, 113, 1) to 24,
            address(169, 254, 1, 1) to 24,
            address(192, 168, 1, 11) to 0,
            address(192, 168, 1, 11) to 31,
        )) {
            assertFailsWith<IllegalArgumentException> {
                receiveDevicePairing(
                    host, prefix, identity.certificate, identity.keyPair.private,
                    onReady = { error("Unexpected listener") },
                    onCode = { error("Unexpected peer") },
                    save = { _, _ -> error("Unexpected session save") },
                )
            }
        }
    }

    @Test
    fun missingTicketOrReadySignalAndInvalidFramesNeverInstallASession() = runBlocking {
        val sent = ByteArrayOutputStream()
        val input = DataInputStream(ByteArrayInputStream(ByteArray(4)))
        val output = DataOutputStream(sent)
        assertFailsWith<IOException> {
            sendConfirmedSession(input, output, 1, ByteArray(16), { error("Unready") }, {}) {
                error("Unexpected session read")
            }
        }
        assertEquals(16, sent.size())
        assertFailsWith<IOException> {
            receiveConfirmedSession(input, output, ByteArray(16), { error("No ticket") }) { _, _ ->
                error("Unexpected session save")
            }
        }
        assertEquals(16, sent.size())
        for ((size, payload) in listOf(0 to "", 8193 to "", 12 to "short", 4 to "a\nbc")) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use {
                it.write(ByteArray(16))
                it.writeLong(1)
                it.writeShort(size)
                it.writeBytes(payload)
            }
            assertFailsWith<IOException> {
                receiveConfirmedSession(DataInputStream(bytes.toByteArray().inputStream()), output, ByteArray(16), {}) { _, _ ->
                    error("Unexpected session save")
                }
            }
        }
    }

    @Test
    fun expiryWhileReadingTheSenderKeyLeavesTheEntireAccountFrameUnsent() = runBlocking {
        val ready = ByteArrayOutputStream()
        assertFailsWith<IOException> {
            receiveConfirmedSession(
                DataInputStream(ByteArray(16).inputStream()), DataOutputStream(ready), ByteArray(16), {},
            ) { _, _ -> error("No token was sent") }
        }
        val sent = ByteArrayOutputStream()
        var clock = 0L
        val deadline = PairingDeadline { clock }
        assertFailsWith<SocketTimeoutException> {
            sendConfirmedSession(
                DataInputStream(ready.toByteArray().inputStream()), DataOutputStream(sent), 1, ByteArray(16),
                confirm = { true },
                beforeSend = { deadline.checkActive() },
                readToken = {
                    clock = TV_PAIRING_TIMEOUT_SECONDS * 1000L
                    "fixture"
                },
            )
        }
        assertEquals(16, sent.size())
    }

    @Test
    fun cancellingPairingReleasesABlockedListener() = runBlocking {
        val host = address(127, 0, 0, 1)
        val ready = CompletableDeferred<TvPairingOffer>()
        val pairing = launch {
            runTvPairing { deadline ->
                receivePairingSession<Unit>(
                    host, identity(), deadline,
                    acceptsPeer = { it == host },
                    onReady = { ready.complete(it) },
                    onCode = { error("Unexpected peer") },
                    save = { _, _ -> error("Unexpected session save") },
                )
            }
        }
        val port = withTimeout(5_000) { ready.await().qr.substringAfter("://").substringBefore('/').substringAfterLast(':').toInt() }
        withTimeout(2_000) { pairing.cancelAndJoin() }
        ServerSocket(port, 1, host).use { assertTrue(it.isBound) }
    }

    private fun identity(): TvPairingIdentity {
        val identity = HeldCertificate.Builder().ecdsa256().commonName("YummyDroid").build()
        return TvPairingIdentity(identity.certificate, identity.keyPair.private)
    }

    private fun address(vararg octets: Int): Inet4Address =
        InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray()) as Inet4Address
}
