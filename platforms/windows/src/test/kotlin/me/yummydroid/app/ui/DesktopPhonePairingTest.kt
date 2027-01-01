package me.yummydroid.app.ui

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.UserProfile

class DesktopPhonePairingTest {
    private val profile = UserProfile(42, "Alice", "")
    private val offer = TvPairingOffer("yummydroid-pair://192.168.1.15:8443/" + "ab".repeat(32) + "/" + "cd".repeat(16))
    private val code = "012345"

    @Test
    fun acceptedPairingSavesBothRememberChoicesBeforeAcknowledgingDisposal() = runBlocking(Dispatchers.Swing) {
        checkAcceptedPairing(remember = false)
        checkAcceptedPairing(remember = true)
    }

    private suspend fun CoroutineScope.checkAcceptedPairing(remember: Boolean) {
        val scan = CompletableDeferred<Unit>()
        val phoneConfirmed = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Triple<UserProfile, String, Boolean>>()
        val allowAck = CompletableDeferred<Unit>()
        val acknowledged = CompletableDeferred<Unit>()
        val pairing = pairing(
            resolve = { token ->
                assertEquals("secret-token", token)
                profile
            },
            save = { user, token, choice ->
                saved.complete(Triple(user, token, choice))
            },
            exchange = { _, onOffer, onCode, onProfile ->
                onOffer(offer)
                scan.await()
                onCode(code)
                phoneConfirmed.await()
                onProfile(profile.id, "secret-token")
                allowAck.await()
                currentCoroutineContext().ensureActive()
                acknowledged.complete(Unit)
            },
        )
        pairing.start(remember = !remember)
        awaitPage(pairing) { it is PairingReceiverPage.Offer }
        assertEquals(!remember, pairing.rememberAccount)
        pairing.setRemember(remember)
        scan.complete(Unit)
        awaitPage(pairing) { it is PairingReceiverPage.Compare }
        assertEquals("012 345", (pairing.page as PairingReceiverPage.Compare).code)
        pairing.setRemember(!remember) // A late click cannot change the pre-scan choice.
        assertTrue(!saved.isCompleted)
        phoneConfirmed.complete(Unit)
        assertEquals(Triple(profile, "secret-token", remember), await(saved))
        pairing.close() // Simulate the dialog disappearing immediately after persistence.
        allowAck.complete(Unit)
        await(acknowledged)
    }

    @Test
    fun closingBeforePhoneApprovalNeverResolvesOrSavesCredentials() = runBlocking(Dispatchers.Swing) {
        val finished = CompletableDeferred<Unit>()
        var resolves = 0
        var saves = 0
        val pairing = pairing(
            resolve = { resolves++; profile },
            save = { _, _, _ -> saves++ },
            exchange = { _, onOffer, onCode, _ ->
                onOffer(offer)
                try {
                    onCode(code)
                    awaitCancellation()
                } finally {
                    finished.complete(Unit)
                }
            },
        )
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Compare }
        pairing.close()
        await(finished)
        assertEquals(0, resolves)
        assertEquals(0, saves)
    }

    @Test
    fun phoneDisconnectAfterScanDoesNotResolveOrSaveCredentials() = runBlocking(Dispatchers.Swing) {
        val pairing = pairing(
            resolve = { throw AssertionError("Unexpected profile lookup") },
            save = { _, _, _ -> throw AssertionError("Unexpected save") },
            exchange = { _, onOffer, onCode, _ ->
                onOffer(offer)
                onCode(code)
                throw IOException()
            },
        )
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Failure }
        assertTrue(russianText((pairing.page as PairingReceiverPage.Failure).message).contains("отменён"))
    }

    @Test
    fun missingOrMalformedCodeFailsBeforeProfileLookup() = runBlocking(Dispatchers.Swing) {
        checkInvalidCode(null)
        checkInvalidCode("12345")
        checkInvalidCode("1234567")
        checkInvalidCode("123 456")
        checkInvalidCode("12AB34")
    }

    private suspend fun CoroutineScope.checkInvalidCode(invalid: String?) {
        var resolves = 0
        val pairing = pairing(
            resolve = { resolves++; profile },
            exchange = { _, onOffer, onCode, onProfile ->
                onOffer(offer)
                if (invalid != null) onCode(invalid)
                onProfile(profile.id, "secret-token")
            },
        )
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Failure }
        assertEquals(0, resolves, "Code $invalid")
    }

    @Test
    fun receiverStartsOnlyAfterRetryWithALocalNetwork() = runBlocking(Dispatchers.Swing) {
        var online = false
        val pairing = pairing(
            networks = { if (online) listOf(network("192.0.2.1")) else emptyList() },
            exchange = { _, onOffer, _, _ ->
                assertTrue(online)
                onOffer(offer)
                awaitCancellation()
            },
        )
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Failure }
        assertTrue(russianText((pairing.page as PairingReceiverPage.Failure).message).contains("локальной сети"))
        online = true
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Offer }
        pairing.close()
    }

    @Test
    fun timeoutAfterScanAllowsRetryWithTheSameRememberChoice() = runBlocking(Dispatchers.Swing) {
        var attempts = 0
        val pairing = pairing(
            exchange = { _, onOffer, onCode, _ ->
                onOffer(offer)
                if (attempts++ == 0) {
                    onCode(code)
                    throw SocketTimeoutException()
                }
                awaitCancellation()
            },
        )
        pairing.start(remember = true)
        awaitPage(pairing) { it is PairingReceiverPage.Failure }
        assertTrue(russianText((pairing.page as PairingReceiverPage.Failure).message).contains("истекло"))
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Offer }
        assertTrue(pairing.rememberAccount)
        pairing.close()
    }

    @Test
    fun mismatchedIdentityAndProfileFailureDoNotSaveTheToken() = runBlocking(Dispatchers.Swing) {
        checkFailedProfile(profile.id + 1) { profile }
        checkFailedProfile(profile.id) { throw IllegalStateException("offline") }
    }

    private suspend fun CoroutineScope.checkFailedProfile(
        offeredId: Long,
        resolve: suspend (String) -> UserProfile,
    ) {
        var saves = 0
        val pairing = pairing(
            resolve = resolve,
            save = { _, _, _ -> saves++ },
            exchange = { _, onOffer, onCode, onProfile ->
                onOffer(offer)
                onCode(code)
                onProfile(offeredId, "secret-token")
            },
        )
        pairing.start()
        awaitPage(pairing) { it is PairingReceiverPage.Failure }
        assertEquals(0, saves)
    }

    @Test
    fun closingDuringProfileLookupCancelsItWithoutSaving() = runBlocking(Dispatchers.Swing) {
        val resolving = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var saves = 0
        val pairing = pairing(
            resolve = {
                resolving.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            },
            save = { _, _, _ -> saves++ },
            exchange = { _, onOffer, onCode, onProfile ->
                onOffer(offer)
                onCode(code)
                onProfile(profile.id, "secret-token")
            },
        )
        pairing.start()
        await(resolving)
        assertEquals(PairingReceiverPage.Verifying, pairing.page)
        pairing.close()
        await(cancelled)
        assertEquals(0, saves)
    }

    @Test
    fun retryAndChangingNetworkCancelOldWorkAndIgnoreItsLateOffer() = runBlocking(Dispatchers.Swing) {
        val first = network("192.0.2.1")
        val second = network("192.0.2.2")
        val firstAttempt = CompletableDeferred<Unit>()
        val retryOffer = CompletableDeferred<Unit>()
        val secondOffer = CompletableDeferred<Unit>()
        val staleOfferIgnored = CompletableDeferred<Boolean>()
        var attempts = 0
        val pairing = pairing(
            networks = { listOf(first, second) },
            exchange = { network, onOffer, onCode, _ ->
                if (network == first && attempts++ == 0) {
                    firstAttempt.complete(Unit)
                    throw IllegalStateException("first network failed")
                }
                if (network == first) {
                    onOffer(offer)
                    retryOffer.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (_: CancellationException) {
                        withContext(NonCancellable) {
                            staleOfferIgnored.complete(runCatching {
                                onOffer(offer)
                                onCode("999999")
                            }.isFailure)
                        }
                    }
                } else {
                    onOffer(TvPairingOffer(offer.qr.replace("8443", "8444")))
                    secondOffer.complete(Unit)
                    onCode(code)
                    awaitCancellation()
                }
            },
        )
        pairing.start()
        await(firstAttempt)
        awaitPage(pairing) { it is PairingReceiverPage.Failure }
        pairing.start()
        await(retryOffer)
        pairing.setRemember(true)
        pairing.nextNetwork()
        await(secondOffer)
        assertTrue(await(staleOfferIgnored))
        awaitPage(pairing) { it is PairingReceiverPage.Compare }
        assertTrue(pairing.rememberAccount)
        assertEquals("012 345", (pairing.page as PairingReceiverPage.Compare).code)
        pairing.close()
    }

    private fun CoroutineScope.pairing(
        resolve: suspend (String) -> UserProfile = { profile },
        save: suspend (UserProfile, String, Boolean) -> Unit = { _, _, _ -> },
        networks: () -> List<DesktopPairingNetwork> = { listOf(network("192.0.2.1")) },
        exchange: DesktopPairingExchange,
    ) = DesktopPhonePairing(this, resolve, save, networks, exchange)

    private suspend fun <T> await(value: CompletableDeferred<T>): T = withTimeout(5_000) { value.await() }

    private suspend fun awaitPage(pairing: DesktopPhonePairing, matches: (PairingReceiverPage) -> Boolean) {
        withTimeout(5_000) {
            while (!matches(pairing.page)) kotlinx.coroutines.yield()
        }
    }

    private fun network(address: String) = DesktopPairingNetwork(InetAddress.getByName(address) as Inet4Address, 24)
}
