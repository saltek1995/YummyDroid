package me.yummydroid.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.receiveTvPairing
import me.yummydroid.app.data.sendTvPairing
import me.yummydroid.app.ui.profileNavigationApi
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [LocalNetworks::class])
class PairingAdmissionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val networks = Shadow.extract<LocalNetworks>(app.getSystemService(ConnectivityManager::class.java))
    private val auth = AuthStorage(app)
    private val events = mutableListOf<String>()
    private val repository = YummyAnimeRepository(
        api = profileNavigationApi { events += "profile request"; "false" },
        authStorage = auth,
    )
    private val qr = "yummydroid-pair://192.168.10.8:4567/" + "a".repeat(64) + "/" + "b".repeat(32)

    @Test
    fun dismissedReceiverDoesNotInspectNetworksOrOfferAPairingCode() = runBlocking {
        networks.add(TRANSPORT_WIFI)
        val attempt = launch {
            cancel()
            repository.receiveTvPairing(app, onReady = { events += "ready" }) { events += "code" }
        }
        attempt.join()
        assertTrue(attempt.isCancelled)
        assertTrue(networks.checked.isEmpty())
        assertTrue(events.isEmpty())
        assertNull(auth.readProfile())
    }

    @Test
    fun invalidSenderAndMalformedOfferAreRejectedBeforeNetworkSelection() = runBlocking {
        networks.add(TRANSPORT_WIFI)
        assertRejected(0, qr)
        assertRejected(42, "not a pairing offer")
        assertTrue(networks.checked.isEmpty())
    }

    @Test
    fun senderChecksTheActiveNetworkFirstAndSkipsPeersOutsideTheLan() = runBlocking {
        val ethernet = networks.add(TRANSPORT_ETHERNET, addresses = listOf(ipv4(10, 4, 0, 3, 24)))
        val vpn = networks.add(TRANSPORT_WIFI, TRANSPORT_VPN)
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(192, 168, 10, 8, 24)))
        val fallback = networks.add(TRANSPORT_ETHERNET)
        networks.active = wifi

        assertRejected(42, qr)
        assertEquals(listOf(wifi, ethernet, vpn, fallback), networks.checked)
        assertEquals(listOf(wifi, ethernet, fallback), networks.inspectedLinks)
    }

    @Test
    fun guestCannotOpenAReceiverOnCellularVpnPublicOrInvalidPrefixLinks() = runBlocking {
        val cellular = networks.add(TRANSPORT_CELLULAR, TRANSPORT_WIFI)
        val vpn = networks.add(TRANSPORT_VPN, TRANSPORT_ETHERNET)
        val bluetooth = networks.add(TRANSPORT_BLUETOOTH)
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(
            ipv4(192, 0, 2, 1, 24), ipv4(10, 0, 0, 1, 7), ipv4(192, 168, 1, 1, 31),
        ))
        val fallback = networks.add(TRANSPORT_ETHERNET)
        val failure = assertFailsWith<IOException> {
            repository.receiveTvPairing(
                app, onReady = { events += "ready" }, onCommitted = { events += "committed" },
                onCode = { events += "code" },
            )
        }
        assertEquals("TV pairing failed", failure.message)
        assertEquals(listOf(cellular, vpn, bluetooth, wifi, fallback), networks.checked)
        assertEquals(listOf(wifi, fallback), networks.inspectedLinks)
        assertTrue(events.isEmpty())
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
    }

    private suspend fun assertRejected(profileId: Long, offer: String) {
        val failure = assertFailsWith<IOException> {
            repository.sendTvPairing(app, profileId, offer) { events += "confirm"; false }
        }
        assertEquals("TV pairing failed", failure.message)
        assertTrue(events.isEmpty())
    }
}
