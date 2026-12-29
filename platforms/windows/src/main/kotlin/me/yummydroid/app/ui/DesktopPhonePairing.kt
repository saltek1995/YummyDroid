package me.yummydroid.app.ui

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.SessionValidation
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.receiveDevicePairing
import me.yummydroid.app.data.validateSessionOwner
import okhttp3.tls.HeldCertificate

internal data class DesktopPairingNetwork(val address: Inet4Address, val prefix: Int)

internal fun desktopPairingNetworks(): List<DesktopPairingNetwork> {
    // Prefer a physical LAN, but allow switching when Windows also has a VPN or virtual adapters.
    val adapters = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    val candidates = adapters.flatMap { adapter ->
        try {
            if (!adapter.isUp || adapter.isLoopback || adapter.isPointToPoint) return@flatMap emptyList()
            val virtual = adapter.isVirtual || virtualAdapter.containsMatchIn(adapter.displayName.orEmpty())
            adapter.interfaceAddresses.mapNotNull { binding ->
                val ip = binding.address as? Inet4Address ?: return@mapNotNull null
                val prefix = binding.networkPrefixLength.toInt()
                if (ip.isSiteLocalAddress && prefix in 8..30) virtual to DesktopPairingNetwork(ip, prefix) else null
            }
        } catch (_: SocketException) {
            emptyList() // A disconnected adapter should not prevent using another LAN.
        }
    }
    return candidates.sortedBy { it.first }.map { it.second }.distinctBy { it.address }
}

private val virtualAdapter = Regex("virtual|vmware|hyper-v|tap-windows|wireguard|vpn|tunnel", RegexOption.IGNORE_CASE)

internal typealias DesktopPairingExchange = suspend (
    DesktopPairingNetwork,
    suspend (TvPairingOffer) -> Unit,
    suspend (String) -> Unit,
    suspend (Long, String) -> Unit,
) -> Unit

internal suspend fun receiveOnDesktop(
    network: DesktopPairingNetwork,
    ready: suspend (TvPairingOffer) -> Unit,
    onCode: suspend (String) -> Unit,
    save: suspend (Long, String) -> Unit,
) {
    val now = System.currentTimeMillis()
    val identity = HeldCertificate.Builder().ecdsa256().commonName("YummyDroid")
        .validityInterval(now - PAIRING_LIMIT_MS, now + PAIRING_LIMIT_MS).build()
    receiveDevicePairing(
        network.address, network.prefix, identity.certificate, identity.keyPair.private, ready, onCode, save,
    )
}

internal class DesktopPhonePairing(
    scope: CoroutineScope,
    private val resolve: suspend (String) -> UserProfile,
    private val save: suspend (UserProfile, String, Boolean) -> Unit,
    private val networks: () -> List<DesktopPairingNetwork> = ::desktopPairingNetworks,
    private val exchange: DesktopPairingExchange = ::receiveOnDesktop,
) : PairingReceiver(
    scope = CoroutineScope(scope.coroutineContext + Dispatchers.Swing),
    canRemember = true,
    nowMillis = { System.nanoTime() / 1_000_000L },
) {
    private var network: DesktopPairingNetwork? = null

    override suspend fun Attempt.receive(advance: Boolean) {
        val available = withContext(Dispatchers.IO) { networks() }
        networksAvailable(available.size)
        val previous = available.indexOf(network)
        val selected = available[when {
            previous < 0 -> 0
            advance -> (previous + 1) % available.size
            else -> previous
        }]
        network = selected
        withContext(Dispatchers.IO) {
            exchange(selected, { value ->
                withContext(Dispatchers.Swing) { offer(value) }
            }, { code ->
                withContext(Dispatchers.Swing) {
                    check(page is PairingReceiverPage.Offer)
                    compare(code)
                }
            }, { id, token ->
                withContext(Dispatchers.Swing) {
                    verifying()
                    val user = resolve(token)
                    currentCoroutineContext().ensureActive()
                    checkActive()
                    if (user.validateSessionOwner(id) !is SessionValidation.Valid) {
                        reject(PairingReceiverError.AccountMismatch)
                    }
                    try {
                        save(user, token, rememberAccount)
                        committed()
                    } catch (problem: DesktopAccountProblem) {
                        reject(PairingReceiverError.Verification, problem.message)
                    }
                }
            })
        }
    }
}
