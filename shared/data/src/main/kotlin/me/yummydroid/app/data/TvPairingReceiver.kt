package me.yummydroid.app.data

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receive a single account on a private IPv4 LAN using a fresh, per-attempt EC identity.
 * Callbacks run on IO. Show the code while the sender confirms. The save
 * callback must verify the account and commit it before returning, or throw to withhold the ACK.
 */
suspend fun receiveDevicePairing(
    address: Inet4Address,
    prefix: Int,
    certificate: X509Certificate,
    privateKey: PrivateKey,
    onReady: suspend (TvPairingOffer) -> Unit,
    onCode: suspend (String) -> Unit,
    save: suspend (Long, String) -> Unit,
) {
    require(address.isSiteLocalAddress && prefix in 8..30)
    runTvPairing { deadline ->
        receivePairingSession(
            address, TvPairingIdentity(certificate, privateKey), deadline,
            acceptsPeer = { onPairingSubnet(address, prefix, it) },
            onReady = onReady,
            onCode = onCode,
            save = save,
        )
    }
}

suspend fun <T> receivePairingSession(
    address: Inet4Address,
    identity: TvPairingIdentity,
    deadline: PairingDeadline,
    acceptsPeer: (InetAddress) -> Boolean,
    onReady: suspend (TvPairingOffer) -> Unit,
    onCode: suspend (String) -> Unit,
    save: suspend (Long, String) -> T,
): T {
    val factory = identity.context(expectedTvPin = null).serverSocketFactory
    val listener = factory.createServerSocket(0, 1, address) as SSLServerSocket
    return listener.whilePairing {
        listener.needClientAuth = true
        deadline.checkActive()
        val ticket = ByteArray(PAIRING_TICKET_BYTES).also(SecureRandom()::nextBytes)
        onReady(tvPairingOffer(address, listener.localPort, identity.certificate.pairingPin(), ticket))
        listener.soTimeout = deadline.remainingMillis()
        val socket = listener.accept() as SSLSocket
        socket.whilePairing {
            listener.close()
            check(acceptsPeer(socket.inetAddress))
            val code = socket.startPairingHandshake(tv = true, identity, tvPin = null, deadline)
            receiveConfirmedSession(
                DataInputStream(socket.inputStream),
                DataOutputStream(socket.outputStream),
                ticket = ticket,
                showCode = {
                    deadline.checkActive()
                    onCode(code)
                    deadline.checkActive()
                },
            ) { id, token ->
                deadline.checkActive()
                socket.checkPairingPeerValidity()
                save(id, token)
            }
        }
    }
}

class PairingDeadline(private val elapsedMillis: () -> Long) {
    private val end = elapsedMillis() + TV_PAIRING_TIMEOUT_SECONDS * 1000L

    fun remainingMillis(): Int {
        val remaining = end - elapsedMillis()
        if (remaining <= 0) throw SocketTimeoutException()
        return remaining.toInt()
    }

    suspend fun approve(code: String, confirm: suspend (String) -> Boolean): Boolean {
        checkActive()
        val approved = confirm(code)
        checkActive()
        return approved
    }

    suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        remainingMillis()
    }
}

private val pairingMutex = Mutex()

suspend fun <T : Any> runTvPairing(
    elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    block: suspend (PairingDeadline) -> T,
): T {
    val deadline = PairingDeadline(elapsedMillis)
    return withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(deadline.remainingMillis().toLong()) {
                // A retry waits for the cancelled attempt to release the listener and temporary key.
                pairingMutex.withLock {
                    deadline.checkActive()
                    block(deadline)
                }
            } ?: throw SocketTimeoutException()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SocketTimeoutException) {
            throw SocketTimeoutException("TV pairing timed out")
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            deadline.remainingMillis()
            // Do not surface potentially sensitive network, authorization or provider diagnostics.
            throw IOException("TV pairing failed")
        }
    }
}

// Blocking socket reads and accept() do not observe coroutine cancellation until the socket closes.
internal suspend fun <T> Closeable.whilePairing(block: suspend () -> T): T = coroutineScope {
    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            runCatching { this@whilePairing.close() }
        }
    }
    try {
        currentCoroutineContext().ensureActive()
        block()
    } finally {
        closer.cancel()
    }
}
