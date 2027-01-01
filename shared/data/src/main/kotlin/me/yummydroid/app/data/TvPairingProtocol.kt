package me.yummydroid.app.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest

const val TV_PAIRING_TIMEOUT_SECONDS = 120

class TvPairingOffer(val qr: String)

internal const val PAIRING_TICKET_BYTES = 16
class TvPairingTarget internal constructor(
    val endpoint: InetSocketAddress,
    internal val pin: String,
    internal val ticket: ByteArray,
)

private const val QR_PREFIX = "yummydroid-pair://"
private val addressPattern = Regex("""([0-9]{1,3}(?:\.[0-9]{1,3}){3}):([1-9][0-9]{0,4})""")
private val pinPattern = Regex("[0-9a-f]{64}")
private val ticketPattern = Regex("[0-9a-f]{${PAIRING_TICKET_BYTES * 2}}")

internal fun tvPairingOffer(host: Inet4Address, port: Int, pin: String, ticket: ByteArray): TvPairingOffer {
    require(ticket.size == PAIRING_TICKET_BYTES)
    return TvPairingOffer("$QR_PREFIX${host.hostAddress}:$port/$pin/${ticket.toHexString()}")
}

fun isValidTvPairingTarget(value: String): Boolean = try {
    parseTvPairingTarget(value).ticket.fill(0)
    true
} catch (_: IllegalArgumentException) {
    false
}

fun parseTvPairingTarget(input: String): TvPairingTarget {
    require(input.length <= 160 && input.startsWith(QR_PREFIX))
    val parts = input.removePrefix(QR_PREFIX).split('/', limit = 4)
    require(parts.size == 3)
    val (address, pin, ticket) = parts
    require(pinPattern.matches(pin) && ticketPattern.matches(ticket))
    val match = requireNotNull(addressPattern.matchEntire(address))
    val (ip, port) = match.destructured
    // Parse literals without a resolver, URL redirects, proxies, or alternate IPv4 encodings.
    val bytes = ip.split('.').map { it.toInt().also { octet -> require(octet <= 255) }.toByte() }
    val host = InetAddress.getByAddress(bytes.toByteArray())
    require(host.isSiteLocalAddress && host.hostAddress == ip && port.toInt() in 1024..65535)
    return TvPairingTarget(InetSocketAddress(host, port.toInt()), pin, ticket.hexToByteArray())
}

fun onPairingSubnet(local: Inet4Address, prefix: Int, peer: InetAddress): Boolean {
    if (prefix !in 8..30 || peer !is Inet4Address) return false
    if (!local.isSiteLocalAddress || !peer.isSiteLocalAddress) return false
    fun Inet4Address.bits() = address.fold(0) { bits, byte -> (bits shl 8) or (byte.toInt() and 255) }
    val mask = -1 shl (32 - prefix)
    val remote = peer.bits()
    val network = local.bits() and mask
    return peer != local && (remote and mask) == network && remote != network && remote != (network or mask.inv())
}

// The fresh QR ticket stays inside the pinned TLS channel. It authorizes exactly one
// connection to the receiver, independently of the short human-readable comparison code.
private const val TV_READY = 0x59445032 // YDP2
private const val TV_SAVED = 0x59444F4B // YDOK
private const val MAX_TOKEN_BYTES = 8192

internal suspend fun sendConfirmedSession(
    input: DataInputStream,
    output: DataOutputStream,
    profileId: Long,
    ticket: ByteArray,
    confirm: suspend () -> Boolean,
    beforeSend: suspend () -> Unit,
    readToken: suspend () -> String,
) {
    if (profileId <= 0 || ticket.size != PAIRING_TICKET_BYTES) throw IOException()
    try {
        output.write(ticket)
        output.flush()
    } finally {
        ticket.fill(0)
    }
    if (input.readInt() != TV_READY || !confirm()) throw IOException()
    val token = readToken()
    if (token.length !in 1..MAX_TOKEN_BYTES || token.any { it.code !in 33..126 }) throw IOException()
    val bytes = ByteArray(Long.SIZE_BYTES + Short.SIZE_BYTES + token.length)
    try {
        val frame = ByteBuffer.wrap(bytes).putLong(profileId).putShort(token.length.toShort())
        token.forEach { frame.put(it.code.toByte()) }
        beforeSend()
        output.write(bytes)
        output.flush()
    } finally {
        bytes.fill(0)
    }
    if (input.readInt() != TV_SAVED) throw IOException()
}

internal suspend fun <T> receiveConfirmedSession(
    input: DataInputStream,
    output: DataOutputStream,
    ticket: ByteArray,
    showCode: suspend () -> Unit,
    save: suspend (Long, String) -> T,
): T {
    if (ticket.size != PAIRING_TICKET_BYTES) throw IOException()
    val presented = ByteArray(PAIRING_TICKET_BYTES)
    try {
        input.readFully(presented)
        if (!MessageDigest.isEqual(ticket, presented)) throw IOException()
    } finally {
        presented.fill(0)
        ticket.fill(0)
    }
    showCode()
    output.writeInt(TV_READY)
    output.flush()
    val id = input.readLong()
    val size = input.readUnsignedShort()
    if (id <= 0 || size !in 1..MAX_TOKEN_BYTES) throw IOException()
    val bytes = ByteArray(size)
    val saved = try {
        input.readFully(bytes)
        if (bytes.any { it.toInt() !in 33..126 }) throw IOException()
        save(id, bytes.toString(Charsets.US_ASCII))
    } finally {
        bytes.fill(0)
    }
    try {
        output.writeInt(TV_SAVED)
        output.flush()
    } catch (_: IOException) {
        // The TV has already committed the account even if the phone disconnected.
    }
    return saved
}
