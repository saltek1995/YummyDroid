package me.yummydroid.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Call from the TV dialog. Cancelling its coroutine closes the listener and any pending connection. */
suspend fun YummyAnimeRepository.receiveTvPairing(
    context: Context,
    onReady: (TvPairingOffer) -> Unit,
    onCommitted: ((UserProfile) -> Unit)? = null,
    onCode: suspend (String) -> Unit,
): UserProfile = deliverSessionCommit(onCommitted) { committed ->
    receiveTvSession(context, onReady, onCode, committed)
}

// Publish only committed accounts, even if the dialog was dismissed during cleanup.
// Run the UI callback after the operation has released its resources.
internal suspend fun deliverSessionCommit(
    onCommitted: ((UserProfile) -> Unit)?,
    dispatcher: CoroutineDispatcher? = null,
    receive: suspend (committed: (UserProfile) -> Unit) -> UserProfile,
): UserProfile {
    var saved: UserProfile? = null
    try {
        return receive { saved = it }
    } finally {
        val profile = saved
        if (profile != null && onCommitted != null) {
            withContext(NonCancellable + (dispatcher ?: Dispatchers.Main.immediate)) { onCommitted(profile) }
        }
    }
}

private suspend fun YummyAnimeRepository.receiveTvSession(
    context: Context,
    onReady: (TvPairingOffer) -> Unit,
    onCode: suspend (String) -> Unit,
    committed: (UserProfile) -> Unit,
): UserProfile = runTvPairing(SystemClock::elapsedRealtime) { deadline ->
    val storage = checkNotNull(authStorage)
    check(storage.withSession(null) {})
    val lan = context.pairingLan()
    withTvPairingIdentity { identity ->
        receivePairingSession(
            lan.address, identity, deadline,
            acceptsPeer = lan::contains,
            onReady = { offer ->
                withContext(Dispatchers.Main.immediate) {
                    deadline.checkActive()
                    onReady(offer)
                }
            },
            onCode = { code -> withContext(Dispatchers.Main.immediate) { onCode(code) } },
        ) { id, token ->
            commitTvPairing(id, token, deadline, committed)
        }
    }
}

// Verify the identity through the profile API, then recheck guest ownership under
// the storage lock. The user may have signed in while the response was in flight.
internal suspend fun YummyAnimeRepository.commitTvPairing(
    id: Long,
    token: String,
    deadline: PairingDeadline,
    committed: (UserProfile) -> Unit,
): UserProfile {
    val storage = checkNotNull(authStorage)
    val profile = api.accountProfile(token, expectedProfileId = id)
    storage.savePairedSession(token, profile, deadline)
    committed(profile)
    invalidateAccountContent()
    return profile
}

/** The supplied profile must still be active when the sender confirms the connection. */
suspend fun YummyAnimeRepository.sendTvPairing(
    context: Context,
    profileId: Long,
    qr: String,
    confirm: suspend (code: String) -> Boolean,
): Unit = runTvPairing(SystemClock::elapsedRealtime) { deadline ->
    require(profileId > 0)
    val target = parseTvPairingTarget(qr)
    val lan = context.pairingLan(target.endpoint.address)
    withTvPairingIdentity { identity ->
        sendPairingSession(
            target, identity, deadline, profileId,
            bindSocket = { raw ->
                lan.network.bindSocket(raw)
                raw.bind(InetSocketAddress(lan.address, 0))
            },
            confirm = confirmOnMain(confirm),
            readToken = {
                deadline.checkActive()
                checkNotNull(authStorage?.tokenForProfile(profileId))
            },
        )
    }
}

internal suspend fun AuthStorage.savePairedSession(token: String, profile: UserProfile, deadline: PairingDeadline) {
    val context = currentCoroutineContext()
    // Guest check, encryption and commit share the storage lock. A cancellation during a slow
    // Keystore call must still prevent the resulting ciphertext from reaching preferences.
    check(withSession(null) {
        context.ensureActive()
        deadline.remainingMillis()
        saveSession(token, profile) {
            context.ensureActive()
            deadline.remainingMillis()
        }
    })
}

private fun confirmOnMain(confirm: suspend (String) -> Boolean): suspend (String) -> Boolean = { code ->
    withContext(Dispatchers.Main.immediate) { confirm(code) }
}

private data class PairingLan(val network: Network, val address: Inet4Address, val prefix: Int) {
    fun contains(peer: InetAddress) = onPairingSubnet(address, prefix, peer)
}

private fun NetworkCapabilities.supportsPairing(): Boolean =
    !hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

private fun ConnectivityManager.pairingLan(network: Network, peer: InetAddress?): PairingLan? {
    if (getNetworkCapabilities(network)?.supportsPairing() != true) return null
    for (link in getLinkProperties(network)?.linkAddresses.orEmpty()) {
        val address = link.address as? Inet4Address ?: continue
        if (!address.isSiteLocalAddress || link.prefixLength !in 8..30) continue
        val lan = PairingLan(network, address, link.prefixLength)
        if (peer == null || lan.contains(peer)) return lan
    }
    return null
}

@Suppress("DEPRECATION")
private fun Context.pairingLan(peer: InetAddress? = null): PairingLan {
    val manager = checkNotNull(getSystemService(ConnectivityManager::class.java))
    val active = manager.activeNetwork
    for (network in manager.allNetworks.sortedByDescending { it == active }) {
        manager.pairingLan(network, peer)?.let { return it }
    }
    throw IOException()
}
