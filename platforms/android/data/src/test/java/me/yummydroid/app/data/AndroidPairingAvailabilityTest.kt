package me.yummydroid.app.data

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.os.Looper
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.LocalNetworks
import me.yummydroid.app.ipv4
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(
    sdk = [35], application = Application::class, manifest = Config.NONE,
    shadows = [LocalNetworks::class, AndroidPairingAvailabilityTest.UnavailableService::class],
)
class AndroidPairingAvailabilityTest {
    private val app = RuntimeEnvironment.getApplication()
    private val networks = Shadow.extract<LocalNetworks>(app.getSystemService(ConnectivityManager::class.java))
    private val viewer = UserProfile(42, "Test viewer", "")
    private val auth = AuthStorage(InMemoryPlaybackPreferences())
    private val repository = YummyAnimeRepository(
        api = YummyAnimeApi(interceptedTestClient { error("Pairing setup must not contact the profile API") }),
        authStorage = auth,
    )
    private val events = mutableListOf<String>()

    @BeforeTest
    fun requireOfflineBoundary() = runBlocking {
        // Check the terminal fixture before any operation can request a listener or sender.
        UnavailableService.onStart = null
        assertFailsWith<Unavailable> {
            withTvPairingIdentity<Unit> { error("The device service must be unavailable") }
        }
        UnavailableService.onStart = { events += "setup" }
    }

    @AfterTest
    fun releaseFixture() {
        UnavailableService.onStart = null
    }

    @Test
    fun phoneFindsTheTvOnEthernetWhenTheActiveWifiServesAnotherNetwork() = runBlocking {
        auth.saveSession("fixture", viewer)
        val ethernet = networks.add(TRANSPORT_ETHERNET, addresses = listOf(ipv4(192, 168, 10, 4)))
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(10, 0, 0, 4)))
        networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(192, 168, 10, 5)))
        networks.active = wifi
        val offer = "yummydroid-pair://192.168.10.8:4567/" + "a".repeat(64) + "/" + "b".repeat(32)
        val failure = assertFailsWith<IOException> {
            repository.sendTvPairing(app, viewer.id, offer) { events += "confirm"; false }
        }
        assertEquals("TV pairing failed", failure.message)
        assertEquals(listOf(wifi, ethernet), networks.inspectedLinks)
        assertEquals(listOf("setup"), events)
        assertEquals(viewer, auth.readProfile())
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun dismissingAReceiverReleasesTheAttemptAndRetryUsesTheNewActiveNetwork() = runBlocking {
        val ethernet = networks.add(TRANSPORT_ETHERNET, addresses = listOf(ipv4(10, 0, 0, 2)))
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(192, 168, 10, 2)))
        networks.active = wifi
        val entered = CompletableDeferred<Unit>()
        UnavailableService.onStart = {
            entered.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                events += "released"
            }
        }
        withTimeout(5_000) {
            val first = launch { receive() }
            entered.await()
            first.cancelAndJoin()
            assertTrue(first.isCancelled)
            assertEquals(listOf(wifi), networks.inspectedLinks)
            networks.active = ethernet
            UnavailableService.onStart = { events += "retry" }
            assertFailsWith<IOException> { receive() }
        }
        assertEquals(listOf(wifi, ethernet), networks.inspectedLinks)
        assertEquals(listOf("released", "retry"), events)
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun anExistingViewerMustSignOutBeforeTheTvCanStartReceiving() = runBlocking {
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(192, 168, 10, 2)))
        auth.saveSession("fixture", viewer)
        assertFailsWith<IOException> { receive() }
        assertTrue(networks.inspectedLinks.isEmpty())
        assertTrue(events.isEmpty())
        assertEquals(viewer, auth.readProfile())

        auth.clear()
        assertFailsWith<IOException> { receive() }
        assertEquals(listOf(wifi), networks.inspectedLinks)
        assertEquals(listOf("setup"), events)
        assertNull(auth.readProfile())
    }

    @Test
    fun aSavedProfileIsPublishedOnMainAfterCleanupEvenWhenTheDialogCloses() = runBlocking {
        val attempt = launch {
            val dialog = this
            deliverSessionCommit(onCommitted = { profile ->
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                assertEquals(auth.readProfile(), profile)
                events += "published"
            }) { committed ->
                try {
                    withContext(Dispatchers.IO) {
                        auth.saveSession("fixture", viewer)
                        committed(viewer)
                        dialog.cancel()
                    }
                    viewer
                } finally {
                    events += "closed"
                }
            }
        }
        attempt.join()
        assertTrue(attempt.isCancelled)
        assertEquals(listOf("closed", "published"), events)
        assertEquals(viewer, auth.readProfile())
    }

    private suspend fun receive() = repository.receiveTvPairing(
        app, onReady = { events += "ready" }, onCommitted = { events += "committed" },
        onCode = { events += "code" },
    )

    private class Unavailable : IOException()

    // Setup can be dismissed or fail. The transport callback is never invoked.
    @Implements(className = "me.yummydroid.app.data.TvPairingKeystoreKt", isInAndroidSdk = false)
    class UnavailableService {
        companion object {
            @Volatile var onStart: (suspend () -> Unit)? = null

            @JvmStatic @Implementation
            suspend fun <T> withTvPairingIdentity(block: suspend (TvPairingIdentity) -> T): T {
                onStart?.invoke()
                throw Unavailable()
            }
        }
    }
}
