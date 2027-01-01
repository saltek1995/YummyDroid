package me.yummydroid.app.data

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.os.Looper
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import javax.crypto.KeyGenerator
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.LocalNetworks
import me.yummydroid.app.ipv4
import okhttp3.tls.HeldCertificate
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(
    sdk = [35], application = Application::class, manifest = Config.NONE,
    shadows = [
        LocalNetworks::class, AndroidPairingJourneyTest.Identity::class,
        AndroidPairingJourneyTest.Receiver::class, AndroidPairingJourneyTest.Sender::class,
    ],
)
class AndroidPairingJourneyTest {
    private val app = RuntimeEnvironment.getApplication()
    private val peer = Peer()
    private val viewer = UserProfile(42, "Verified viewer", "")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val auth = AuthStorage(InMemoryPlaybackPreferences(), AuthTokenCipher { create ->
        peer.events += if (create) "encrypt" else "decrypt"
        key
    })
    private val repository = YummyAnimeRepository(
        api = YummyAnimeApi(interceptedTestClient { request ->
            assertEquals("/profile", request.url.encodedPath)
            assertEquals("Bearer fixture", request.header("Authorization"))
            peer.events += "verify"
            request.fixtureResponse("""{"response":{"id":42,"nickname":"Verified viewer"}}""")
        }),
        authStorage = auth,
    )

    @Test
    fun tvCanRetryAfterDismissalAndPublishesOnlyAfterSavingAndReleasingTheIdentity() = journey(localHost = 8) {
        val displayed = CompletableDeferred<Unit>()
        val attempt = launch {
            receive {
                displayed.complete(Unit)
                awaitCancellation()
            }
        }
        displayed.await()
        attempt.cancelAndJoin()
        assertTrue(attempt.isCancelled)
        assertEquals(listOf("ready", "code", "released"), peer.events)
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
        assertEquals(0L, repository.accountContentChanges.value)

        peer.events.clear()
        assertEquals(viewer, receive())
        assertEquals(listOf("ready", "code", "verify", "encrypt", "released", "published"), peer.events)
        assertEquals("fixture", auth.readToken())
        assertEquals(1L, repository.accountContentChanges.value)
    }

    @Test
    fun changingThePhoneAccountWhileComparingCodesPreventsTransfer() = journey(localHost = 4) {
        val replacement = UserProfile(7, "Other viewer", "")
        auth.saveSession("fixture", viewer)
        peer.events.clear()
        val failure = assertFailsWith<IOException> {
            send {
                auth.saveSession("replacement", replacement)
                true
            }
        }
        assertEquals("TV pairing failed", failure.message)
        assertEquals(listOf("confirm", "encrypt", "released"), peer.events)
        assertNull(peer.sent)
        assertEquals(replacement, auth.readProfile())
        assertEquals("replacement", auth.readToken())
        assertEquals(0L, repository.accountContentChanges.value)
    }

    @Test
    fun phoneCanDeclineThenApproveAndOnlyReadsTheTokenAfterApproval() = journey(localHost = 4) {
        auth.saveSession("fixture", viewer)
        peer.events.clear()
        assertFailsWith<IOException> { send { false } }
        assertEquals(listOf("confirm", "released"), peer.events)
        assertNull(peer.sent)

        peer.events.clear()
        send { true }
        assertEquals(listOf("confirm", "decrypt", "released"), peer.events)
        assertEquals("fixture", peer.sent)
        assertEquals(viewer, auth.readProfile())
    }

    private suspend fun receive(display: suspend () -> Unit = {}) = repository.receiveTvPairing(
        app,
        onReady = {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            assertEquals(qr, it.qr)
            peer.events += "ready"
        },
        onCode = {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            assertEquals(CODE, it)
            peer.events += "code"
            display()
        },
        onCommitted = {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            assertEquals(viewer, it)
            assertEquals(it, auth.readProfile())
            peer.events += "published"
        },
    )

    private suspend fun send(approve: () -> Boolean) = repository.sendTvPairing(app, viewer.id, qr) {
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        assertEquals(CODE, it)
        peer.events += "confirm"
        approve()
    }

    // The real Android adapter switches from IO to the paused main looper to present each prompt.
    private fun journey(localHost: Int, block: suspend CoroutineScope.() -> Unit) = runBlocking(peer) {
        val networks = Shadow.extract<LocalNetworks>(app.getSystemService(ConnectivityManager::class.java))
        networks.active = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(192, 168, 10, localHost)))
        withTimeout(10_000) {
            val result = async(block = block)
            while (!result.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(1)
            }
            result.await()
        }
    }

    private class Peer : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Peer>
        val events = mutableListOf<String>()
        var sent: String? = null
    }

    @Implements(className = "me.yummydroid.app.data.TvPairingKeystoreKt", isInAndroidSdk = false)
    class Identity {
        companion object {
            @JvmStatic @Implementation
            suspend fun <T> withTvPairingIdentity(block: suspend (TvPairingIdentity) -> T): T {
                val peer = checkNotNull(currentCoroutineContext()[Peer])
                val held = HeldCertificate.Builder().ecdsa256().commonName("YummyDroid").build()
                return try {
                    block(TvPairingIdentity(held.certificate, held.keyPair.private))
                } finally {
                    peer.events += "released"
                }
            }
        }
    }

    // Replace both socket entry points. Only the callbacks provided by the Android adapter run.
    @Implements(className = "me.yummydroid.app.data.TvPairingReceiverKt", isInAndroidSdk = false)
    class Receiver {
        companion object {
            @JvmStatic @Implementation
            suspend fun <T> receivePairingSession(
                address: Inet4Address, identity: TvPairingIdentity, deadline: PairingDeadline,
                acceptsPeer: (InetAddress) -> Boolean, onReady: suspend (TvPairingOffer) -> Unit,
                onCode: suspend (String) -> Unit, save: suspend (Long, String) -> T,
            ): T {
                assertEquals(parseTvPairingTarget(qr).endpoint.address, address)
                assertTrue(acceptsPeer(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 10, 4))))
                assertFalse(acceptsPeer(address))
                onReady(TvPairingOffer(qr))
                onCode(CODE)
                deadline.checkActive()
                return save(42, "fixture")
            }
        }
    }

    @Implements(className = "me.yummydroid.app.data.TvPairingSenderKt", isInAndroidSdk = false)
    class Sender {
        companion object {
            @JvmStatic @Implementation
            suspend fun sendPairingSession(
                target: TvPairingTarget, identity: TvPairingIdentity, deadline: PairingDeadline,
                profileId: Long, bindSocket: (Socket) -> Unit, confirm: suspend (String) -> Boolean,
                readToken: suspend () -> String,
            ) {
                val peer = checkNotNull(currentCoroutineContext()[Peer])
                assertEquals(parseTvPairingTarget(qr).endpoint, target.endpoint)
                assertEquals(42L, profileId)
                if (!deadline.approve(CODE, confirm)) throw IOException()
                peer.sent = readToken()
            }
        }
    }

    private companion object {
        const val CODE = "012345"
        val qr = "yummydroid-pair://192.168.10.8:4567/" + "a".repeat(64) + "/" + "b".repeat(32)
    }
}
