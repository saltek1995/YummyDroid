package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import me.yummydroid.app.data.TV_PAIRING_TIMEOUT_SECONDS
import me.yummydroid.app.data.TvPairingOffer

internal const val PAIRING_LIMIT_MS = TV_PAIRING_TIMEOUT_SECONDS * 1000L

internal sealed interface PairingReceiverPage {
    data object Preparing : PairingReceiverPage
    class Offer(val value: TvPairingOffer) : PairingReceiverPage
    class Compare(val code: String) : PairingReceiverPage
    data object Verifying : PairingReceiverPage
    data object Complete : PairingReceiverPage
    class Failure(val reason: PairingReceiverError, val detail: String? = null) : PairingReceiverPage {
        val message get() = when (reason) {
            PairingReceiverError.Permission -> R.string.tv_pairing_network_permission
            PairingReceiverError.Invalid -> R.string.tv_pairing_invalid
            PairingReceiverError.QrUnavailable -> R.string.tv_pairing_qr_unavailable
            PairingReceiverError.Expired -> R.string.tv_pairing_expired
            PairingReceiverError.Connection -> R.string.tv_pairing_failed
            PairingReceiverError.NoNetwork -> R.string.client_pairing_no_network
            PairingReceiverError.PhoneDisconnected -> R.string.client_pairing_disconnected
            PairingReceiverError.AccountMismatch -> R.string.client_pairing_account_mismatch
            PairingReceiverError.Verification -> R.string.client_pairing_verification_failed
            PairingReceiverError.NetworkAccess -> R.string.client_pairing_network_access
            PairingReceiverError.NewCodeRequired -> R.string.client_pairing_expired
        }
    }
}

internal enum class PairingReceiverError {
    Permission, Invalid, QrUnavailable, Expired, Connection, NoNetwork, PhoneDisconnected,
    AccountMismatch, Verification, NetworkAccess, NewCodeRequired,
}

/** One receiver per sign-in page. All callbacks enter on the UI dispatcher, without credentials in UI state. */
internal abstract class PairingReceiver(
    private val scope: CoroutineScope,
    val canRemember: Boolean,
    val nowMillis: () -> Long,
) {
    var page by mutableStateOf<PairingReceiverPage>(PairingReceiverPage.Preparing)
        private set
    var multipleNetworks by mutableStateOf(false)
        private set
    var deadlineMillis by mutableLongStateOf(0L)
        private set
    var rememberAccount by mutableStateOf(false)
        private set
    private var active: Attempt? = null
    private var closed = false

    protected abstract suspend fun Attempt.receive(advance: Boolean)
    protected open fun requiresPermission(): Boolean = false

    protected inner class Attempt {
        lateinit var job: Job
        var committed = false
            private set
        var failure: PairingReceiverPage.Failure? = null
            private set

        fun checkActive() {
            job.ensureActive()
            if (active !== this || closed) throw CancellationException()
            if (nowMillis() >= deadlineMillis) throw SocketTimeoutException()
        }

        fun networksAvailable(count: Int) {
            checkActive()
            multipleNetworks = count > 1
            if (count == 0) reject(PairingReceiverError.NoNetwork)
        }

        fun offer(value: TvPairingOffer) {
            checkActive()
            check(page == PairingReceiverPage.Preparing)
            page = PairingReceiverPage.Offer(value)
        }

        fun compare(code: String) {
            checkActive()
            check(page == PairingReceiverPage.Preparing || page is PairingReceiverPage.Offer)
            page = PairingReceiverPage.Compare(pairingComparisonCode(code))
        }

        fun verifying() {
            checkActive()
            check(page is PairingReceiverPage.Compare)
            page = PairingReceiverPage.Verifying
        }

        // Storage can finish during cancellation. Publish it once, but only dismiss the owning dialog.
        fun committed(publish: (ownsDialog: Boolean) -> Unit = {}) {
            if (committed) return
            committed = true
            publish(active === this && job.isActive && !closed)
        }

        // The protocol intentionally hides exception messages. Retain only known, safe errors for the user.
        fun reject(reason: PairingReceiverError, detail: String? = null): Nothing {
            failure = PairingReceiverPage.Failure(reason, detail)
            error("Pairing was not completed")
        }
    }

    fun setRemember(remember: Boolean) {
        if (canRemember && !closed && page is PairingReceiverPage.Offer) rememberAccount = remember
    }

    fun close() {
        closed = true
        // Saving can remove the dialog while the protocol is still sending its final acknowledgement.
        if (active?.committed != true) cancelAttempt()
    }

    private fun cancelAttempt() {
        val previous = active
        active = null
        previous?.job?.cancel()
    }

    fun requestPermission() {
        if (closed || active?.committed == true) return
        cancelAttempt()
        deadlineMillis = 0L
        page = PairingReceiverPage.Preparing
    }

    fun permissionDenied() {
        if (!closed && active == null) page = PairingReceiverPage.Failure(PairingReceiverError.Permission)
    }

    fun qrUnavailable(offer: PairingReceiverPage.Offer) {
        if (page === offer) fail(PairingReceiverError.QrUnavailable)
    }

    fun expire(deadline: Long) {
        if (deadlineMillis == deadline && nowMillis() >= deadline) fail(expiryError())
    }

    private fun fail(reason: PairingReceiverError) {
        if (closed || active?.committed != false || page is PairingReceiverPage.Failure) return
        cancelAttempt()
        page = PairingReceiverPage.Failure(reason)
    }

    fun start(remember: Boolean = rememberAccount) = begin(advance = false, remember = remember)
    fun nextNetwork() = begin(advance = true, remember = rememberAccount)

    private fun begin(advance: Boolean, remember: Boolean) {
        if (closed || active?.committed == true) return
        cancelAttempt()
        rememberAccount = canRemember && remember
        page = PairingReceiverPage.Preparing
        deadlineMillis = nowMillis() + PAIRING_LIMIT_MS
        val attempt = Attempt()
        active = attempt
        attempt.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeout(PAIRING_LIMIT_MS) { attempt.receive(advance) }
                ensureActive()
                check(attempt.committed)
                if (active === attempt && !closed) page = PairingReceiverPage.Complete
            } catch (problem: Exception) {
                ensureActive()
                handleFailure(attempt, problem)
            }
        }
        attempt.job.start()
    }

    private fun handleFailure(attempt: Attempt, problem: Exception) {
        if (problem is CancellationException && problem !is TimeoutCancellationException) throw problem
        if (active !== attempt || closed || attempt.committed) return
        page = attempt.failure ?: PairingReceiverPage.Failure(failureReason(problem))
    }

    private fun expiryError() = if (canRemember) PairingReceiverError.NewCodeRequired else PairingReceiverError.Expired

    private fun failureReason(problem: Exception) = when {
        problem is SocketTimeoutException || problem is TimeoutCancellationException -> expiryError()
        problem is SecurityException && !canRemember || requiresPermission() -> PairingReceiverError.Permission
        page is PairingReceiverPage.Compare && canRemember -> PairingReceiverError.PhoneDisconnected
        page == PairingReceiverPage.Verifying -> PairingReceiverError.Verification
        canRemember -> PairingReceiverError.NetworkAccess
        problem is IllegalArgumentException -> PairingReceiverError.Invalid
        else -> PairingReceiverError.Connection
    }
}
